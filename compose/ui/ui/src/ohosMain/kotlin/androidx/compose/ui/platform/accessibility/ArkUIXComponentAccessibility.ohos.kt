/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:OptIn(
    androidx.compose.ui.InternalComposeUiApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class
)
package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.arkui.OhosComposeControllerIdContracts
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_accessibilityProviderFromComposeId
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile
import kotlinx.coroutines.runBlocking
import kotlin.collections.ArrayDeque
import androidx.compose.ui.graphics.kLog
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL
import platform.arkui.ArkUI_AccessibilitySearchMode
import platform.arkui.ArkUI_AccessibilityFocusType
import platform.arkui.ArkUI_AccessibilityFocusMoveDirection
import platform.arkui.ArkUI_Accessibility_ActionType
import platform.ArkUI.ArkUI_NativeModule.*
import platform.ArkUI.ArkUI_Accessibility.*
import platform.ArkUI.ArkUI_RenderNodeUtils.*
import platform.ArkUI.OH_NativeXComponent.*
import kotlinx.cinterop.*
import androidx.compose.ui.unit.IntOffset

import androidx.compose.ui.platform.AccessibilityManager

internal sealed interface AccessibilityProviderHost {
    fun obtainProvider(): ArkUIAccessibilityProvider
}

internal class XComponentAccessibilityProviderHost(
    private val component: OHNativeXComponent,
    private val isComponentAlive: () -> Boolean = { true },
) : AccessibilityProviderHost {
    override fun obtainProvider(): ArkUIAccessibilityProvider {
        if (component == null) {
            kLog.w("ComposeA11y:", "XComponent provider host has no component")
            return null
        }
        if (!isComponentAlive()) {
            kLog.w("ComposeA11y:", "XComponent provider host skipped: component no longer alive")
            return null
        }
        return memScoped {
            val providerPtr = alloc<CPointerVar<cnames.structs.ArkUI_AccessibilityProvider>>()
            platform.ArkUI.OH_NativeXComponent.OH_NativeXComponent_GetNativeAccessibilityProvider(component, providerPtr.ptr)
            providerPtr.value
        }
    }
}

internal class FrameNodeAccessibilityProviderHost(
    private val composeId: String,
) : AccessibilityProviderHost {
    override fun obtainProvider(): ArkUIAccessibilityProvider {
        return memScoped {
            androidx_compose_ui_arkui_utils_accessibilityProviderFromComposeId(composeId.cstr.ptr)
        }?.reinterpret<cnames.structs.ArkUI_AccessibilityProvider>()
    }
}

