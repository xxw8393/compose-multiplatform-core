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
) : AccessibilityProviderHost {
    override fun obtainProvider(): ArkUIAccessibilityProvider {
        if (component == null) {
            kLog.w("ComposeA11y:", "XComponent provider host has no component")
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
    private val controller: androidx.compose.ui.arkui.InternalArkUIViewController? = null,
    private val accessibilityManager: AccessibilityManager? = null,
    private val onNavigationStable: (Int) -> Unit = {}
) :
    PlatformContext.SemanticsOwnerListener {
    private val semanticsOwners = linkedSetOf<SemanticsOwner>()

    internal val currentSemanticsOwner: SemanticsOwner?
        get() = semanticsOwners.lastOrNull()

    private val instanceId = "CMP_${this.hashCode()}"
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
        val controllerId = controller?.id
        if (!controllerId.isNullOrEmpty()) {
            ListenersByControllerId[controllerId] = this
        }
        AllListeners.add(this)
        ensureProviderRegistered("init")
    }

    fun dispose() {
        val controllerId = controller?.id
        if (!controllerId.isNullOrEmpty() && ListenersByControllerId[controllerId] === this) {
            ListenersByControllerId.remove(controllerId)
        }
        AllListeners.remove(this)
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
        if (provider != null) return true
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
        return true
    }



    //region Ohos Code
    override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {
        // a11y OFF：Continue only if Inspect latch Mediator exists for this instance UI Viewer
        // In the rest of the case, keep the original zero overhead and leave early.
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

        controller?.semanticsOwner = semanticsOwner

        // a11y OFF：If the Inspect latch is pre-opened (UI Viewer / hidumper needs to read the tree), you still need to register the Provider and Mediator。
        // Otherwise Mediator never creates, soft-off setStructureQueryEnabled(true) falls on an empty list,
        // Provider Find* will never get mediator in callback → UI Viewer will not see CMP node when a11y is closed.
        if (!accessibilitySessionEnabled && !accessibilityInspectLatchUnattended) return
        if (!ensureProviderRegistered("onSemanticsOwnerAppended")) return
        val currentProvider = provider ?: return

        val mediatorsInInstance = AccessibilityMediatorsByInstance[instanceId]
        val existingBeforeAppend = mediatorsInInstance?.toList() ?: emptyList()

        if (!repairing && accessibilitySessionEnabled) {
            // Before attaching a Dialog/Popup, write down the barrier-free virtual id of the current top-level Mediator for rollback after the overlay is closed (the stack supports nested layers).
            val allMediators = AccessibilityMediatorsByInstance.values.flatten().toList()
            if (allMediators.isNotEmpty()) {
                val topId = allMediators.asReversed()
                    .firstOrNull { it.peekAccessibilityFocusVirtualId() > 0 }
                    ?.peekAccessibilityFocusVirtualId() ?: -1
                if (topId > 0) {
                    preOverlayAccessibilityFocusIdStack.addLast(topId)
                }
            }

            // Clear only existing shell Mediator (insert order is not the first); do not if there is only the main scene currently forceClearFocus：
            // Otherwise, Kit often immediately grabs the screen reading focus to the bottom column "Return" after the main scene CLEAR, and cannot restore the main content focus from the stack after closing the pop-up layer.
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
            hostArkUIViewControllerId = controller?.id ?: "",
            accessibilityManager = accessibilityManager,
        )
        registerMediator(instanceId, mediator)
        
        // Messenger Probably before Mediator was created. setEnabled(true)（The map is empty.)
        // New mediator needs to be added with per-mediator switch, otherwise Find*/Execute* callback cause
        // accessibilityEnabled==false Early return inside mediator, first frame tree not visible.
        if (accessibilitySessionEnabled) {
            mediator.setAccessibilityEnabled(true)
        }

        // a11y OFF（session inactive): latch is pressed when Mediator is constructed [accessibilityInspectLatchUnattended] Pre-opening,
        // UI Viewer / hidumper Readable tree. This log is used to distinguish between "latch not open"(no row) and
        // 「The system did not send Find* to Provider "(there is this line but UI Viewer still has no node → you need to go to ExportTree direction).
        if (mediator.isInspectLatchOnly) {
            kLog.w(
                "ComposeA11y:",
                "Inspect latch pre-enabled for UI Viewer (a11y OFF) rootId=",
                semanticsOwner.rootSemanticsNode.id,
            )
        }
        
        // Cross-XComponent heuristic owner (see [OhosComposeControllerIdContracts]），Avoid multiple main scenes competing for the default focus in parallel.
        // reconcileNavigationWinnerFlags Obsolete, now dynamically determined by shouldEmitPageNavigationAccessibilitySignalsToHost.
        
        mediator.onSemanticsOwnerAppended(semanticsOwner)
        val offset = (controller as? ComposeArkUIViewContainer)?.windowContext?.positionInWindow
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

                    // pendingStale For single slot: overlay mediator subsequently dispose will discard it pending；
                    // If leaf is first rooted on the same mediator, root will overwrite leaf, and the host will still issue the removed leaf id. GAIN。
                    // Write it down on primary, root first and then leaf, so that the final pending is leaf (consistent with the actual focus ID of screen reading).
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

        // PAGE_OPEN Send on overlay root; send PAGE_CLOSE before dispose, then main scene restore sends main root PAGE_CLOSE+2048+32768。
        // Avoid overlay root PAGE_STATE in first dispose and Kit fight for queries with split id removed-10002）。
        removedMediator?.emitOverlayPageCloseBeforeUnregister()

        unregisterMediator(instanceId, semanticsOwner)?.dispose()
        
        if (accessibilitySessionEnabled) {
            notifyMediatorsAfterPeerSemanticsOwnerRemoved()
        }
    }

    override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {
        // Same as onLayoutChange: Inspect latch (a11y OFF + UI Viewer) still needs to keep Find* cache dirty flag.
        if (!accessibilitySessionEnabled && !hasInspectLatchMediator(instanceId)) return
        findMediatorByInstanceId(instanceId, semanticsOwner)?.onSemanticsChange()
    }

    /**
     * Second line of defense: make up for the missing ones for the current ** all * semantic owners Mediator。
     *
     * Covers three types of timing: page append opens earlier than a11y;Provider arrives later than owner (append leaves early);
     * [accessibilityInspectLatchUnattended] append occurs after setting false to return lazy semantics session OFF。
     * You must traverse all owners instead of just looking at lastOrNull: when there are multiple owners (main scene + overlay), the main root node will be missed.
     * Then the Find* of the main root id can only fall on the overlay Mediator.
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
        private val AccessibilityMediatorsByInstance = mutableMapOf<String, MutableList<AccessibilityMediator>>()
        /** Skia owner FrameNode ready → rebind Provider to same NodeHandle as ExportTree Bind. */
        private val ListenersByControllerId = mutableMapOf<String, SemanticsOwnerListenerImpl>()

        internal fun notifyOwnerFrameNodeReady(controllerId: String) {
            if (controllerId.isEmpty()) return
            ListenersByControllerId[controllerId]?.onAccessibilityOwnerFrameNodeReady()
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
         * [ListenersByControllerId]，The latter does not register when the controller id is empty).
         */
        private val AllListeners = mutableSetOf<SemanticsOwnerListenerImpl>()

        /**
         * a11y The second line of defense is the second line of defense.
         *
         * Covers two types of timing: page append opens earlier than a11y; or [accessibilityInspectLatchUnattended]
         * When false is set to return to lazy semantics, append occurs on session OFF。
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
        }
        
        internal fun unregisterAllMediators(id: String) {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "Unregistering all mediators for instanceId $id")
            }
            AccessibilityMediatorsByInstance.remove(id)?.forEach { it.dispose() }
        }
        
        internal fun unregisterMediator(id: String, semanticsOwner: SemanticsOwner): AccessibilityMediator? {
            if (COMPOSE_A11Y_PLATFORM_TRACE) {
                kLog.d("ComposeA11y:", "Unregistering mediator for instanceId $id")
            }
            val list = AccessibilityMediatorsByInstance[id] ?: return null
            val removed = list.find { it.semanticsOwner == semanticsOwner }
            if (removed != null) {
                list.remove(removed)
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
         * In multi-master scenes, when "cannot be distinguished only by controller string", the ** unique ** master that sends the whole page/first focus signal to the outside is selected deterministically. [AccessibilityMediator]。
         */
        private fun pickSoleMainWhenAmbiguous(mains: List<AccessibilityMediator>): AccessibilityMediator =
            mains.minWith(
                compareBy<AccessibilityMediator> { it.hostArkUIViewControllerId }
                    .thenBy { it.semanticsOwner.rootSemanticsNode.id },
            )

        /**
         * Globally, at most one master scene (except overlay stack) is authorized to send navigation signals.
         * - Multiple instances configured with ** same** [hostArkUIViewControllerId] When both match the heuristic owner, the old logic will make the main of each instance winner → multiple Skia when returning to the home page "Compose - Skia" each issue 32768, title read multiple times (see 1.log）。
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
         * Heuristics identify "page level" default accessibility/first focus by which [AccessibilityMediator.hostArkUIViewControllerId] Responsible (zero configuration, single set of rules).
         * - Global Only one main scene → This controller；
         * - Multiple Main Scenes: if present [OhosComposeControllerIdContracts.AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID]（ArkTS first packet `Compose_0`）Select it; otherwise, take the ** dictionary order minimum value of each main scene id**；
         * - No non-empty controller id → ** No master **(does not trigger [refreshPageShowFocusGlobally]；Full Page Signal Arbitration See [computeGlobalNavigationWinnerMain]）。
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


        /** Only heuristic owner in [androidx.compose.ui.scene.ComposeSceneMediator.onPageShow] Trigger global defocus when there is no master; skip when there is no master. */
        internal fun shouldRunPageShowGlobalFocusClear(controllerId: String): Boolean {
            val owner = heuristicPageFocusOwnerControllerId()
            return owner != null && owner == controllerId
        }

        /**
         * When there are multiple master scenes and the heuristic owner has been arbitrated: only the master scene sends a ** full page navigation **(PAGE_STATE + stableScan) signal to the host;
         * Other main scenes only synchronize internal semantic snapshots to avoid multiple embeds on the same page.
         * - overlay Always send (independent within each XComponent);
         * - Global Only one main scene → hair;
         * - Multiple owners: only [computeGlobalNavigationWinnerMain] The selected main hair (including "no master" or repeated controller id certainty) sole）。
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
         * Each additional Dialog/Popup, etc. Independent [SemanticsOwner] Before, if there is no obstacle focus at that time, press the stack;
         * [resolveNotifyPageChangedTargetAfterOverlayDismissed] Pop-up and verify that the shell still exists in the current tree after removal.
         */
        private val preOverlayAccessibilityFocusIdStack = ArrayDeque<Int>()

        /**
         * Not open when accessibility (never found * / Execute* and not Find setAccessibilityEnabledGlobally(true)）act as false，
         * onLayoutChange/onSemanticsChange Direct return, no map lookup and mediator calls, avoid hot path overhead.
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

        /** Increment to void queued asynchronous full start (off reading screen/changed to synchronous full start). */
        @Volatile
        private var asyncFullEnableSeq = 0

        private val accessibilityBootstrapScope =
            CoroutineScope(SupervisorJob() + Dispatchers.Main)

        /**
         * and [ClearFocusedFocusAccessibilityNode] Consistency: priority is given to the top Mediator that still holds the unobstructed focus id。
         * 
         * Multi-instance optimization: If none of the instances holds focus, the default value is returned to the value corresponding to "Master Mediator."
         */
        internal fun peekGlobalAccessibilityFocusVirtualId(): Int {
            val ordered = AccessibilityMediatorsByInstance.values.flatten()
            // 1. If there is an existing instance in focus, return the instance first. focus id。
            // Reverse search: If there are overlapping layers (Overlay), the current focus is preferentially considered to be at the top.
            val holder = ordered.asReversed().firstOrNull { it.peekAccessibilityFocusVirtualId() != -1 }
            if (holder != null) return holder.peekAccessibilityFocusVirtualId()

            // 2. If none of the instances are in focus, return the status of the highest priority Mediator (usually -1）。
            return findPrimaryMediator()?.peekAccessibilityFocusVirtualId() ?: -1
        }

        /**
         * ArkTS delayed refresh after stable navigation of main scene: focus has fallen on [targetVirtualId] and geometrically valid skip the whole time notify，
         * avoid [accessibilityFocusClear] Postfocus falls to host nativity FAB。
         */
        internal fun shouldSkipArkTsNotifyPageChangedForStableTarget(targetVirtualId: Int): Boolean {
            if (targetVirtualId <= 0) return false
            val ordered = AccessibilityMediatorsByInstance.values.flatten()
            val holder = ordered.asReversed().firstOrNull { it.peekAccessibilityFocusVirtualId() != -1 }
            val mediator = holder ?: findPrimaryMediator() ?: return false
            return mediator.shouldSkipArkTsPageNotifyForStableNavigationTarget(targetVirtualId)
        }

        /**
         * shell [SemanticsOwner] After removal: if the main scene still holds the virtual id before the pop-up layer is opened or there is an id in the stack that still exists in the tree, the focus is restored;
         * Otherwise, go back to the master root。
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
            // Second line of defense: page append occurs during a11y OFF without creating Mediator, and this function only iterates over "existing"
            // List, missing items cannot be filled → Screen Reading/ UI Viewer will still return empty-handed after the first Find* is turned from OFF (Global Count=0）。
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
            // Multiple XComponents on the same page will continue kotlinPageShow → multiple times setEnabled(true)。
            // It is now dynamically determined by shouldEmitPageNavigationAccessibilitySignalsToHost, and no longer needs to be triggered manually reconcile。
        }

        /**
         * Global refresh entry when page returns to foreground.
         * The old implementation was unconditional defocus, and it was easy to reset the restore focus to the host default node (such as Back）；
         * Instead, delegate each Mediator's onPageShow logic to keep existing focus and refresh with requestFocusId when available.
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
         * Multi-instance deduplication: Record the timestamp of the last successful trigger of notifyNavigationFinished (ms）。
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
                // Triangular decoking = FocusMoveSearchWithCondition，Backcut depends on FindById to pull parent/childIds, not necessarily into FindNextFocus。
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
         * Native Callbacks pull up conversations.
         *
         * - FindById/FindText/FindNext：Inspect StructureQuery, not open Full session。
         *   UI Viewer can still read CMP ElementInfo when system accessibility is OFF; avoid Full-enable ArkTS
         *   setEnabled(false) Race empties the tree again.
         * - Execute/FindFocused/Cursor/Clear：Synchronous Full-enable (focus/event hot path).
         * - Soft-off（setEnabled(false)）：Close session + Full, keep Inspect latch.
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
                runBlocking(Dispatchers.Main) { block() }
            } else {
                block()
            }
        }
    }
}
