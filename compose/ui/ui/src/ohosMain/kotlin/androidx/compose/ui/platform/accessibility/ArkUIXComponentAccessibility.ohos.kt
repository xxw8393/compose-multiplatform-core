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
        // 必须始终注销 native provider；会话关闭时 session 可能为 false，跳过会导致泄漏与幽灵回调。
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
        // Provider 晚于 owner 到达（Fusion/FrameNode 已知竞态）：append 时 Provider 未就绪会早退，
        // Mediator 从不创建 —— a11y OFF 下闩也无从生效（UI Viewer 全程 Empty）。Provider 就绪后补建。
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
        // a11y OFF：仅当本实例存在 Inspect 闩 Mediator（UI Viewer 场景）时才继续，
        // 其余情况保持原有零开销早退。
        if (!accessibilitySessionEnabled && !hasInspectLatchMediator(instanceId)) return
        findMediatorByInstanceId(instanceId, semanticsOwner)?.onLayoutChange(semanticsNodeId)
    }
    //endregion


    override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
        appendSemanticsOwner(semanticsOwner, repairing = false)
    }

    /**
     * 首次 append 与「补建」共用的注册流程。二者唯一差别是 overlay 焦点簿记：
     * 补建发生在 setAccessibilityEnabledGlobally 已置 session=true 之后，若复用簿记会把**跨实例**
     * 焦点 id 压入共享 preOverlayAccessibilityFocusIdStack，污染弹层关闭后的焦点回退，故 repairing 时跳过。
     */
    private fun appendSemanticsOwner(semanticsOwner: SemanticsOwner, repairing: Boolean) {
        semanticsOwners.remove(semanticsOwner)
        semanticsOwners.add(semanticsOwner)

        controller?.semanticsOwner = semanticsOwner

        // a11y OFF：若预开 Inspect 闩（UI Viewer / hidumper 需读树），仍需注册 Provider 与 Mediator。
        // 否则 Mediator 从不创建，soft-off 的 setStructureQueryEnabled(true) 落在空列表上，
        // Provider 回调里 Find* 也永远拿不到 mediator → a11y 关闭时 UI Viewer 看不到 CMP 节点。
        if (!accessibilitySessionEnabled && !accessibilityInspectLatchUnattended) return
        if (!ensureProviderRegistered("onSemanticsOwnerAppended")) return
        val currentProvider = provider ?: return

        val mediatorsInInstance = AccessibilityMediatorsByInstance[instanceId]
        val existingBeforeAppend = mediatorsInInstance?.toList() ?: emptyList()

        if (!repairing && accessibilitySessionEnabled) {
            // 附加 Dialog/Popup 前记下当前最上层 Mediator 的无障碍虚拟 id，供 overlay 关闭后回退（栈支持嵌套弹层）。
            val allMediators = AccessibilityMediatorsByInstance.values.flatten().toList()
            if (allMediators.isNotEmpty()) {
                val topId = allMediators.asReversed()
                    .firstOrNull { it.peekAccessibilityFocusVirtualId() > 0 }
                    ?.peekAccessibilityFocusVirtualId() ?: -1
                if (topId > 0) {
                    preOverlayAccessibilityFocusIdStack.addLast(topId)
                }
            }

            // 仅清已有弹层 Mediator（插入顺序非第一个）；若当前只有主场景则勿 forceClearFocus：
            // 否则主场景 CLEAR 后 Kit 常立刻把读屏焦点抢到下栏「返回」，关闭弹层后又无法从栈恢复主内容焦点。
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
        
        // Messenger 可能在 Mediator 创建之前已 setEnabled(true)（此时 map 为空）。
        // 新 mediator 需要补上 per-mediator 开关，否则 Find*/Execute* 回调因
        // accessibilityEnabled==false 在 mediator 内部提前 return，首帧树不可见。
        if (accessibilitySessionEnabled) {
            mediator.setAccessibilityEnabled(true)
        }

        // a11y OFF（session 未激活）：闩已在 Mediator 构造时按 [accessibilityInspectLatchUnattended] 预开，
        // UI Viewer / hidumper 可读树。此日志用于现场区分「闩未开」（无此行）与
        // 「系统未把 Find* 下发到 Provider」（有此行但 UI Viewer 仍无节点 → 需走 ExportTree 方向）。
        if (mediator.isInspectLatchOnly) {
            kLog.w(
                "ComposeA11y:",
                "Inspect latch pre-enabled for UI Viewer (a11y OFF) rootId=",
                semanticsOwner.rootSemanticsNode.id,
            )
        }
        
        // 跨 XComponent 启发式 owner（见 [OhosComposeControllerIdContracts]），避免多主场景并行抢默认焦点。
        // reconcileNavigationWinnerFlags 已废弃，现由 shouldEmitPageNavigationAccessibilitySignalsToHost 动态判定。
        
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

                    // pendingStale 为单槽：overlay mediator 随后 dispose 会丢弃其上 pending；
                    // 若在同一 mediator 上先 leaf 再 root，root 会覆盖 leaf，宿主仍对已撤 leaf id 发 GAIN。
                    // 记在 primary 上，且先 root 再 leaf，使最终 pending 为 leaf（与读屏实际焦点 id 一致）。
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

        // PAGE_OPEN 在 overlay 根上发出；先于 dispose 发 PAGE_CLOSE，再主场景 restore 发主根 PAGE_CLOSE+2048+32768。
        // 避免先 dispose 里 overlay 根 PAGE_STATE 与 Kit 对已移除 split id 的查询打架（-10002）。
        removedMediator?.emitOverlayPageCloseBeforeUnregister()

        unregisterMediator(instanceId, semanticsOwner)?.dispose()
        
        if (accessibilitySessionEnabled) {
            notifyMediatorsAfterPeerSemanticsOwnerRemoved()
        }
    }

    override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {
        // 同 onLayoutChange：Inspect 闩（a11y OFF + UI Viewer）时仍需保持 Find* 缓存 dirty 标记。
        if (!accessibilitySessionEnabled && !hasInspectLatchMediator(instanceId)) return
        findMediatorByInstanceId(instanceId, semanticsOwner)?.onSemanticsChange()
    }

    /**
     * 第二道防线：为当前**全部**语义 owner 补建缺失的 Mediator。
     *
     * 覆盖三类时序：页面 append 早于 a11y 开启；Provider 晚于 owner 到达（append 早退）；
     * [accessibilityInspectLatchUnattended] 被置 false 退回惰性语义后 append 发生在 session OFF。
     * 必须遍历全部 owner 而非只看 lastOrNull：多 owner（主场景 + overlay）时主根节点会漏补，
     * 之后主根 id 的 Find* 只能落到 overlay Mediator 上。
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

        /** ArkUI 桥接层常规 trace；默认关闭，避免 Find* Execute* 热路径刷屏。 */
        private const val COMPOSE_A11Y_PLATFORM_TRACE = false

        /**
         * 本实例是否存在「仅 Inspect 闩」Mediator（系统 a11y OFF 但 UI Viewer / hidumper 需读树）。
         * 供热路径回调（onLayoutChange / onSemanticsChange）在 session OFF 时判断是否继续。
         */
        internal fun hasInspectLatchMediator(id: String): Boolean =
            AccessibilityMediatorsByInstance[id]?.any { it.isInspectLatchOnly } == true

        /**
         * 全部活跃 Listener（用 listener 全量集合，而非按 controller id 索引的
         * [ListenersByControllerId]，后者在 controller id 为空时不登记）。
         */
        private val AllListeners = mutableSetOf<SemanticsOwnerListenerImpl>()

        /**
         * a11y 由关转开时的补建入口（第二道防线）。
         *
         * 覆盖两类时序：页面 append 早于 a11y 开启；或 [accessibilityInspectLatchUnattended]
         * 被置 false 退回惰性语义后，append 发生在 session OFF。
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
         * 多主场景下在「无法仅靠 controller 字符串区分」时，确定性选出**唯一**对外发整页/首焦信号的主 [AccessibilityMediator]。
         */
        private fun pickSoleMainWhenAmbiguous(mains: List<AccessibilityMediator>): AccessibilityMediator =
            mains.minWith(
                compareBy<AccessibilityMediator> { it.hostArkUIViewControllerId }
                    .thenBy { it.semanticsOwner.rootSemanticsNode.id },
            )

        /**
         * 全局至多一个主场景（除 overlay 栈外）被授权发送导航信号。
         * - 多个实例配置了**相同** [hostArkUIViewControllerId] 且均匹配启发式 owner 时，旧逻辑会让每个实例的 main 均为 winner → 返回首页时多个 Skia「Compose - Skia」各发 32768，title 连读多遍（见 1.log）。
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
         * 启发式认定「页面级」默认无障碍/首焦由哪个 [AccessibilityMediator.hostArkUIViewControllerId] 负责（零配置、单套规则）。
         * - 全局仅一个主场景 → 该 controller；
         * - 多个主场景：若存在 [OhosComposeControllerIdContracts.AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID]（ArkTS 首包 `Compose_0`）则选之；否则取各主场景 id 的 **字典序最小值**；
         * - 无任何非空 controller id → **无主**（不触发 [refreshPageShowFocusGlobally]；整页信号仲裁见 [computeGlobalNavigationWinnerMain]）。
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


        /** 仅启发式 owner 在 [androidx.compose.ui.scene.ComposeSceneMediator.onPageShow] 时触发全局清焦；无主则跳过。 */
        internal fun shouldRunPageShowGlobalFocusClear(controllerId: String): Boolean {
            val owner = heuristicPageFocusOwnerControllerId()
            return owner != null && owner == controllerId
        }

        /**
         * 多主场景且已仲裁出启发式 owner 时：仅 owner 主场景向宿主发 **整页导航**（PAGE_STATE + stableScan）信号；
         * 其它主场景仅同步内部语义快照，避免同页多 embed 各发 32/2048 争焦点。
         * - overlay 始终发（各 XComponent 内独立）；
         * - 全局仅一个主场景 → 发；
         * - 多主：仅 [computeGlobalNavigationWinnerMain] 选中的那一个 main 发（含「无主」或重复 controller id 的确定性 sole）。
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
         * 每次附加 Dialog/Popup 等独立 [SemanticsOwner] 之前，若当时存在无障碍焦点则压栈；
         * [resolveNotifyPageChangedTargetAfterOverlayDismissed] 在弹层移除后弹出并校验仍存在于当前树。
         */
        private val preOverlayAccessibilityFocusIdStack = ArrayDeque<Int>()

        /**
         * 未开无障碍时（从未被系统 Find* / Execute* 且未 setAccessibilityEnabledGlobally(true)）为 false，
         * onLayoutChange/onSemanticsChange 直接 return，不做 map 查找与 mediator 调用，避免热路径开销。
         */
        @Volatile
        internal var accessibilitySessionEnabled = false
            private set

        internal fun markAccessibilitySessionEnabled(enabled: Boolean) {
            accessibilitySessionEnabled = enabled
        }

        /** 热路径异步满启是否在途。 */
        @Volatile
        private var asyncFullEnablePending = false

        /** 递增以作废已排队的异步满启（关读屏 / 改为同步满启）。 */
        @Volatile
        private var asyncFullEnableSeq = 0

        private val accessibilityBootstrapScope =
            CoroutineScope(SupervisorJob() + Dispatchers.Main)

        /**
         * 与 [ClearFocusedFocusAccessibilityNode] 一致：优先取最上层仍持无障碍焦点的 Mediator 的虚拟 id。
         * 
         * 多实例优化：如果没有任何实例持有焦点，则默认返回「主 Mediator」对应的值。
         */
        internal fun peekGlobalAccessibilityFocusVirtualId(): Int {
            val ordered = AccessibilityMediatorsByInstance.values.flatten()
            // 1. 如果已有实例持焦，优先返回该实例的 focus id。
            // 倒序查找：如果有重叠图层（Overlay），优先认为当前焦点在最上层。
            val holder = ordered.asReversed().firstOrNull { it.peekAccessibilityFocusVirtualId() != -1 }
            if (holder != null) return holder.peekAccessibilityFocusVirtualId()

            // 2. 如果没有任何实例持焦，返回优先级最高的 Mediator 的状态（通常为 -1）。
            return findPrimaryMediator()?.peekAccessibilityFocusVirtualId() ?: -1
        }

        /**
         * 主场景稳定导航后的 ArkTS 延迟刷新：焦点已落在 [targetVirtualId] 且几何有效时跳过整次 notify，
         * 避免 [accessibilityFocusClear] 后焦点落到宿主原生 FAB。
         */
        internal fun shouldSkipArkTsNotifyPageChangedForStableTarget(targetVirtualId: Int): Boolean {
            if (targetVirtualId <= 0) return false
            val ordered = AccessibilityMediatorsByInstance.values.flatten()
            val holder = ordered.asReversed().firstOrNull { it.peekAccessibilityFocusVirtualId() != -1 }
            val mediator = holder ?: findPrimaryMediator() ?: return false
            return mediator.shouldSkipArkTsPageNotifyForStableNavigationTarget(targetVirtualId)
        }

        /**
         * 弹层 [SemanticsOwner] 移除后：若主场景仍持有打开弹层前的虚拟 id 或栈中有仍存在于树的 id，则恢复焦点；
         * 否则回退主 root。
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

        /** 供 Messenger 等调用：当宿主/ArkTS 得知用户关闭无障碍时，可发 setEnabled(false) 以停止后续缓存更新。 */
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
            // 第二道防线：页面 append 发生在 a11y OFF 期间不会创建 Mediator，而本函数只遍历「已有」
            // 列表，补不出缺失项 → 读屏 / UI Viewer 由关转开后首个 Find* 仍会空手而归（Global Count=0）。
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
            // 同一页面内多个 XComponent 会连续 kotlinPageShow → 多次 setEnabled(true)。
            // 现由 shouldEmitPageNavigationAccessibilitySignalsToHost 动态判定，不再需要手动触发 reconcile。
        }

        /**
         * 页面回前台时的全局刷新入口。
         * 旧实现为无条件清焦，容易把恢复焦点重置到宿主默认节点（如 Back）；
         * 现改为委托各 Mediator 的 onPageShow 逻辑，让其在可用时保留已有焦点并带 requestFocusId 刷新。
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
         * 多实例去重：记录上次成功触发 notifyNavigationFinished 的时间戳（ms）。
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
                // 三方走焦 = FocusMoveSearchWithCondition，回切靠 FindById 拉 parent/childIds，不一定进 FindNextFocus。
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
         * Native 回调兜底拉起会话。
         *
         * - FindById/FindText/FindNext：Inspect 闩（structureQuery），不开 Full session。
         *   系统无障碍 OFF 时 UI Viewer 仍可读 CMP ElementInfo；避免 Full-enable 与 ArkTS
         *   setEnabled(false) 竞态把树又清空。
         * - Execute/FindFocused/Cursor/Clear：同步 Full-enable（焦点/事件热路径）。
         * - Soft-off（setEnabled(false)）：关 session + Full，保留 Inspect 闩。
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