internal class SemanticsOwnerListenerImpl(
    private val host: AccessibilityProviderHost,
    private val controller: WeakReference<androidx.compose.ui.arkui.InternalArkUIViewController>? = null,
    private val accessibilityManager: AccessibilityManager? = null,
    private val onNavigationStable: (Int) -> Unit = {}
) :
    PlatformContext.SemanticsOwnerListener {
    private val semanticsOwners = linkedSetOf<SemanticsOwner>()

    internal val currentSemanticsOwner: SemanticsOwner?
        get() = semanticsOwners.lastOrNull()

    private val instanceId = "CMP_${this.hashCode()}"
    private val registeredControllerId: String? = controller?.get()?.id
    private var nativeInstanceId: CPointer<ByteVar>? = null
    
    // Zero Ambiguity: Use FQN for struct allocation to ensure correct ABI layout
    private val callbacks = nativeHeap.alloc<platform.ArkUI.ArkUI_Accessibility.ArkUI_AccessibilityProviderCallbacksWithInstance> {
        findAccessibilityNodeInfosById = FindAccessibilityNodeInfosById
        findAccessibilityNodeInfosByText = FindAccessibilityNodeInfosByText
        findFocusedAccessibilityNode = FindFocusedAccessibilityNode
        findNextFocusAccessibilityNode = FindNextFocusAccessibilityNode
        executeAccessibilityAction = ExecuteAccessibilityAction
        getAccessibilityNodeCursorPosition = GetAccessibilityNodeCursorPosition
        clearFocusedFocusAccessibilityNode = ClearFocusedFocusAccessibilityNode
    }

    private var provider: ArkUIAccessibilityProvider = null

    init {
        if (!registeredControllerId.isNullOrEmpty()) {
            ListenersByControllerId[registeredControllerId] = this
        }
        AllListeners.add(this)
        ensureProviderRegistered("init")
    }

    fun dispose() {
        if (!registeredControllerId.isNullOrEmpty() && ListenersByControllerId[registeredControllerId] === this) {
            ListenersByControllerId.remove(registeredControllerId)
        }
        AllListeners.remove(this)
        // Arm the mediator guard *before* the engine forgets this instance: a concurrent
        // sendEvent would otherwise reach OH_ArkUI_SendAccessibilityAsyncEvent with a provider
        // whose instance callbacks are already gone (crash inside
        // ArkUI_AccessibilityProvider::SendAccessibilityAsyncEvent). dispose() also sets this,
        // but only after the unregister below.
        AccessibilityMediatorsByInstance[instanceId]?.forEach { it.providerUnregistered = true }
        // You must always log out of the native provider; session may be false when the session is closed, skipping can cause leaks and ghost callbacks.
        provider?.let { currentProvider ->
            val unregisterCode = platform.ArkUI.ArkUI_Accessibility.OH_ArkUI_AccessibilityProviderRegisterCallbackWithInstance(
                instanceId,
                currentProvider,
                null
            )
            if (unregisterCode != ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL) {
                kLog.w(
                    "ComposeA11y:",
                    "OH_ArkUI_AccessibilityProviderRegisterCallbackWithInstance(dispose) failed code=$unregisterCode instanceId=$instanceId",
                )
            }
        }
        unregisterAllMediators(instanceId)
        nativeHeap.free(callbacks)
    }

    /**
     * Skia: XComponent FrameNode may arrive after mediator init. Re-try Provider obtain so
     * callbacks bind to the same NodeHandle used as ExportTree Bind owner.
     */
    fun onAccessibilityOwnerFrameNodeReady() {
        if (!ensureProviderRegistered("ownerFrameNodeReady")) return
        // Provider Arrive later than owner (Fusion/FrameNode known race): Provider not ready at append will leave early,
        // Mediator Never create-- a11y OFF latch does not take effect (UI Viewer Empty). Provider ready to build.
        ensureMediatorsForCurrentOwners()
    }

    private fun ensureProviderRegistered(reason: String): Boolean {
        if (provider != null) {
            rebindMediatorProviders(provider)
            return true
        }
        val obtainedProvider = host.obtainProvider()
        if (obtainedProvider == null) {
            kLog.w("ComposeA11y:", "accessibility provider unavailable", reason)
            return false
        }
        provider = obtainedProvider
        val registerCode = platform.ArkUI.ArkUI_Accessibility.OH_ArkUI_AccessibilityProviderRegisterCallbackWithInstance(
            instanceId,
            obtainedProvider,
            callbacks.ptr
        )
        if (registerCode != ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL) {
            provider = null
            kLog.w(
                "ComposeA11y:",
                "OH_ArkUI_AccessibilityProviderRegisterCallbackWithInstance($reason) failed code=$registerCode instanceId=$instanceId",
            )
            return false
        }
        kLog.d("ComposeA11y:", "accessibility provider registered", reason, instanceId)
        rebindMediatorProviders(obtainedProvider)
        return true
    }

    private fun rebindMediatorProviders(newProvider: ArkUIAccessibilityProvider) {
        AccessibilityMediatorsByInstance[instanceId]?.forEach { it.rebindProvider(newProvider) }
    }



    //region Ohos Code
    override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {
        // While the Inspect latch is on (accessibility off, UI Viewer open), keep going so
        // the Find cache stays dirty. Otherwise return immediately and keep the old zero cost.
        if (!accessibilitySessionEnabled && !hasInspectLatchMediator(instanceId)) return
        findMediatorByInstanceId(instanceId, semanticsOwner)?.onLayoutChange(semanticsNodeId)
    }
    //endregion


    override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
        appendSemanticsOwner(semanticsOwner, repairing = false)
    }

    /**
     * The registration process is shared between first append and build. The only difference between the two is overlay focus bookkeeping:
     * Supplement occurs on setAccessibilityEnabledGlobally set session=true After that, if multiplexing bookkeeping will put ** across instances**
     * Focus id pushed into shared preOverlayAccessibilityFocusIdStack, focus retrogression after contamination shell is closed, so skip during repairing.
     */
    private fun appendSemanticsOwner(semanticsOwner: SemanticsOwner, repairing: Boolean) {
        semanticsOwners.remove(semanticsOwner)
        semanticsOwners.add(semanticsOwner)

        controller?.get()?.semanticsOwner = semanticsOwner

        // Accessibility off: if the Inspect latch is already open because UI Viewer or
        // hidumper must read the tree, still register the Provider and Mediator.
        // Otherwise the Mediator is never created. A soft-off setStructureQueryEnabled(true)
        // then hits an empty list, Find never gets a mediator, and UI Viewer cannot see
        // CMP nodes while accessibility is closed.
        if (!accessibilitySessionEnabled && !accessibilityInspectLatchUnattended) return
        if (!ensureProviderRegistered("onSemanticsOwnerAppended")) return
        val currentProvider = provider ?: return

        val mediatorsInInstance = AccessibilityMediatorsByInstance[instanceId]
        val existingBeforeAppend = mediatorsInInstance?.toList() ?: emptyList()

        if (!repairing && accessibilitySessionEnabled) {
            // Before a Dialog or Popup attaches, record the top Mediator's accessibility virtual id.
            // Restore it when the overlay closes. The stack allows nested layers.
            val allMediators = AccessibilityMediatorsByInstance.values.flatten().toList()
            if (allMediators.isNotEmpty()) {
                val topId = allMediators.asReversed()
                    .firstOrNull { it.peekAccessibilityFocusVirtualId() > 0 }
                    ?.peekAccessibilityFocusVirtualId() ?: -1
                if (topId > 0) {
                    preOverlayAccessibilityFocusIdStack.addLast(topId)
                }
            }

            // Clear only existing overlay Mediators, not the first main one. If only the
            // main scene exists, do not forceClearFocus. After a main CLEAR the host grabs
            // the bottom-bar Back, and closing the popup cannot restore main content.
            if (existingBeforeAppend.size > 1) {
                existingBeforeAppend.drop(1).asReversed().forEach { it.forceClearFocus() }
            }
        }
        
        // If there's already a mediator in this instance, the new one is an overlay (Dialog/Popup)
        val isOverlay = existingBeforeAppend.isNotEmpty() ||
                        semanticsOwner.rootSemanticsNode.config.contains(androidx.compose.ui.semantics.SemanticsProperties.IsPopup) ||
                        semanticsOwner.rootSemanticsNode.config.contains(androidx.compose.ui.semantics.SemanticsProperties.IsDialog)
        
        val mediator = AccessibilityMediator(
            semanticsOwner,
            currentProvider,
            {},
            onNavigationStable,
            isOverlayMediator = isOverlay,
            hostArkUIViewControllerId = controller?.get()?.id ?: "",
            accessibilityManager = accessibilityManager,
        )
        registerMediator(instanceId, mediator)
        
        // Messenger may call setEnabled(true) before any Mediator exists, so the map is empty.
        // The new mediator must get that per-mediator switch. Otherwise Find and Execute
        // return early because accessibilityEnabled is false, and the first-frame tree is invisible.
        if (accessibilitySessionEnabled) {
            mediator.setAccessibilityEnabled(true)
        }

        // Accessibility off and the session inactive: the latch is opened when the Mediator
        // is constructed, from accessibilityInspectLatchUnattended, so UI Viewer and hidumper
        // can read the tree. No log line means the latch is not open. A log line with an
        // empty UI Viewer means Find never reached the Provider, so change the ExportTree direction.
        if (mediator.isInspectLatchOnly) {
            kLog.w(
                "ComposeA11y:",
                "Inspect latch pre-enabled for UI Viewer (a11y OFF) rootId=",
                semanticsOwner.rootSemanticsNode.id,
            )
        }
        
        // Cross-XComponent heuristic owner. See OhosComposeControllerIdContracts.
        // Several main scenes must not all take the default focus.
        // reconcileNavigationWinnerFlags is obsolete. shouldEmitPageNavigationAccessibilitySignalsToHost decides.
        
        mediator.onSemanticsOwnerAppended(semanticsOwner)
        val offset = (controller?.get() as? ComposeArkUIViewContainer)?.windowContext?.positionInWindow
        if (offset != null && offset.isSpecified) {
            mediator.updateWindowOffset(IntOffset(offset.x.toInt(), offset.y.toInt()))
        }
        if (COMPOSE_A11Y_PLATFORM_TRACE) {
            kLog.d("ComposeA11y:", "onSemanticsOwnerAppended", "rootId=", semanticsOwner.rootSemanticsNode.id)
        }
    }

    override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
        semanticsOwners.remove(semanticsOwner)
        val removedMediator = findMediatorByInstanceId(instanceId, semanticsOwner)
        if (accessibilitySessionEnabled) {
            val allMediators = AccessibilityMediatorsByInstance.values.flatten().toList()
            if (allMediators.size > 1) {
                removedMediator?.let { m ->
                    val fid = m.peekAccessibilityFocusVirtualId()

                    // pendingStale is one slot. A later dispose of the overlay mediator drops its pending.
                    // If leaf is recorded and then root on the same mediator, root overwrites leaf
                    // and the host still GAINs the removed leaf id. Record on the primary mediator,
                    // root first and then leaf, so the final pending is the leaf the reader focuses.
                    AccessibilityMediatorsByInstance[instanceId]?.firstOrNull { !it.isOverlayMediator }?.let { primary ->
                        val overlayRootId = semanticsOwner.rootSemanticsNode.id
                        primary.markVirtualIdStaleForHostKitSync(overlayRootId)
                        if (fid > 0) {
                            primary.markVirtualIdStaleForHostKitSync(fid)
                        }
                    }
                }
            }
        }
        // P0 FIX: Restore focus BEFORE disposing the mediator. 
        // If we dispose first, the native XComponent removal triggers an ArkUI "focus loss" storm
        // that ignores our subsequent restoration signals.
        if (accessibilitySessionEnabled) {
            val target = resolveNotifyPageChangedTargetAfterOverlayDismissed()
            if (target > 0) {
                // This "pins" the focus on the main page before the overlay's native view vanishes.
            }
        }

        // PAGE_OPEN is sent on the overlay root. Send PAGE_CLOSE before dispose, then the
        // main-scene restore sends the main root PAGE_CLOSE, 2048, and 32768.
        // Do not let overlay-root PAGE_STATE during dispose race a lookup of a removed split id (-10002).
        removedMediator?.emitOverlayPageCloseBeforeUnregister()

        unregisterMediator(instanceId, semanticsOwner)?.dispose()
        
        if (accessibilitySessionEnabled) {
            notifyMediatorsAfterPeerSemanticsOwnerRemoved()
        }
    }

    override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {
        androidx.compose.ui.window.rotationA11yDiagLog {
            "onSemanticsChange rootBounds=${semanticsOwner.rootSemanticsNode.boundsInWindow}"
        }
        // Same as onLayoutChange: Inspect latch (a11y OFF + UI Viewer) still needs to keep Find* cache dirty flag.
        if (!accessibilitySessionEnabled && !hasInspectLatchMediator(instanceId)) return
        findMediatorByInstanceId(instanceId, semanticsOwner)?.onSemanticsChange()
    }

    /**
     * Second line of defense: create a Mediator for every current semantics owner that lacks one.
     *
     * Covers three timings: append before accessibility turns on; the Provider arrives after
     * the owner, so append returned early; and append while the session is off after
     * [accessibilityInspectLatchUnattended] is set false (lazy semantics).
     * Walk every owner, not only lastOrNull. With a main scene plus an overlay, skipping
     * the main root makes a later Find of that id land on the overlay Mediator.
     */
    private fun ensureMediatorsForCurrentOwners() {
        semanticsOwners.toList().forEach { owner ->
            if (findMediatorByInstanceId(instanceId, owner) != null) return@forEach
            kLog.w(
                "ComposeA11y:",
                "rebuild missing mediator instanceId=$instanceId rootId=",
                owner.rootSemanticsNode.id,
            )
            appendSemanticsOwner(owner, repairing = true)
        }
    }

    internal companion object ArkUIXComponentAccessibility {
        internal val AccessibilityMediatorsByInstance = mutableMapOf<String, MutableList<AccessibilityMediator>>()
        private val MediatorsByControllerId = mutableMapOf<String, MutableList<AccessibilityMediator>>()
        /** Skia owner FrameNode ready → rebind Provider to same NodeHandle as ExportTree Bind. */
        private val ListenersByControllerId = mutableMapOf<String, SemanticsOwnerListenerImpl>()

        internal fun notifyOwnerFrameNodeReady(controllerId: String) {
            if (controllerId.isEmpty()) return
            ListenersByControllerId[controllerId]?.onAccessibilityOwnerFrameNodeReady()
        }

        /**
         * The native NodeHandle of [composeId] is being unregistered, so the engine-side provider
         * may be freed (or replaced by a new object Kotlin cannot track). Drop every cached
         * pointer for that instance before the native call: Accessibility.sendEvent() dereferences
         * any non-null pointer, so a flag alone still faults inside
         * ArkUI_AccessibilityProvider::SendAccessibilityAsyncEvent during teardown.
         */
        internal fun onNodeHandleReleased(composeId: String) {
            if (composeId.isEmpty()) return
            ListenersByControllerId[composeId]?.provider = null
            MediatorsByControllerId[composeId]?.forEach { it.onNodeHandleReleased() }
        }
        
        internal val mediatorCount: Int get() = AccessibilityMediatorsByInstance.values.sumOf { it.size }

        /** ArkUI Bridging Layer General trace; off by default to avoid Find* Execute* hot path brushing. */
        private const val COMPOSE_A11Y_PLATFORM_TRACE = false

        /**
         * Is there an Inspect latch only Mediator for this instance (system a11y OFF but UI Viewer / hidumper needs to read the tree)?
         * Heating path callback (onLayoutChange / onSemanticsChange) determines whether to continue when the session is OFF.
         */
        internal fun hasInspectLatchMediator(id: String): Boolean =
            AccessibilityMediatorsByInstance[id]?.any { it.isInspectLatchOnly } == true

        /**
         * All active Listeners (with the full set of listeners, not indexed by controller id
         * [ListenersByControllerId] does not register when the controller id is empty.
         */
        private val AllListeners = mutableSetOf<SemanticsOwnerListenerImpl>()

        /**
         * Entry used when accessibility turns from off to on.
         *
         * Covers two timings: append before accessibility turns on, or append while the
         * session is off after [accessibilityInspectLatchUnattended] is set false.
         */
        internal fun ensureMediatorsForKnownOwners() {
            AllListeners.toList().forEach { it.ensureMediatorsForCurrentOwners() }
        }

        internal fun registerMediator(id: String, mediator: AccessibilityMediator) {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "Registering mediator for instanceId $id")
            }
            val list = AccessibilityMediatorsByInstance.getOrPut(id) { mutableListOf() }
            list.add(mediator)
            val controllerId = mediator.hostArkUIViewControllerId
            if (!controllerId.isNullOrEmpty()) {
                MediatorsByControllerId.getOrPut(controllerId) { mutableListOf() }.add(mediator)
            }
        }

        private fun removeMediatorFromControllerIndex(mediator: AccessibilityMediator) {
            val controllerId = mediator.hostArkUIViewControllerId ?: return
            if (controllerId.isEmpty()) return
            val list = MediatorsByControllerId[controllerId] ?: return
            list.remove(mediator)
            if (list.isEmpty()) {
                MediatorsByControllerId.remove(controllerId)
            }
        }
        
        internal fun unregisterAllMediators(id: String) {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "Unregistering all mediators for instanceId $id")
            }
            AccessibilityMediatorsByInstance.remove(id)?.forEach {
                removeMediatorFromControllerIndex(it)
                it.dispose()
            }
        }
        
        internal fun unregisterMediator(id: String, semanticsOwner: SemanticsOwner): AccessibilityMediator? {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "Unregistering mediator for instanceId $id")
            }
            val list = AccessibilityMediatorsByInstance[id] ?: return null
            val removed = list.find { it.semanticsOwner == semanticsOwner }
            if (removed != null) {
                list.remove(removed)
                removeMediatorFromControllerIndex(removed)
                if (list.isEmpty()) {
                    AccessibilityMediatorsByInstance.remove(id)
                }
            }
            return removed
        }
        
        internal fun findMediatorByInstanceId(id: String, semanticsOwner: SemanticsOwner): AccessibilityMediator? {
            val list = AccessibilityMediatorsByInstance[id] ?: return null
            if (list.size == 1) {
                val first = list[0]
                if (first.semanticsOwner == semanticsOwner) return first
            }
            return list.find { it.semanticsOwner == semanticsOwner }
        }

        internal fun findPrimaryMediator(): AccessibilityMediator? {
            // Find the most recently active non-overlay mediator across all instances
            return AccessibilityMediatorsByInstance.values.flatten().lastOrNull { !it.isOverlayMediator }
        }

        private fun mainSceneMediatorsPerOhosInstance(): List<AccessibilityMediator> =
            AccessibilityMediatorsByInstance.values.mapNotNull { list ->
                list.firstOrNull { !it.isOverlayMediator }
            }

        /**
         * When several main scenes cannot be told apart by the controller string, pick the
         * single main [AccessibilityMediator] that sends whole-page and first-focus signals.
         */
        private fun pickSoleMainWhenAmbiguous(mains: List<AccessibilityMediator>): AccessibilityMediator =
            mains.minWith(
                compareBy<AccessibilityMediator> { it.hostArkUIViewControllerId }
                    .thenBy { it.semanticsOwner.rootSemanticsNode.id },
            )

        /**
         * At most one main scene, besides the overlay stack, may send navigation signals.
         * - If several instances share [hostArkUIViewControllerId] and all match the heuristic
         * owner, the old logic made every instance's main a winner. Returning home then made
         * each Skia surface send 32768, and the title was spoken more than once (1.log).
         */
        private fun computeGlobalNavigationWinnerMain(ownerId: String?): AccessibilityMediator? {
            val mains = mainSceneMediatorsPerOhosInstance()
            if (mains.isEmpty()) return null
            if (mains.size == 1) return mains.first()
            if (ownerId != null) {
                val candidates = mains.filter { it.hostArkUIViewControllerId == ownerId }
                if (candidates.isNotEmpty()) {
                    return candidates.minWith(compareBy { it.semanticsOwner.rootSemanticsNode.id })
                }
            }
            return pickSoleMainWhenAmbiguous(mains)
        }

        /**
         * Which [AccessibilityMediator.hostArkUIViewControllerId] owns page-level default
         * accessibility and first focus. One rule, no extra configuration.
         * - One main scene: that controller.
         * - Several mains: prefer [OhosComposeControllerIdContracts.AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID],
         *   the first auto-generated id `Compose_0`. Otherwise the lexicographic minimum.
         * - Every controller id empty: no owner. Do not call [refreshPageShowFocusGlobally].
         *   Whole-page arbitration is [computeGlobalNavigationWinnerMain].
         */
        internal fun heuristicPageFocusOwnerControllerId(): String? {
            val mains = mainSceneMediatorsPerOhosInstance().filter { it.hostArkUIViewControllerId.isNotEmpty() }
            if (mains.isEmpty()) return null
            if (mains.size == 1) return mains.first().hostArkUIViewControllerId
            val primary = OhosComposeControllerIdContracts.AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID
            if (mains.any { it.hostArkUIViewControllerId == primary }) return primary
            return mains.minOf { it.hostArkUIViewControllerId }
        }

        internal fun findHeuristicPageFocusOwnerMainMediator(): AccessibilityMediator? =
            computeGlobalNavigationWinnerMain(heuristicPageFocusOwnerControllerId())


        /** Only the heuristic owner runs a global focus clear in
         * ComposeSceneMediator.onPageShow. Skip when there is no owner. */
        internal fun shouldRunPageShowGlobalFocusClear(controllerId: String): Boolean {
            val owner = heuristicPageFocusOwnerControllerId()
            return owner != null && owner == controllerId
        }

        /**
         * When several mains exist and a heuristic owner was chosen, only that main sends
         * whole-page navigation (PAGE_STATE and stableScan). Other mains only sync the
         * internal semantics snapshot, so embeds on one page do not each send 32 and 2048.
         * - An overlay always sends. Each XComponent is independent.
         * - One main globally: that one sends.
         * - Several mains: only the one chosen by [computeGlobalNavigationWinnerMain],
         *   including the deterministic sole main when there is no owner or the controller
         *   ids are duplicated.
         */
        private var activeNavigationMediator: AccessibilityMediator? = null

        internal fun setActiveNavigationMediator(mediator: AccessibilityMediator?) {
            activeNavigationMediator = mediator
        }

        internal fun shouldEmitPageNavigationAccessibilitySignalsToHost(mediator: AccessibilityMediator): Boolean {
            if (mediator.isOverlayMediator) return true
            val mains = mainSceneMediatorsPerOhosInstance()
            if (mains.size <= 1) return true
            
            // P3 FIX: Prioritize the mediator that is actually navigating.
            activeNavigationMediator?.let { return mediator === it }
            
            // Fallback: If no navigation is active, use the global heuristic winner (typically the first main scene).
            val winner = computeGlobalNavigationWinnerMain(heuristicPageFocusOwnerControllerId())
            return mediator === winner
        }

        /**
         * Before each extra Dialog or Popup gets its own [SemanticsOwner], push the current
         * accessibility focus onto the stack when one exists.
         * [resolveNotifyPageChangedTargetAfterOverlayDismissed] pops it and checks that
         * the id is still in the tree after the overlay is removed.
         */
        private val preOverlayAccessibilityFocusIdStack = ArrayDeque<Int>()

        /**
         * False while accessibility is off: Find and Execute have not run, and
         * setAccessibilityEnabledGlobally(true) has not been called.
         * onLayoutChange and onSemanticsChange then return immediately, with no map lookup
         * and no mediator call, so the hot path stays cheap.
         */
        @Volatile
        internal var accessibilitySessionEnabled = false
            private set

        internal fun markAccessibilitySessionEnabled(enabled: Boolean) {
            accessibilitySessionEnabled = enabled
        }

        /** Hot path asynchronous full open whether in transit. */
        @Volatile
        private var asyncFullEnablePending = false

        /** Bump to cancel a queued async full-enable (reader off, or switch to sync full-enable). */
        @Volatile
        private var asyncFullEnableSeq = 0

        private val accessibilityBootstrapScope =
            CoroutineScope(SupervisorJob() + Dispatchers.Main)

        /**
         * Matches [ClearFocusedFocusAccessibilityNode]: prefer the top Mediator
         * that still holds the accessibility focus id.
         * 
         * Multi-instance optimization: If none of the instances holds focus, the default value is returned to the value corresponding to "Master Mediator."
         */
        internal fun peekGlobalAccessibilityFocusVirtualId(): Int {
            val ordered = AccessibilityMediatorsByInstance.values.flatten()
            // If some instance holds focus, return that focus id.
            // Search from the top so an overlay is preferred over the scene under it.
            val holder = ordered.asReversed().firstOrNull { it.peekAccessibilityFocusVirtualId() != -1 }
            if (holder != null) return holder.peekAccessibilityFocusVirtualId()

            // If no instance holds focus, return the primary Mediator's id, usually -1.
            return findPrimaryMediator()?.peekAccessibilityFocusVirtualId() ?: -1
        }

        /**
         * After the main scene's navigation has settled, if focus is already on
         * [targetVirtualId] and the geometry is valid, skip the whole ArkTS notify.
         * Otherwise [accessibilityFocusClear] drops focus onto the host's native FAB.
         */
        internal fun shouldSkipArkTsNotifyPageChangedForStableTarget(targetVirtualId: Int): Boolean {
            if (targetVirtualId <= 0) return false
            val ordered = AccessibilityMediatorsByInstance.values.flatten()
            val holder = ordered.asReversed().firstOrNull { it.peekAccessibilityFocusVirtualId() != -1 }
            val mediator = holder ?: findPrimaryMediator() ?: return false
            return mediator.shouldSkipArkTsPageNotifyForStableNavigationTarget(targetVirtualId)
        }

        /**
         * After the overlay [SemanticsOwner] is removed: restore focus if the main scene
         * still holds the virtual id from before the popup, or a stacked id that is
         * still in the tree. Otherwise fall back to the main root.
         */
        internal fun resolveNotifyPageChangedTargetAfterOverlayDismissed(): Int {
            val mediators = AccessibilityMediatorsByInstance.values.flatten()
            val primary = mediators.firstOrNull()
            val peek = peekGlobalAccessibilityFocusVirtualId()
            if (peek > 0 && primary != null && peek in primary) {
                primary.restoreAccessibilityFocusAfterOverlayDismiss(peek)
                return peek
            }
            while (preOverlayAccessibilityFocusIdStack.isNotEmpty()) {
                val candidate = preOverlayAccessibilityFocusIdStack.removeLast()
                if (candidate <= 0) continue
                val mediator = mediators.firstOrNull { candidate in it }
                if (mediator != null) {
                    mediator.restoreAccessibilityFocusAfterOverlayDismiss(candidate)
                    return candidate
                }
            }
            val primaryRoot = primary?.semanticsOwner?.rootSemanticsNode?.id ?: -1
            if (primaryRoot > 0) {
                // P0 FIX: Before falling back to root (which often defaults focus to the "Back" button),
                // check if there is an active input field in the primary mediator. 
                // This handles cases where accessibility focus was lost during overlay churn (Handles/Menu)
                // but the user is still actively typing in a TextField.
                val activeInputId = primary?.semanticsOwner?.findFocusedInputSemanticsNodeWithAdjustedBounds()?.semanticsNode?.id ?: -1
                val targetId = if (activeInputId > 0) activeInputId else primaryRoot
                
                if (COMPOSE_A11Y_PLATFORM_TRACE) {
                    kLog.d("ComposeA11y:", "resolveNotifyPageChangedTargetAfterOverlayDismissed: fallback to targetId=$targetId (input=$activeInputId root=$primaryRoot)")
                }
                primary?.restoreAccessibilityFocusAfterOverlayDismiss(targetId)
                return targetId
            }
            return -1
        }
        
        internal fun notifyMediatorsAfterPeerSemanticsOwnerRemoved() {
            if (!accessibilitySessionEnabled) return
            AccessibilityMediatorsByInstance.values.flatten().forEach { it.onSemanticsChange() }
        }

        /** Called by Messenger, etc.: When the host/ArkTS knows that the user has closed the accessibility, it can be sent. setEnabled(false) To stop subsequent cache updates. */
        internal fun setAccessibilityEnabledGlobally(
            enabled: Boolean,
            screenReaderEnabled: Boolean = false,
            animationReduceEnabled: Boolean = false,
            touchMode: Int = 0,
            seniorModeEnabled: Boolean = false
        ) {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d(
                    "ComposeA11y:",
                    "setAccessibilityEnabledGlobally",
                    enabled,
                    "screenReader=$screenReaderEnabled",
                    "animationReduce=$animationReduceEnabled",
                    "touchMode=$touchMode",
                    "seniorMode=$seniorModeEnabled",
                    "mediatorCount=",
                    mediatorCount,
                )
            }
            if (!enabled) {
                // Soft-off: stop Full hot path (session + mediator Full), keep Inspect latch so
                // UI Viewer / hidumper still get CMP ElementInfo while system a11y is OFF.
                asyncFullEnableSeq++
                asyncFullEnablePending = false
                markAccessibilitySessionEnabled(false)
                AccessibilityMediatorsByInstance.values.flatten().forEach {
                    it.setAccessibilityEnabled(
                        enabled = false,
                        screenReaderEnabled = screenReaderEnabled,
                        animationReduceEnabled = animationReduceEnabled,
                        touchMode = touchMode,
                        seniorModeEnabled = seniorModeEnabled,
                    )
                    it.setStructureQueryEnabled(true)
                }
                return
            }
            markAccessibilitySessionEnabled(true)
            // Second line of defense. Append while accessibility is off does not create a
            // Mediator, and this function only walks mediators that already exist.
            // Fill the missing ones, or the first Find after turning accessibility on
            // still returns nothing (global count 0) for the reader and UI Viewer.
            ensureMediatorsForKnownOwners()
            AccessibilityMediatorsByInstance.values.flatten().forEach { 
                it.setAccessibilityEnabled(
                    enabled = true,
                    screenReaderEnabled = screenReaderEnabled,
                    animationReduceEnabled = animationReduceEnabled,
                    touchMode = touchMode,
                    seniorModeEnabled = seniorModeEnabled
                )
            }
            // Several XComponents on one page each run kotlinPageShow and call setEnabled(true).
            // shouldEmitPageNavigationAccessibilitySignalsToHost decides which one sends.
            // reconcile no longer has to be triggered by hand.
        }

        /**
         * Global refresh entry when page returns to foreground.
         * The old path always cleared focus, so a restored focus fell back to the host
         * default, often Back. Each Mediator's onPageShow now keeps the current focus
         * and refreshes it with requestFocusId when one is available.
         */
        private var lastPageShowFocusRefreshInvokeMs: Long = 0L

        internal fun refreshPageShowFocusGlobally() {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "refreshPageShowFocusGlobally")
            }
            val now = org.jetbrains.skiko.currentNanoTime() / 1_000_000
            if (now - lastPageShowFocusRefreshInvokeMs < 600L) {
                if (COMPOSE_A11Y_PLATFORM_TRACE) {
                    kLog.d("ComposeA11y:", "refreshPageShowFocusGlobally: DEBOUNCED (called <600ms gap)")
                }
                return
            }
            lastPageShowFocusRefreshInvokeMs = now

            if (!accessibilitySessionEnabled) return
            val allMediators = AccessibilityMediatorsByInstance.values.flatten()
            if (allMediators.isNotEmpty()) {
                allMediators.forEach { it.onPageShow() }
            }
        }

        /**
         * Called when the accessibility finger / focus exited the XComponent boundary.
         * Triggers a focus handoff for a specific SemanticsOwner.
         */
        internal fun onAccessibilityBoundaryExit(semanticsOwner: SemanticsOwner) {
            if (!accessibilitySessionEnabled) return
            AccessibilityMediatorsByInstance.values.flatten().find { it.semanticsOwner === semanticsOwner }
                ?.onAccessibilityBoundaryExit()
        }

        /**
         * Triggers a focus handoff across all active mediators.
         */
        internal fun onAccessibilityBoundaryExitGlobally() {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "onAccessibilityBoundaryExitGlobally")
            }
            if (!accessibilitySessionEnabled) return
            AccessibilityMediatorsByInstance.values.flatten().forEach { it.onAccessibilityBoundaryExit() }
        }

        /**
         * Updates the window offset for all active mediators.
         * Used to map local CMP coordinates to global screen coordinates.
         */
        internal fun updateWindowOffsetGlobally(x: Int, y: Int) {
            val offset = androidx.compose.ui.unit.IntOffset(x, y)
            AccessibilityMediatorsByInstance.values.flatten().forEach { it.updateWindowOffset(offset) }
        }

        /**
         * Updates the window offset for a specific SemanticsOwner.
         */
        internal fun updateWindowOffset(semanticsOwner: SemanticsOwner, offset: IntOffset) {
            AccessibilityMediatorsByInstance.values.flatten().find { it.semanticsOwner === semanticsOwner }
                ?.updateWindowOffset(offset)
        }

        /**
         * Dedupes across instances: timestamp, in ms, of the last successful notifyNavigationFinished.
         */
        @Volatile private var lastNavigationFinishedInvokeMs: Long = 0L

        internal fun notifyNavigationFinishedGlobally(targetId: Int = -1) {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "notifyNavigationFinishedGlobally, targetId=$targetId")
            }
            if (!accessibilitySessionEnabled) return
            val nowMs = org.jetbrains.skiko.currentNanoTime() / 1_000_000
            if (nowMs - lastNavigationFinishedInvokeMs < 600L) {
                if (COMPOSE_A11Y_PLATFORM_TRACE) {
                    kLog.d("ComposeA11y:", "notifyNavigationFinishedGlobally DEDUP: skipping (lastInvoke=${lastNavigationFinishedInvokeMs}, now=$nowMs)")
                }
                return
            }
            lastNavigationFinishedInvokeMs = nowMs
            if (targetId > 0) {
                val targetMediator = AccessibilityMediatorsByInstance.values.flatten().find { targetId in it }
                if (targetMediator != null) {
                    targetMediator.notifyNavigationFinished(targetId)
                }
            } else {
                findHeuristicPageFocusOwnerMainMediator()?.notifyNavigationFinished(-1)
            }

        }

        /**
         * Notify all accessibility mediators about configuration changes (rotation, font size, theme, etc.).
         * This invalidates layout caches and triggers re-scanning of semantics tree.
         */
        internal fun onConfigurationUpdateGlobally() {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "onConfigurationUpdateGlobally, mediatorCount=$mediatorCount")
            }
            if (!accessibilitySessionEnabled) return
            AccessibilityMediatorsByInstance.values.flatten().forEach { it.onConfigurationUpdate() }
        }

        /**
         * Lightweight notification for screen orientation changes.
         * Only refreshes focus coordinates without full cache invalidation.
         */
        internal fun onOrientationChangedGlobally(orientation: androidx.compose.ui.platform.InterfaceOrientation) {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "onOrientationChangedGlobally, mediatorCount=$mediatorCount")
            }
            if (!accessibilitySessionEnabled) return
            AccessibilityMediatorsByInstance.values.flatten().forEach { it.onOrientationChanged(orientation) }
        }

        internal val FindAccessibilityNodeInfosById =
            staticCFunction { instanceId: CPointer<ByteVar>?, elementId: Long, mode: UInt, requestId: Int, elementList: ArkUIAccessibilityElementInfoList ->
                val tid = instanceId?.toKString() ?: "null"
                // FocusMoveSearchWithCondition. Moving back uses FindById for parent and childIds.
                // It does not have to enter FindNextFocus.
                kLog.w(
                    "ComposeA11y:",
                    "FindById instanceId=$tid id=$elementId mode=$mode req=$requestId",
                )
                withMainThread {
                    ensureAccessibilitySessionActive(allowSyncFullEnable = false)
                    val mediator = findAccessibilityMediator(tid, elementId)
                    val result = mediator?.findAccessibilityNodeInfosById(
                        elementId.toInt(), mode, requestId, elementList
                    ) ?: false
                    kLog.w(
                        "ComposeA11y:",
                        "FindById result=$result id=$elementId mode=$mode",
                    )
                    if (result) platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL else platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_FAILED
                }
            }

        internal val FindAccessibilityNodeInfosByText =
            staticCFunction { instanceId: CPointer<ByteVar>?, elementId: Long, text: CPointer<ByteVar>?, requestId: Int, elementList: ArkUIAccessibilityElementInfoList ->
                val tid = instanceId?.toKString() ?: "null"
                val searchText = text?.toKString() ?: ""
                withMainThread {
                    ensureAccessibilitySessionActive(allowSyncFullEnable = false)
                    val mediator = findAccessibilityMediator(tid, elementId)
                    val result = mediator?.findAccessibilityNodeInfosByText(
                        searchText, elementId.toInt(), requestId, elementList
                    ) ?: false
                    if (result) platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL else platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_FAILED
                }
            }

        internal val FindFocusedAccessibilityNode =
            staticCFunction { instanceId: CPointer<ByteVar>?, elementId: Long, type: platform.arkui.ArkUI_AccessibilityFocusType, requestId: Int, info: ArkUIAccessibilityElementInfo ->
                val tid = instanceId?.toKString() ?: "null"
                // Always WARN while diagnosing reverse: silence means host never entered child tree.
                kLog.w(
                    "ComposeA11y:",
                    "FindFocused instanceId=$tid id=$elementId type=$type",
                )
                withMainThread {
                    ensureAccessibilitySessionActive(allowSyncFullEnable = true)
                    val mediator = findAccessibilityMediator(tid, elementId)

                    val result = mediator?.findFocusedAccessibilityNode(
                        elementId.toInt(), type, requestId, info
                    ) ?: false
                    kLog.w(
                        "ComposeA11y:",
                        "FindFocused result=$result id=$elementId type=$type",
                    )
                    if (result) platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL else platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_FAILED
                }
            }

        internal val FindNextFocusAccessibilityNode =
            staticCFunction { instanceId: CPointer<ByteVar>?, elementId: Long, direction: platform.arkui.ArkUI_AccessibilityFocusMoveDirection, requestId: Int, info: ArkUIAccessibilityElementInfo ->
                val tid = instanceId?.toKString() ?: "null"
                // Always WARN: reverse swipe often never hits this (host Sinking); silence = not called.
                kLog.w(
                    "ComposeA11y:",
                    "FindNextFocus instanceId=$tid id=$elementId dir=$direction",
                )
                withMainThread {
                    ensureAccessibilitySessionActive(allowSyncFullEnable = false)
                    val mediator = findAccessibilityMediator(tid, elementId)

                    val result = mediator?.findNextFocusAccessibilityNode(
                        elementId.toInt(), direction, requestId, info
                    ) ?: false
                    kLog.w(
                        "ComposeA11y:",
                        "FindNextFocus result=$result id=$elementId dir=$direction",
                    )
                    if (result) platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL else platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_FAILED
                }
            }

        internal val ExecuteAccessibilityAction =
            staticCFunction { instanceId: CPointer<ByteVar>?, elementId: Long, action: platform.arkui.ArkUI_Accessibility_ActionType, actionArguments: ArkUIAccessibilityActionArguments, requestId: Int ->
                val tid = instanceId?.toKString() ?: "null"
                kLog.w(
                    "ComposeA11y:",
                    "ExecuteAction instanceId=$tid id=$elementId action=$action",
                )
                withMainThread {
                    ensureAccessibilitySessionActive(allowSyncFullEnable = true)
                    val mediator = findAccessibilityMediator(tid, elementId)

                    val result = mediator?.executeAccessibilityAction(
                        elementId.toInt(), action, actionArguments, requestId
                    ) ?: false
                    kLog.w(
                        "ComposeA11y:",
                        "ExecuteAction result=$result id=$elementId action=$action",
                    )
                    if (result) platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL else platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_FAILED
                }
            }

        internal val GetAccessibilityNodeCursorPosition =
            staticCFunction { instanceId: CPointer<ByteVar>?, elementId: Long, requestId: Int, index: CPointer<IntVar>? ->
                val tid = instanceId?.toKString() ?: "null"
                withMainThread {
                    ensureAccessibilitySessionActive(allowSyncFullEnable = true)
                    val mediator = findAccessibilityMediator(tid, elementId)

                    val pos = mediator?.getAccessibilityNodeCursorPosition(elementId.toInt(), requestId) ?: -1
                    if (pos >= 0 && index != null) {
                        index.pointed.value = pos
                        platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL
                    } else {
                        platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_FAILED
                    }
                }
            }

        internal val ClearFocusedFocusAccessibilityNode = staticCFunction { instanceId: CPointer<ByteVar>? ->
            val tid = instanceId?.toKString() ?: "null"
            withMainThread {
                ensureAccessibilitySessionActive(allowSyncFullEnable = true)
                val mediator = findAccessibilityMediator(tid, -1L)

                val result = mediator?.clearFocusedFocusAccessibilityNode() ?: false
                if (result) platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL 
                else platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_FAILED
            }
        }

        /**
         * Native callbacks bring the session up.
         *
         * - FindById, FindText, and FindNext use the Inspect structure query and do not
         *   open a Full session. UI Viewer can still read CMP ElementInfo while system
         *   accessibility is off. A Full-enable race with setEnabled(false) would empty
         *   the tree again.
         * - Execute, FindFocused, Cursor, and Clear use a synchronous full enable.
         *   That is the focus and event hot path.
         * - Soft-off, setEnabled(false), closes the session and Full and keeps the Inspect latch.
         */
        private fun ensureAccessibilitySessionActive(allowSyncFullEnable: Boolean) {
            if (allowSyncFullEnable) {
                // Execute / FindFocused / Cursor: Full session (events + sync).
                asyncFullEnableSeq++
                asyncFullEnablePending = false
                if (!accessibilitySessionEnabled) {
                    kLog.w("ComposeA11y:", "Accessibility session sync-activated by native callback")
                }
                setAccessibilityEnabledGlobally(true)
                return
            }

            // FindById / FindText / FindNext: Inspect latch only.
            // UI Viewer works with system a11y OFF — must NOT Full-enable (ArkTS would race
            // setEnabled(false) and empty the tree again). Structure dump only.
            val mediators = AccessibilityMediatorsByInstance.values.flatten()
            if (mediators.isEmpty()) {
                kLog.w("ComposeA11y:", "Find* Inspect: no mediators yet")
                return
            }
            var newly = 0
            for (m in mediators) {
                if (!m.isProviderQueryEnabled) {
                    m.setStructureQueryEnabled(true)
                    newly++
                }
            }
            if (newly > 0) {
                kLog.w(
                    "ComposeA11y:",
                    "Find* Inspect: structureQuery enabled count=$newly (CMP tree visible without a11y service)",
                )
            }
        }

        private fun findAccessibilityMediator(instanceId: String, elementId: Long): AccessibilityMediator? {
            val list = AccessibilityMediatorsByInstance[instanceId]
            if (list == null || list.isEmpty()) {
                // Robust Fallback: In some OS versions or edge cases, instanceId may be null or mismatched.
                // Route to the only active instance if possible.
                if (AccessibilityMediatorsByInstance.size == 1) {
                    val fallbackList = AccessibilityMediatorsByInstance.values.first()
                    if (elementId < 0) return fallbackList.lastOrNull()
                    return fallbackList.findLast { elementId.toInt() in it } ?: fallbackList.lastOrNull()
                }
                kLog.e("ComposeA11y:", "FAILED to find mediator for instanceId=$instanceId. Global Count=${AccessibilityMediatorsByInstance.size}")
                return null
            }
            if (elementId < 0) return list.lastOrNull()
            // Important: Look for the mediator that contains the node! Background elements still exist.
            val id = elementId.toInt()
            list.findLast { id in it }?.let { return it }
            return list.lastOrNull()
        }


        private fun <T> withMainThread(block: () -> T): T {
            return if (Dispatchers.Main.immediate.isDispatchNeeded(EmptyCoroutineContext)) {
                runBlocking(Dispatchers.Main) {
                    withAccessibilityQueryArena { block() }
                }
            } else {
                withAccessibilityQueryArena { block() }
            }
        }
    }
}
