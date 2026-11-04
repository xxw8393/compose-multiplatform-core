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
    androidx.compose.runtime.InternalComposeApi::class
)
package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.OhosRouteSurfaceSignatures
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.scene.MotionFrameOptimizationsConfig
import androidx.compose.ui.scene.MotionFrameRuntime
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import kotlin.concurrent.Volatile
import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CLICK
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_COPY
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CUT
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_GAIN_ACCESSIBILITY_FOCUS
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CLEAR_ACCESSIBILITY_FOCUS
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_LONG_CLICK
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_PASTE
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SELECT_TEXT
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SET_CURSOR_POSITION
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SET_TEXT
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_FORWARD
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_BACKWARD
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_BACKWARD
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_FORWARD
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_UP
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_DOWN
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_LEFT
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_RIGHT
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_SEARCH_MODE_PREFETCH_RECURSIVE_CHILDREN
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_CLICKED
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_LONG_CLICKED
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_OPEN
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CLOSE
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SCROLLED
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ANNOUNCE_FOR_ACCESSIBILITY
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_getHarmonyApiVersion
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_FOCUS_TYPE_ACCESSIBILITY
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_FOCUS_TYPE_INPUT
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SELECTED
import platform.arkui.ArkUI_AccessibilityFocusMoveDirection
import platform.arkui.ArkUI_AccessibilityFocusType
import platform.arkui.ArkUI_AccessibilitySearchMode
import platform.arkui.ArkUI_Accessibility_ActionType
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_SEARCH_MODE_PREFETCH_PREDECESSORS
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_SEARCH_MODE_PREFETCH_SIBLINGS

/**
 * 与 0abbe66 一致：转场时 [AccessibilityMediator.createNodeInfo] 失败时仍须用占位 element 走 NDK，
 * 否则整段无 [OH_ArkUI_SendAccessibilityAsyncEvent]。
 */
private fun isStructuralAccessibilityBroadcast(eventType: platform.arkui.ArkUI_AccessibilityEventType): Boolean {
    return eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_OPEN ||
        eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CLOSE ||
        eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE ||
        eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE
}

/**
 * [sendEvent] 占位 [ArkUIAccessibilityElementInfo] 不经 [AccessibilityMediator.createNodeInfo] 时仍须补齐 CAPI
 * [setAccessibilityLevel] / [setHitTestBehavior]，与 [SemanticsNode.populateArkUIAccessibilityElementInfo] 中
 * sandwich 穿透策略一致，避免仅真实节点可穿透、占位节点默认挡无障碍命中。
 */
private fun ArkUIAccessibilityElementInfo.applySyntheticA11yHitAttrs(
    accessibilityLevel: String = "no",
    hitTestBehavior: String = "Transparent",
) {
    setAccessibilityLevel(accessibilityLevel)
    setHitTestBehavior(hitTestBehavior)
}

/**
 * 无障碍桥里常见的「语义 virtualId + 毫秒时间锚」哨兵（未激活：id 为 [UNSET] 或 atMs==0），
 * 便于 [AccessibilityMediator.requestIdentityRefresh]、[clearStaleLocalAccessibilityFocusForInactiveEmbed] 等统一 [clear]，
 * 避免多对 `private var … = -1` / `0L` 散落重复赋值。
 */
private class A11yVirtualIdMillisAnchor {
    var virtualId: Int = UNSET
    var atMs: Long = 0L

    fun clear() {
        virtualId = UNSET
        atMs = 0L
    }

    fun record(id: Int, timeMs: Long) {
        virtualId = id
        atMs = timeMs
    }

    /** 与历史判断一致：时间锚已写入（用于 dt 比较前）。 */
    fun hasTimestampAnchor(): Boolean = atMs > 0L

    companion object {
        const val UNSET: Int = -1
    }
}

/**
 * OHOS XComponent 无障碍桥接
 */
internal class AccessibilityMediator(
    internal val semanticsOwner: SemanticsOwner,
    private val provider: ArkUIAccessibilityProvider,
    private val onAccessibilityEnabled: () -> Unit = {},
    private val onNavigationStable: (Int) -> Unit = {},
    /**
     * Overlay mediators (Dialogs, Popups, etc.) should not trigger full navigation detection
     * via changeRate, as their tree naturally grows from 0→N when they appear.
     * Only IsRouteNode detection applies for overlays.
     */
    internal var isOverlayMediator: Boolean = false,
    /** [androidx.compose.ui.arkui.ArkUIViewController.id] for multi-instance page-focus heuristics. */
    internal val hostArkUIViewControllerId: String = "",
    private val accessibilityManager: AccessibilityManager? = null,
) {

    private val harmonyApiVersion: Int by lazy { androidx_compose_ui_arkui_utils_getHarmonyApiVersion() }

    /**
     * API 24+ Slider：rangeInfo 与 accessibilityText 分离、同步 override、原子节点导出；
     * 调值播报走 TEXT_UPDATE(16)+setRangeInfo，非 ELEMENT_INFO_CHANGE。API ≤23 保持历史行为。
     */
    private val useApi24SliderRangeInfoPath: Boolean
        get() = harmonyApiVersion >= COMPOSE_A11Y_SLIDER_RANGE_INFO_PATH_MIN_API

    /**
     * API 22 及以下：hide 时仅 focusable=false 不足，探索仍可能命中 level=yes / hitTest=Block。
     * API 23+ 保持历史 focusable-only，避免与当时混排/穿透等取舍冲突。
     */
    private val suppressHideFromAccessibilityExplorationHit: Boolean
        get() = harmonyApiVersion < COMPOSE_A11Y_HIDE_FROM_A11Y_EXPLORATION_SUPPRESS_MIN_API

    private val coroutineScope = CoroutineScope(Dispatchers.Main)
    private var accessibilityJob: Job? = null
    private var currentSemanticsNodesInvalidated = true
    private var lastKnownValidAccessibilityFocusedId: Int = -1
    private var accessibilityFocusedId: Int = -1
        set(value) {
            field = value
            if (value > 0) {
                lastKnownValidAccessibilityFocusedId = value
            }
        }
    private var needsInitialFocus = true
    private var skipInitialFocusOnNextScan = false
    
    /**
     * TOGGLE SWITCH:
     * - true: Use visual spatial sorting (Top-down, Left-right).
     * - false: Use naive DFS order. Matches 74c0afdf behavior.
     */
    private var useVisualSpatialOrder = true

    @Volatile
    private var accessibilityEnabled = false
    /**
     * Inspect latch: allow FindById/FindText/FindNext structure dump without Full a11y session
     * (no focus events / sync). UI Viewer / hidumper need this while system a11y is OFF.
     *
     * 默认由 [accessibilityInspectLatchUnattended] 预开，避免「ArkTS soft-off 早于 Mediator 创建
     * 且系统 a11y OFF 时不再下发 Find*」导致闩永远不开、UI Viewer 读不到树。
     */
    @Volatile
    private var structureQueryEnabled = accessibilityInspectLatchUnattended
    private var isNavigationPending = false
    private var isFocusPreLocked = false
    private var lastNavigationLandingTime: Long = 0
    private val nowMs: Long get() = org.jetbrains.skiko.currentNanoTime() / 1_000_000
    private var pendingInitialFocusId: Int = -1

    /**
     * NATIVE FOCUS SILENCE LOCK:
     * When true, the mediator is in "silent mode" as focus is currently held by a native ArkUI child.
     * All focus-stealing events (TYPE_FOCUS_NODE) and focused-node queries are suppressed.
     */
    @Volatile
    private var isNativeFocusActive = false
    private var lastNativeFocusActivatedAtMs: Long = 0L

    internal fun setNativeFocusActive(active: Boolean) {
        if (isNativeFocusActive != active) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "setNativeFocusActive: $isNativeFocusActive -> $active")
            }
            isNativeFocusActive = active
            if (active) {
                lastNativeFocusActivatedAtMs = nowMs
            }
        }
    }

    private var previousPaneTitle: String? = null
    private var requestId: Int = 0
    private val previousLiveRegionText = mutableMapOf<Int, String>()
    // Frequency control for navigation refreshes
    private var lastIdentityRefreshTime: Long = 0
    private var lastFocusedIdBeforeNavigation: Int = -1
    
    // Cache for navigation sequences to ensure stability during swipes
    private var sortedNodesPool: List<SemanticsNodeWithAdjustedBounds>? = null
    /**
     * 与 [sortedNodesPool] 同源同失效契约，但保留 bound ExportTree 占位（不可聚焦也算一项），
     * 仅供 [shouldHandoffForBoundExportTree] 判断“视觉相邻的两个可聚焦节点之间是否夹着原生子树”。
     * 主序列重建或失效（`sortedNodesPool = null`）时必须一并丢弃，见 [getNodesInVisualOrder]。
     */
    private var sortedNodesPoolWithBoundSlots: List<SemanticsNodeWithAdjustedBounds>? = null
    private var navigationProtectionJob: kotlinx.coroutines.Job? = null
    private var stableScanJob: kotlinx.coroutines.Job? = null
    /** 旋转后坐标刷新任务：独立于 accessibilityJob，不被 onSemanticsChange 取消。*/
    private var coordinateRefreshJob: kotlinx.coroutines.Job? = null
    /** 旋转后焦点恢复任务（含双脉冲），每次旋转先 cancel 再重启，防止多次快速旋转时旧 Pulse 2 覆盖新焦点。 */
    private var rotationFocusJob: kotlinx.coroutines.Job? = null
    /**
     * 通用焦点锁：[focusLockUntilMs] 内，系统对非 [focusLockTargetId] 节点的 GAIN 请求会被拦截。
     * 旋转时设置，覆盖整个双脉冲恢复窗口（~1500ms）；时间到期后自动失效，无需手动清除。
     */
    private var focusLockTargetId: Int = -1
    private var focusLockUntilMs: Long = 0L

    /**
     * Window offset (screen coordinates) for this mediator's scene root.
     * Updated via [updateWindowOffset] when the XComponent area changes.
     */
    private var windowOffset: IntOffset = IntOffset.Zero

    /**
     * Sticky Bounds 机制：为当前焦点节点缓存最后一次有效（>1px）的 adjustedBounds。
     * 当 LazyGrid 双指滚动竞态（FOCUSED 发出时有效，8ms 后 ArkUI 回查时已 0x0）时，
     * 在 [STICKY_FOCUS_BOUNDS_GRACE_MS] 窗口内返回缓存坐标，阻止 ArkUI 触发内置 DFS 恢复（→ Title）。
     * Grace period 结束后 [findNearestVisibleAlternativeInTree] 在下一帧 checkForSemanticsChanges 接管。
     */
    private var stickyFocusBounds: androidx.compose.ui.geometry.Rect? = null
    private var stickyFocusBoundsId: Int = -1
    private var stickyFocusBoundsCachedAtMs: Long = 0L
    /** 记录最近一次“当前焦点被 CLEAR”的 id/时间，用于识别 ArkUI 将下一焦点错误回退到顶部标题。 */
    private var lastClearedFocusedIdForSequentialTraversal: Int = -1
    private var lastClearedFocusedAtMs: Long = 0L
    /** 记录最近一次“非当前焦点的辅助 CLEAR”的 id/时间（宿主可能先清邻项再改派 GAIN）。 */
    private var lastAuxiliaryClearedIdForSequentialTraversal: Int = -1
    private var lastAuxiliaryClearedAtMs: Long = 0L
    /** 最近一次显式用户动作（点击/长按）目标，用于区分“用户主动切出”与“顺序导航误跳出”。 */
    private var lastExplicitUserActionTargetId: Int = -1
    private var lastExplicitUserActionAtMs: Long = 0L
    /** 最近一次发生 override 的时间戳。 */
    private var lastGainOverrideAtMs: Long = 0L
    /** 最近一次 override 到的内部 effective id；用于连续 override 时按内部序列一步推进，避免跳项。 */
    private var lastGainOverrideEffectiveId: Int = -1
    /**
     * 任意 [requestFocusId] 下最近一次成功发往宿主的语义根 [PAGE_CONTENT_UPDATE] 时间；
     * 用于 [checkForSemanticsChanges] null 分支挡掉紧随 [requestIdentityRefresh] 的重复 32+2048（1.log ~692ms）。
     */
    private var lastRootPageContentUpdateSentAtMs: Long = 0L
    /** 宿主 CLEAR 后若立刻回灌同 id GAIN，使用一次性令牌抑制，避免 UI 上外部蓝框与 Compose 绿框并存。 */
    private var lastHostClearActionElementId: Int = -1
    /**
     * [requestIdentityRefresh] 之后、本帧 Initial 之前被 [suppressStaleRegainAfterClear] 吞掉的 GAIN virtualId；
     * 宿主可能已对其中若干节点（含 title）做过朗读/对焦尝试，Initial 轻量路径若再对**同一** candidate 补发
     * [ACCESSIBILITY_FOCUSED] 易叠读。用集合而非单 id：多轮 CLEAR/GAIN 会覆盖记录导致 candidate 与单 id 对不上。
     */
    private val hostStaleRegainSuppressedIdsThisRefresh: MutableSet<Int> = linkedSetOf()
    /**
     * [COMPOSE_A11Y_SUPPRESS_HOST_GAIN_REPLAY_MS_AFTER_STALE_SUPPRESS]：[suppressStaleRegainAfterClear] 在「真清当前焦」条件下
     * 立锚；宿主清掉 CLEAR 令牌后仍可能在数百 ms 内再派同 id GAIN（1.log 第二遍 title），窗口内且无新 CLEAR 令牌时继续吞。
     */
    private val staleRegainReplayGuard = A11yVirtualIdMillisAnchor()
    /**
     * [COMPOSE_A11Y_SUPPRESS_HOST_DUPLICATE_GAIN_SAME_REQUESTED_ID_MS]：宿主 GAIN 全路径发出 FOCUSED 后对同请求 id 的再派锚；
     * 不依赖 [staleRegainReplayGuard] 是否已立（replay 锚可能未立）。
     */
    private val hostExecutedGainBroadcastDedup = A11yVirtualIdMillisAnchor()
    /** overlay 关闭后刚恢复到父页的焦点锚点，用于短窗口内抵御宿主回退到 Back。 */
    private var lastOverlayDismissRestoredFocusId: Int = -1
    private var lastOverlayDismissRestoredAtMs: Long = 0L
    /** 最近一次 overlay restore guard 纠偏 GAIN 的时间；用于“持续风暴可续期，静默后尽快退出”。 */
    private var lastOverlayDismissGuardOverrideAtMs: Long = 0L
    /** 最近一次向宿主补发 2048(requestFocus) 的时间；与 FOCUSED/32768 解耦，避免节流时宿主仍停在 Back 而点击被纠偏到锚点。 */
    private var lastOverlayDismissPageContentReanchorSentAtMs: Long = 0L
    /** overlay restore guard 在 GAIN 纠偏后发放的一次性 click 防误触令牌。 */
    private var pendingOverlayDismissGuardClickRequestedId: Int = -1
    private var pendingOverlayDismissGuardClickAnchorId: Int = -1
    /** page show 恢复后的一次性 gain 保护：防宿主首次自动回退到 Back。 */
    private var pendingPageShowGainGuardAnchorId: Int = -1
    private var pendingPageShowGainGuardAtMs: Long = 0L
    /** pageShow 无可恢复焦点时，记录一次自动落焦 id，用于忽略其后的被动 CLEAR。 */
    private var pendingPageShowAutoFocusedIdForClearSuppress: Int = -1
    private var pendingPageShowAwaitingAutoFocusSeed: Boolean = false
    /** 最近一次成功发送给宿主的 ACCESSIBILITY_FOCUSED 节点，用于全局去重同节点重复播报。 */
    private var lastSentAccessibilityFocusedEventId: Int = -1
    /** 最近一次向宿主成功发送 ACCESSIBILITY_FOCUSED 开口播报事件的绝对物理时间戳（ms），用于 2500ms 内强效去重。 */
    private var lastSentAccessibilityFocusedEventTimeMs: Long = 0L
    /** 最近一次物理切屏后的强类型物理横竖屏状态。用于在 onOrientationChanged 入口进行根源去重，吞掉系统的冗余确认通知。 */
    private var lastPhysicalOrientation: androidx.compose.ui.platform.InterfaceOrientation? = null

    /**
     * 与 [lastCoalescedAccessibilityFocusedVirtualId] 配对：仅在 [requestIdentityRefresh] 成功体中递增；
     * [lastCoalesced*] 在成功 FOCUSED 时更新；宿主 CLEAR 时置 [pendingAllowOneFocusedAfterHostClearVirtualId]。
     * [shouldSuppressCoalescedRepeatFocused]：同一 broadcast key 下若与上次已发出的 FOCUSED 同 id，则抑制；
     * 但若本次 id 等于 pending（宿主刚对当前节点 CLEAR），则消费 pending 并放行一次，以便新一轮 CLEAR→GAIN 仍能同步 Kit。
     */
    private var accessibilityFocusedBroadcastCoalesceKey: Int = 0
    private var lastCoalescedAccessibilityFocusedVirtualId: Int = -1
    private var lastCoalescedAccessibilityFocusedBroadcastKey: Int = -1
    /** 宿主 [CLEAR_ACCESSIBILITY_FOCUS] 清掉当前焦后，允许下一次同 id [FOCUSED] 通过 coalesce（避免 Kit 与内部不同步）。 */
    private var pendingAllowOneFocusedAfterHostClearVirtualId: Int = -1
    /**
     * 成功发往宿主后的同 virtualId [ACCESSIBILITY_FOCUSED] 短时节流锚点；
     * CLEAR 后 [accessibilityFocusedId] 常为 -1，仅靠 [COMPOSE_A11Y_DEBOUNCE_DUPLICATE_FOCUSED_EVENT] 挡不住风暴（1.log）。
     */
    /** [COMPOSE_A11Y_THROTTLE_REPEAT_FOCUSED_SAME_ID_MS]：同 id FOCUSED 短时节流锚。 */
    private val throttledAccessibilityFocusedEmit = A11yVirtualIdMillisAnchor()
    /** [COMPOSE_A11Y_SAME_VIRTUAL_ID_FOCUSED_GLOBAL_COOLDOWN_MS]：全局同 id FOCUSED 冷却锚。 */
    private val globalSameVirtualIdFocusedCooldown = A11yVirtualIdMillisAnchor()

    private var tempChildIds = LongArray(16)

    private var _allSemanticsNodes: MutableMap<Int, SemanticsNodeWithAdjustedBounds>? = null
    private var _previousSemanticsNodes: Map<Int, SemanticsNodeWithAdjustedBounds>? = null

    /**
     * 最近一次 transient-only Snackbar 插入帧的语义 id（与 [addedIds] 一致）。
     * 退场时 [_previousSemanticsNodes] 里存的是活 [SemanticsNode]，unmergedConfig 可能已先于 key 消失而被清空，
     * 不能只靠 [removedSubtreeContainedTransientSnackBarHost]；dismiss 用 [removedIds] 与此集合求交即可。
     */
    private val transientSnackBarTrackedSemanticsIds = mutableSetOf<Int>()

    /** 与 [COMPOSE_A11Y_BOUNDS_DIAG] 配合：连续 findNodeById / createNodeInfo 时对比 setScreenRect 是否变化（RECT_CHANGED_AFTER_PREV）。 */
    private var lastBoundsDiagFocusId: Int = -1
    private var lastBoundsDiagSetScreenRect: androidx.compose.ui.unit.IntRect? = null
    
    /** Whether the last rotation was to landscape mode */
    @Volatile
    private var isCurrentlyLandscape: Boolean = false

    /** [onLayoutChange] 触发的 PAGE_CONTENT 节流，避免滚动/动画每帧推 NDK。 */
    private var lastLayoutDrivenPageContentSentAtMs: Long = 0L

    /** 抑制 Click 后引起的本地动画变化触发整页 ContentUpdate（防抢焦） */
    private var temporarilySuppressRootPageContentUpdateUntilMs: Long = 0L

    /** 暂存 click 等待重绘后再发送的 CLICKED 事件，防系统立刻抓取旧树读反状态 */
    private val pendingClickedElementIds = mutableSetOf<Int>()

    /** [notifyNavigationFinished]/[restoreAccessibilityFocusAfterOverlayDismiss]/GAIN 等刚写入 [accessibilityFocusedId] 的时刻，用于 STICKY 对首帧 0×0 宽容，避免立刻 CLEAR 与导航落地打架。 */
    private var lastInternalFocusAssignmentTimeMs: Long = 0L

    /**
     * Called when the accessibility finger / focus exited the XComponent boundary.
     * Triggers a focus handoff to ArkUI siblings.
     */
    fun onAccessibilityBoundaryExit() {
        if (!accessibilityEnabled) return
        val nowMs = nowMs
        val focusedIdSnapshot = accessibilityFocusedId
        val focusedScrollableAncestor =
            if (focusedIdSnapshot > 0) {
                val focusedNode = getSemanticsNode(focusedIdSnapshot)?.semanticsNode
                focusedNode?.let { collectScrollableAncestorsInnermostFirst(it).firstOrNull() }
            } else {
                null
            }
        val nativeHandoffFresh =
            lastNativeFocusActivatedAtMs > 0L &&
                nowMs - lastNativeFocusActivatedAtMs <= COMPOSE_A11Y_HOVER_EXIT_NATIVE_HANDOFF_FRESH_WINDOW_MS
        val allowBoundaryExitClear = isNativeFocusActive || nativeHandoffFresh
        if (COMPOSE_A11Y_HOVER_EXIT_CLEAR_GUARD_ENABLED &&
            focusedScrollableAncestor != null &&
            !allowBoundaryExitClear
        ) {
            kLog.w(
                "ComposeA11y:",
                "onAccessibilityBoundaryExit suppressed: keep internal list focus " +
                    "focusedId=$focusedIdSnapshot container=$focusedScrollableAncestor " +
                    "nativeFocus=$isNativeFocusActive " +
                    "nativeHandoffFresh=$nativeHandoffFresh " +
                    "dtNativeHandoffMs=${if (lastNativeFocusActivatedAtMs > 0L) nowMs - lastNativeFocusActivatedAtMs else -1L}",
            )
            return
        }
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "onAccessibilityBoundaryExit: finger left XComponent, clearing internal focus.")
        }
        // Do not use [forceClearFocus]: it emits root [PAGE_CONTENT_UPDATE] with requestFocusId=-1,
        // which (per in-file BOUNDARY_HANDOFF / Switch notes) lets ArkUI pick a default sibling —
        // often the TopBar Back — before the next in-tree GAIN. Hover often briefly exits the
        // XComponent between two Compose targets; only sync clear + FOCUSED(-1) is enough here.
        if (accessibilityFocusedId != -1) {
            lastFocusedIdBeforeNavigation = accessibilityFocusedId
            lastNavigationLandingTime = nowMs
        }
        clearFocusedFocusAccessibilityNode()
        // NOTE: We intentionally do NOT call onRequestHostTransparency here.
        // Changing XComponent hitTestBehavior affects normal touch events as well as accessibility,
        // causing the page to become unclickable after exploration exits. The virtual-node level
        // setHitTestBehavior (in CAPI) handles accessibility-only pass-through correctly.
    }

    /**
     * Tracks host movement so ArkUI refreshes its screen-space accessibility focus bounds.
     * Node bounds remain relative to the Compose root.
     */
    fun updateWindowOffset(offset: IntOffset) {
        if (windowOffset == offset) return
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "updateWindowOffset: $windowOffset -> $offset")
        }
        windowOffset = offset
        // Remember host movement while disabled, without scheduling semantics or focus events.
        if (!accessibilityEnabled) return
        
        lastLayoutActivityTimeMs = nowMs
        // Trigger a re-sync of bounds to the system.
        // In addition to standard semantics changes, explicitly notify ArkUI to
        // refresh focused node coordinates to follow the XComponent movement.
        onSemanticsChange()
        val focusId = accessibilityFocusedId
        if (focusId > 0) {
            sendEvent(focusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
        }
    }

    /**
     * P0 Fix: A-B-A Focus History
     * Stores (signature, focusId) pairs. If we navigate to a previous signature, restore its focus.
     */
    private val routeFocusHistory = ArrayDeque<Pair<Set<String>, Int>>()
    private var isStableScanning = false

    // Extension properties for SemanticsNode - accessible in instance methods
    private val SemanticsNode.isEnabled get() = !config.contains(SemanticsProperties.Disabled)
    /**
     * 几何/图层意义上的「无障碍树是否导出该节点」。
     * [SemanticsProperties.HideFromAccessibility] **不**参与此处：它只应对读屏/焦点等「服务侧」生效，
     * 若并入 visible=false，会与 [SemanticsProperties.InvisibleToUser] 混淆，导致 DevEco Layout Inspector
     * 等依赖无障碍元素树的工具无法选中、子列表被 [fillChildList] 裁掉。
     * Hide 的读屏行为见 [SemanticsNode.isFocusableForAccessibility]、[populateArkUIAccessibilityElementInfo]
     * 内 focusable（hide 时 false）；API 22 及以下另设 level=no、hitTest=None（[suppressHideFromAccessibilityExplorationHit]）。
     */
    private val SemanticsNode.isVisible: Boolean get() {
        if (config.contains(SemanticsProperties.InvisibleToUser)) return false
        if (!isTransparent) return true
        // FORGIVENESS: Treat transparent node as visible if it's the target of a pending navigation landing
        // or currently holds accessibility focus. This ensures focus rings appear during alpha animations.
        return isNavigationPending || accessibilityFocusedId == id
    }
    private val SemanticsNode.isCheckable: Boolean get() {
        var isCheck = config.contains(SemanticsProperties.ToggleableState)
        config.getOrNull(SemanticsProperties.Selected)?.let { if (config.getOrNull(SemanticsProperties.Role) != Role.Tab) isCheck = true }
        return isCheck
    }



    private val SemanticsNode.allContentText: String? get() {
        val config = config
        // Priority 1: Editable Text
        config.getOrNull(SemanticsProperties.EditableText)?.text?.let { return it }
        
        // Priority 2: Direct Text or Content Description
        val directText = config.getOrNull(SemanticsProperties.Text)?.joinToString("\n") { it.text } ?: 
                        config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        
        val stateDescription = config.getOrNull(SemanticsProperties.StateDescription)
        
        val currentTextWithState = when {
            directText != null && stateDescription != null -> "$directText, $stateDescription"
            directText != null -> directText
            stateDescription != null -> stateDescription
            else -> null
        }

        // If not merging descendants, stop here
        if (currentTextWithState != null && !config.isMergingSemanticsOfDescendants) return currentTextWithState

        // Priority 3: Recursive aggregation for Merged Descendants
        val sb = StringBuilder()
        if (currentTextWithState != null) sb.append(currentTextWithState)
        
        fun collect(node: SemanticsNode) {
            // Avoid double-counting the root of the merge
            if (node == this) {
                node.children.forEach { collect(it) }
                return
            }
            // Stop recursion if a child is also its own merging container (nested merging)
            if (node.unmergedConfig.isMergingSemanticsOfDescendants) return

            val childText = node.unmergedConfig.getOrNull(SemanticsProperties.Text)?.joinToString("\n") { it.text } ?:
                            node.unmergedConfig.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
            val childState = node.unmergedConfig.getOrNull(SemanticsProperties.StateDescription)
            
            val combinedChild = when {
                childText != null && childState != null -> "$childText, $childState"
                childText != null -> childText
                childState != null -> childState
                else -> null
            }

            if (!combinedChild.isNullOrEmpty()) {
                if (sb.isNotEmpty()) sb.append(", ")
                sb.append(combinedChild)
            }
            node.children.forEach { collect(it) }
        }
        
        collect(this)
        return if (sb.isNotEmpty()) sb.toString() else null
    }

    private fun SemanticsNode.isMergedIntoAncestor(): Boolean {
        var p = parent
        while (p != null) {
            if (p.config.isMergingSemanticsOfDescendants) return true
            p = p.parent
        }
        return false
    }

    private val allSemanticsNodes: Map<Int, SemanticsNodeWithAdjustedBounds>
        get() {
            if (currentSemanticsNodesInvalidated || _allSemanticsNodes == null) {
                currentSemanticsNodesInvalidated = false
                val count = semanticsOwner.countSemanticsNodesInHierarchy()
                if (count > TREE_SIZE_CAP_FOR_INCREMENTAL) {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "allSemanticsNodes skipFullMap cap=$TREE_SIZE_CAP_FOR_INCREMENTAL actual=$count")
                    }
                    // Still sync ExportTree bindIds; skipping the cache must not skip Bind wiring.
                    val ephemeral = semanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap()
                    syncExportTreePlaceholders(ephemeral)
                    return ephemeral
                } else {
                    adoptSemanticsNodesSnapshot(
                        semanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap(),
                    )
                }
            }
            return _allSemanticsNodes!!
        }

    /**
     * Publish a full semantics snapshot used by Provider queries and keep ExportTree
     * placeholders (ArkUIView bindId) in sync with [AccessibilityExportTreeBindingManager].
     */
    private fun adoptSemanticsNodesSnapshot(map: Map<Int, SemanticsNodeWithAdjustedBounds>) {
        _allSemanticsNodes = map.toMutableMap()
        syncExportTreePlaceholders(map)
    }

    private fun syncExportTreePlaceholders(map: Map<Int, SemanticsNodeWithAdjustedBounds>) {
        if (!AccessibilityExportTreeBindingManager.affectsSemanticsTree()) return
        val composeId = hostArkUIViewControllerId
        if (composeId.isEmpty()) return
        map.values.forEach { wrapper ->
            val token = wrapper.semanticsNode.unmergedConfig.getOrNull(AccessibilityExportTreeTokenKey)
                ?: wrapper.semanticsNode.config.getOrNull(AccessibilityExportTreeTokenKey)
            if (token != null) {
                AccessibilityExportTreeBindingManager.syncPlaceholderFromSemantics(
                    composeId = composeId,
                    interopInstanceId = token.interopInstanceId,
                    bindId = wrapper.semanticsNode.id,
                    mediator = this,
                )
            }
        }
        AccessibilityExportTreeBindingManager.retryPendingBinds(composeId)
    }

    internal fun onAccessibilityExportTreeBindingChanged(bindId: Int, bound: Boolean) {
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "ExportTree bindingChanged bindId=$bindId bound=$bound")
        }
        sortedNodesPool = null
        currentSemanticsNodesInvalidated = true
        if (accessibilityEnabled) {
            sendEvent(
                semanticsOwner.rootSemanticsNode.id,
                platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
            )
        }
    }

    private fun SemanticsNode.exportTreeTokenOrNull(): AccessibilityExportTreeToken? {
        if (!AccessibilityExportTreeBindingManager.affectsSemanticsTree()) return null
        return unmergedConfig.getOrNull(AccessibilityExportTreeTokenKey)
            ?: config.getOrNull(AccessibilityExportTreeTokenKey)
    }

    private fun shouldHandoffForBoundExportTree(fromId: Int, nextId: Int): Boolean {
        val composeId = hostArkUIViewControllerId
        val boundIds = AccessibilityExportTreeBindingManager.boundBindIds(composeId)
        if (boundIds.isEmpty()) return false
        // 判据必须落在“与导航候选同源、且包含 bound 占位”的序列上：
        // _allSemanticsNodes 是 hierarchicalTraversal 的 BFS 层序，与视觉邻接无关
        // （跨 Compose 子树时 A/B 在层序里相邻、占位却先于它们出队），会漏判或误判转交。
        val rootId = semanticsOwner.rootSemanticsNode.id
        val ordered = (if (useVisualSpatialOrder) {
            getNodesInVisualOrder(rootId, boundIds)
        } else {
            getNodesInDfsOrder(rootId, boundIds)
        }).map { it.semanticsNode.id }
        val fromIdx = ordered.indexOf(fromId)
        val nextIdx = ordered.indexOf(nextId)
        if (fromIdx < 0 || nextIdx < 0 || fromIdx == nextIdx) return false
        val lo = minOf(fromIdx, nextIdx)
        val hi = maxOf(fromIdx, nextIdx)
        return ordered.subList(lo + 1, hi).any { it in boundIds }
    }

    private fun getSemanticsNode(id: Int): SemanticsNodeWithAdjustedBounds? {
        // 滚动/布局常只局部更新 map（见 onLayoutChange），或未置 invalidated。
        // 缓存里的 adjustedBounds 可能与 live boundsInWindow 脱节（adjusted 仍非空、win 已 0×0），
        // 宿主 FocusMove 会按陈旧矩形 GAIN 到屏外节点 → 绿框/朗读错位。命中缓存时一律按 live 节点重算裁剪矩形。
        if (!currentSemanticsNodesInvalidated) {
            _allSemanticsNodes?.get(id)?.let { cached ->
                val fresh = cached.semanticsNode.toSemanticsNodeWithAdjustedBounds()
                if (fresh.adjustedBounds != cached.adjustedBounds) {
                    _allSemanticsNodes?.put(id, fresh)
                }
                return fresh
            }
        } else {
            // dirty：走 allSemanticsNodes 重建（未超 cap 时写入 _allSemanticsNodes）
            allSemanticsNodes[id]?.let { return it }
        }
        val primary = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(id, allowUnplaced = false)
        if (primary != null) return primary
        val soft = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(id, allowUnplaced = true)
        if (soft != null) return soft
        return null
    }

    /**
     * 排查「二级页 Back 等 id 聚焦失败」：区分缓存未命中、仅未 layout（unplaced）、遍历树中不存在。
     * 开关 [COMPOSE_A11Y_FOCUS_LOOKUP_DIAG]；release 请置 false 以便 DCE。
     */
    private fun logFocusTargetResolution(context: String, requestedId: Int) {
        if (!COMPOSE_A11Y_FOCUS_LOOKUP_DIAG) return
        val rootId = semanticsOwner.rootSemanticsNode.id
        val inStaleMap = _allSemanticsNodes?.containsKey(requestedId) == true
        val placed = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(requestedId, allowUnplaced = false)
        val soft = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(requestedId, allowUnplaced = true)
        val category =
            when {
                placed != null -> "OK_PLACED"
                soft != null -> "FOUND_UNPLACED_ONLY"
                else -> "NOT_IN_TRAVERSAL"
            }
        val softDetail =
            if (soft != null) {
                val n = soft.semanticsNode
                "attached=${n.layoutNode.isAttached} placed=${n.layoutNode.isPlaced} " +
                    "bounds=${soft.adjustedBounds.width}x${soft.adjustedBounds.height} " +
                    "focusableA11y=${n.isFocusableForAccessibility} enabled=${n.isEnabled} visible=${n.isVisible} " +
                    "mergedIntoAncestor=${n.isMergedIntoAncestor()}"
            } else {
                ""
            }
        kLog.w(
            "ComposeA11y:",
            "FOCUS_DIAG context=$context requestedId=$requestedId rootId=$rootId " +
                "accessibilityFocusedId=$accessibilityFocusedId isNavigationPending=$isNavigationPending " +
                "cacheInvalidated=$currentSemanticsNodesInvalidated inStaleMap=$inStaleMap " +
                "category=$category $softDetail",
        )
    }

    private fun getSemanticsNodesSubtree(rootId: Int): Sequence<SemanticsNodeWithAdjustedBounds> {
        if (_allSemanticsNodes != null) {
            val map = _allSemanticsNodes!!
            val root = map[rootId] ?: semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(rootId) ?: return emptySequence()
            return root.semanticsNode.hierarchicalTraversal {
                (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake
            }.map { semNode -> map[semNode.id] ?: semNode.toSemanticsNodeWithAdjustedBounds() }
        }
        val root = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(rootId) ?: return emptySequence()
        return root.semanticsNode.hierarchicalTraversal {
            (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake
        }.map { it.toSemanticsNodeWithAdjustedBounds() }
    }

    private fun getNodesInVisualOrder(
        rootId: Int,
        boundSlots: Set<Int> = emptySet(),
    ): List<SemanticsNodeWithAdjustedBounds> {
        if (boundSlots.isEmpty()) {
            sortedNodesPool?.let { return it }
        } else {
            // 主缓存已被失效（`sortedNodesPool = null`）说明语义树变了：含占位序同源过期，
            // 否则这里会命中上一棵树留下的序列。所有清空点仍只写主缓存，故在此惰性对齐。
            if (sortedNodesPool == null) sortedNodesPoolWithBoundSlots = null
            sortedNodesPoolWithBoundSlots?.let { return it }
        }
        val root = getSemanticsNode(rootId) ?: return emptyList()
        val result = mutableListOf<SemanticsNodeWithAdjustedBounds>()
        
        fun traverse(node: SemanticsNodeWithAdjustedBounds) {
            result.add(node)
            
            // Collect children, but flatten non-semantic containers to bring interactive nodes closer to the root
            val rawChildren = node.semanticsNode.replacedChildren
            val resultIds = mutableListOf<Int>()
            
            fun collectEffectiveChildren(n: SemanticsNode) {
                if (!n.isVisible) return
                val wrapper = getSemanticsNode(n.id) ?: return
                if (boundSlots.isNotEmpty() && n.id in boundSlots) {
                    // bound ExportTree 占位：自身不可聚焦，但必须按视觉位置留在判据序列里，
                    // 否则 flatten 会把它连同原生子树一起丢弃（现状即如此），
                    // [shouldHandoffForBoundExportTree] 在序列上就看不见“跨过原生子树”。
                    resultIds.add(n.id)
                    return
                }
                if (wrapper.semanticsNode.isFocusableForAccessibility || 
                    wrapper.semanticsNode.config.contains(SemanticsProperties.Text) ||
                    wrapper.semanticsNode.config.contains(SemanticsProperties.ContentDescription)) {
                    resultIds.add(n.id)
                } else {
                    // If it's just a layout container, look deeper
                    n.replacedChildren.forEach { collectEffectiveChildren(it) }
                }
            }
            
            rawChildren.forEach { collectEffectiveChildren(it) }
            
            if (resultIds.isEmpty() && rawChildren.isNotEmpty()) {
                // Fallback: If flattening results in empty list, keep original children to avoid orphan trees
                rawChildren.forEach { resultIds.add(it.id) }
            }
            
            val sortedChildren = resultIds.mapNotNull { getSemanticsNode(it) }.sortedWith { a, b ->
                val indexA = a.semanticsNode.unmergedConfig.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
                val indexB = b.semanticsNode.unmergedConfig.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
                if (indexA != indexB) {
                    indexA.compareTo(indexB)
                } else {
                    val rectA = a.adjustedBounds
                    val rectB = b.adjustedBounds
                    val topDiff = rectA.top - rectB.top
                    // Use 10px tolerance to treat items as being on the same row
                    if (kotlin.math.abs(topDiff) > 10f) {
                        topDiff.compareTo(0f)
                    } else {
                        // RTL-aware sorting: same-row items should follow reading order
                        if (node.semanticsNode.layoutNode.layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) {
                            rectB.right.compareTo(rectA.right)
                        } else {
                            rectA.left.compareTo(rectB.left)
                        }
                    }
                }
            }
            
            for (child in sortedChildren) {
                traverse(child)
            }
        }
        
        traverse(root)
        return result.also {
            if (boundSlots.isEmpty()) {
                sortedNodesPool = it
                // 主序列重建 == 语义树已变，含占位序必然过期。
                sortedNodesPoolWithBoundSlots = null
            } else {
                sortedNodesPoolWithBoundSlots = it
            }
        }
    }

    private fun getNodesInDfsOrder(
        rootId: Int,
        boundSlots: Set<Int> = emptySet(),
    ): List<SemanticsNodeWithAdjustedBounds> {
        val root = getSemanticsNode(rootId) ?: return emptyList()
        val result = mutableListOf<SemanticsNodeWithAdjustedBounds>()
        
        fun getEffectiveChildren(n: SemanticsNode): List<SemanticsNode> {
            val list = mutableListOf<SemanticsNode>()
            fun collect(curr: SemanticsNode) {
                if (!curr.isVisible) return
                curr.replacedChildren.forEach { child ->
                    if (!child.isVisible) return@forEach
                    if (boundSlots.isNotEmpty() && child.id in boundSlots) {
                        list.add(child)
                        return@forEach
                    }
                    val w = getSemanticsNode(child.id)
                    if (w != null && (w.semanticsNode.isFocusableForAccessibility || 
                        w.semanticsNode.config.contains(SemanticsProperties.Text) ||
                        w.semanticsNode.config.contains(SemanticsProperties.ContentDescription))) {
                        list.add(child)
                    } else {
                        collect(child)
                    }
                }
            }
            collect(n)
            return if (list.isEmpty() && n.replacedChildren.isNotEmpty()) n.replacedChildren else list
        }

        fun dfs(node: SemanticsNodeWithAdjustedBounds) {
            result.add(node)
            val children = getEffectiveChildren(node.semanticsNode)
            for (child in children) {
                getSemanticsNode(child.id)?.let { dfs(it) }
            }
        }
        dfs(root)
        return result
    }

    operator fun contains(elementId: Int): Boolean = getSemanticsNode(elementId) != null

    /**
     * 用户或系统通过 NDK [executeAccessibilityAction] 改变无障碍焦点时，取消「导航落地纠偏」协程，
     * 否则 [navigationProtectionJob] 仍持有 [pendingInitialFocusId]，约 1s 内会把焦点从用户新位置强行拉回，
     * 日志表现为两个虚拟 id 交替 [findNodeById]（焦点乱跳）。
     */
    private fun cancelNavigationLandingProtection(reason: String) {
        if (navigationProtectionJob == null && pendingInitialFocusId == -1) return
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "cancelNavigationLandingProtection: $reason")
        }
        navigationProtectionJob?.cancel()
        navigationProtectionJob = null
        pendingInitialFocusId = -1
    }

    private fun markInternalAccessibilityFocusAssigned() {
        lastInternalFocusAssignmentTimeMs = nowMs
    }

    private fun recordHostExecutedGainBroadcastDedupAnchor(requestedElementId: Int) {
        if (COMPOSE_A11Y_SUPPRESS_HOST_DUPLICATE_GAIN_SAME_REQUESTED_ID_MS <= 0L || requestedElementId <= 0) return
        hostExecutedGainBroadcastDedup.record(
            requestedElementId,
            nowMs,
        )
    }

    /**
     * 多实例 / 非向宿主发导航信号的嵌入层：早退路径里若不清理 [accessibilityFocusedId]，
     * [populateArkUIAccessibilityElementInfo] 仍会对旧 id 置 `hasAccessibilityFocus=true`（绿框），
     * 与宿主前台焦点（蓝框）并存。此处仅清本地状态，不向宿主补发 CLEAR/FOCUSED。
     */
    private fun clearStaleLocalAccessibilityFocusForInactiveEmbed(reason: String) {
        if (accessibilityFocusedId <= 0 &&
            !pendingPageShowAwaitingAutoFocusSeed &&
            pendingPageShowAutoFocusedIdForClearSuppress <= 0 &&
            lastHostClearActionElementId <= 0
        ) {
            return
        }
        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
            kLog.d(
                "ComposeA11y:",
                "clearStaleLocalAccessibilityFocusForInactiveEmbed: $reason " +
                    "hadFocusId=$accessibilityFocusedId",
            )
        }
        accessibilityFocusedId = -1
        pendingPageShowGainGuardAnchorId = -1
        pendingPageShowGainGuardAtMs = 0L
        pendingPageShowAutoFocusedIdForClearSuppress = -1
        pendingPageShowAwaitingAutoFocusSeed = false
        lastHostClearActionElementId = -1
        staleRegainReplayGuard.clear()
        hostExecutedGainBroadcastDedup.clear()
    }

    /**
     * 判定 STICKY 焦点是否仍有几何意义：[adjustedBounds] 为 0×0 时回退当前根容器内的裁剪坐标，
     * 与历史 [effectiveArkUiScreenRect] 一致；二者皆空则不可再作为「当前焦点」回答 ArkUI，否则绿框锚在空矩形上，
     * 且与 ArkTS [flushPageUpdateEvent] / requestFocus 不同步，表现为焦点乱跳。
     */
    private fun SemanticsNodeWithAdjustedBounds.effectiveRectForAccessibilityFocusSticky(): IntRect {
        val adj = adjustedBounds.roundToIntRect()
        if (adj.width > 0 && adj.height > 0) return adj
        val rootBounds = semanticsNode.accessibilityBoundsInRoot().roundToIntRect()
        if (rootBounds.width > 0 && rootBounds.height > 0) return rootBounds
        return adj
    }

    private fun isValidGeometryForStickyAccessibilityFocus(node: SemanticsNodeWithAdjustedBounds): Boolean {
        val r = node.effectiveRectForAccessibilityFocusSticky()
        return r.width > 0 && r.height > 0
    }

    /**
     * 供 [SemanticsOwnerListenerImpl] 在多 [SemanticsOwner] 时记录/恢复 overlay 关闭前的无障碍焦点。
     */
    internal fun peekAccessibilityFocusVirtualId(): Int = accessibilityFocusedId

    private fun isUsableOverlayRestoreAnchorId(virtualId: Int): Boolean {
        if (virtualId <= 0) return false
        val rootId = semanticsOwner.rootSemanticsNode.id
        if (virtualId == rootId) return false
        val node = getSemanticsNode(virtualId) ?: return false
        return node.semanticsNode.isFocusableForAccessibility
    }

    private fun maybeOverrideGainFocusTargetAfterOverlayDismiss(requestedElementId: Int): Int {
        if (!COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_ENABLED) return requestedElementId
        val anchorId = lastOverlayDismissRestoredFocusId
        if (anchorId <= 0) return requestedElementId
        val nowMs = nowMs
        val dtSinceRestore = nowMs - lastOverlayDismissRestoredAtMs
        val dtSinceLastOverride =
            if (lastOverlayDismissGuardOverrideAtMs > 0L) nowMs - lastOverlayDismissGuardOverrideAtMs else Long.MAX_VALUE
        val guardExpiredByIdleAfterBaseWindow =
            dtSinceRestore > COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_WINDOW_MS &&
                dtSinceLastOverride > COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_EXTEND_IDLE_MS
        val guardExpiredByAbsoluteCap =
            dtSinceRestore > COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_MAX_WINDOW_MS
        if (guardExpiredByIdleAfterBaseWindow || guardExpiredByAbsoluteCap) {
            return requestedElementId
        }
        if (requestedElementId == anchorId) return requestedElementId
        if (!isUsableOverlayRestoreAnchorId(anchorId)) {
            lastOverlayDismissRestoredFocusId = -1
            lastOverlayDismissRestoredAtMs = 0L
            lastOverlayDismissGuardOverrideAtMs = 0L
            lastOverlayDismissPageContentReanchorSentAtMs = 0L
            pendingOverlayDismissGuardClickRequestedId = -1
            pendingOverlayDismissGuardClickAnchorId = -1
            return requestedElementId
        }
        val explicitActionFresh =
            lastExplicitUserActionTargetId > 0 &&
                nowMs - lastExplicitUserActionAtMs <= COMPOSE_A11Y_GAIN_FOCUS_EXPLICIT_ACTION_BYPASS_WINDOW_MS
        if (explicitActionFresh && requestedElementId == lastExplicitUserActionTargetId) {
            pendingOverlayDismissGuardClickRequestedId = -1
            pendingOverlayDismissGuardClickAnchorId = -1
            return requestedElementId
        }
        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
            kLog.w(
                "ComposeA11y:",
                "overlayRestoreGuard override gain requested=$requestedElementId -> anchor=$anchorId " +
                    "dtMs=$dtSinceRestore lastOverrideDtMs=${if (dtSinceLastOverride == Long.MAX_VALUE) -1L else dtSinceLastOverride}",
            )
        }
        lastOverlayDismissGuardOverrideAtMs = nowMs
        pendingOverlayDismissGuardClickRequestedId = requestedElementId
        pendingOverlayDismissGuardClickAnchorId = anchorId
        return anchorId
    }

    /**
     * [restoreAccessibilityFocusAfterOverlayDismiss] 已向宿主发过 2048/32768/FOCUS_NODE；
     * 弹层撤掉后宿主仍可能对 DFS 靠前的节点（如 Back）连发 GAIN；[maybeOverrideGainFocusTargetAfterOverlayDismiss] 会把
     * **requested** 纠偏到锚点 **effective**。若此时内部 [accessibilityFocusedId] 已是锚点，再走「对齐宿主」补发
     * 在「宿主请求的 id 与 effective 相同」时可能重复朗读，故在短窗口内可跳过。
     *
     * 当 **requested != effective**（典型：宿主仍对 Back 发 GAIN、effective 已是弹层前按钮）时，
     * 仅对 **2048(requestFocus)** 做短间隔节流；FOCUSED/32768/announce 仍补发，避免「框/朗读=Back、双击走锚点」错位。
     */
    private fun shouldSuppressRedundantHostReanchorAfterOverlayRestore(
        requestedElementId: Int,
        effectiveElementId: Int,
        nowMs: Long,
    ): Boolean {
        if (!COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_REDUNDANT_HOST_REANCHOR) return false
        if (!COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_ENABLED) return false
        if (lastOverlayDismissRestoredAtMs <= 0L) return false
        if (effectiveElementId != lastOverlayDismissRestoredFocusId) return false
        if (effectiveElementId != accessibilityFocusedId) return false
        
        val dt = nowMs - lastOverlayDismissRestoredAtMs
        if (dt < 0L || dt > COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_HOST_REANCHOR_MS) return false

        // P0 FIX: Even if requested != effective (redirection happened), we should still suppress 
        // redundant signals if we just manually performed a full "Anchor Re-sync" in restore().
        return true
    }

    private fun maybeOverrideGainFocusTargetAfterPageShowRefresh(requestedElementId: Int): Int {
        if (!COMPOSE_A11Y_PAGE_SHOW_GAIN_GUARD_ENABLED) return requestedElementId
        val anchorId = pendingPageShowGainGuardAnchorId
        if (anchorId <= 0) return requestedElementId
        val nowMs = nowMs
        if (nowMs - pendingPageShowGainGuardAtMs > COMPOSE_A11Y_PAGE_SHOW_GAIN_GUARD_WINDOW_MS) {
            pendingPageShowGainGuardAnchorId = -1
            pendingPageShowGainGuardAtMs = 0L
            return requestedElementId
        }
        if (requestedElementId == anchorId) {
            pendingPageShowGainGuardAnchorId = -1
            pendingPageShowGainGuardAtMs = 0L
            return requestedElementId
        }
        if (accessibilityFocusedId != anchorId || !isUsableOverlayRestoreAnchorId(anchorId)) {
            pendingPageShowGainGuardAnchorId = -1
            pendingPageShowGainGuardAtMs = 0L
            return requestedElementId
        }
        pendingPageShowGainGuardAnchorId = -1
        pendingPageShowGainGuardAtMs = 0L
        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
            kLog.w(
                "ComposeA11y:",
                "pageShowGainGuard override gain requested=$requestedElementId -> anchor=$anchorId " +
                    "dtMsSincePageShow=${nowMs - lastInternalFocusAssignmentTimeMs}",
            )
        }
        return anchorId
    }

    private fun maybeOverrideClickTargetAfterOverlayDismiss(requestedElementId: Int): Int {
        if (!COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_ENABLED) return requestedElementId
        if (pendingOverlayDismissGuardClickRequestedId <= 0) return requestedElementId
        val anchorId = lastOverlayDismissRestoredFocusId
        if (anchorId <= 0) {
            pendingOverlayDismissGuardClickRequestedId = -1
            pendingOverlayDismissGuardClickAnchorId = -1
            return requestedElementId
        }
        if (requestedElementId == anchorId) return requestedElementId
        if (pendingOverlayDismissGuardClickRequestedId != requestedElementId) return requestedElementId
        if (pendingOverlayDismissGuardClickAnchorId != anchorId) {
            pendingOverlayDismissGuardClickRequestedId = -1
            pendingOverlayDismissGuardClickAnchorId = -1
            return requestedElementId
        }
        if (accessibilityFocusedId != anchorId) {
            // 焦点已脱离 anchor，视为真实用户导航，消费掉旧令牌。
            pendingOverlayDismissGuardClickRequestedId = -1
            pendingOverlayDismissGuardClickAnchorId = -1
            return requestedElementId
        }
        if (!isUsableOverlayRestoreAnchorId(anchorId)) {
            pendingOverlayDismissGuardClickRequestedId = -1
            pendingOverlayDismissGuardClickAnchorId = -1
            return requestedElementId
        }
        pendingOverlayDismissGuardClickRequestedId = -1
        pendingOverlayDismissGuardClickAnchorId = -1
        val nowMs = nowMs
        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
            kLog.w(
                "ComposeA11y:",
                "overlayRestoreGuard override click(token) requested=$requestedElementId -> anchor=$anchorId " +
                    "dtMsSinceRestore=${nowMs - lastOverlayDismissRestoredAtMs}",
            )
        }
        return anchorId
    }


    /**
     * 导航稳定后的延迟 [COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED]：若读屏焦点已在 [targetVirtualId] 且节点可聚焦、
     * 有几何意义，则无需 ArkTS [flushPageUpdateEvent]（尤其避免先发 [accessibilityFocusClear] 后被宿主 FAB 填空）。
     */
    internal fun shouldSkipArkTsPageNotifyForStableNavigationTarget(targetVirtualId: Int): Boolean {
        if (targetVirtualId <= 0) return false
        if (accessibilityFocusedId != targetVirtualId) return false
        val w = getSemanticsNode(targetVirtualId) ?: return false
        if (!w.semanticsNode.isFocusableForAccessibility) return false
        return isValidGeometryForStickyAccessibilityFocus(w)
    }

    /**
     * Dialog/Popup 等 overlay 移除后：若 [virtualId] 仍在本语义树内，写回 [accessibilityFocusedId] 并通知 Kit，
     * 否则主场景子树未变时 diff 路径不会触发落焦，读屏会落到 DFS 序靠前的节点（如 TopBar「返回」）。
     */
    internal fun restoreAccessibilityFocusAfterOverlayDismiss(virtualId: Int) {
        if (!accessibilityEnabled) return
        if (!isUsableOverlayRestoreAnchorId(virtualId)) {
            lastOverlayDismissRestoredFocusId = -1
            lastOverlayDismissRestoredAtMs = 0L
            lastOverlayDismissGuardOverrideAtMs = 0L
            lastOverlayDismissPageContentReanchorSentAtMs = 0L
            pendingOverlayDismissGuardClickRequestedId = -1
            pendingOverlayDismissGuardClickAnchorId = -1
            if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                kLog.w(
                    "ComposeA11y:",
                    "restoreAccessibilityFocusAfterOverlayDismiss ignore unusable target=$virtualId",
                )
            }
            return
        }
        markInternalAccessibilityFocusAssigned()
        accessibilityFocusedId = virtualId
        needsInitialFocus = false
        pendingOverlayDismissGuardClickRequestedId = -1
        pendingOverlayDismissGuardClickAnchorId = -1
        lastOverlayDismissRestoredFocusId = virtualId
        lastOverlayDismissRestoredAtMs = nowMs
        lastOverlayDismissGuardOverrideAtMs = lastOverlayDismissRestoredAtMs
        // 与 restore 内已发的 2048 对齐，短窗内宿主再 GAIN(Back) 时跳过重复 2048，但仍可补 FOCUSED/读屏对齐。
        lastOverlayDismissPageContentReanchorSentAtMs = lastOverlayDismissRestoredAtMs
        forceRestoreAccessibilityFocusSignals(focusedId = virtualId, pageUpdateNodeId = semanticsOwner.rootSemanticsNode.id)
    }

    /**
     * 强制将无障碍焦点锚定到 [focusedId] 并触发 TTS 播报的 5 步信号组合拳。
     * 适用于旋转恢复、overlay dismiss 等需要主动抢回焦点的场景。
     *
     * @param focusedId 目标焦点节点 virtualId。
     * @param pageUpdateNodeId PAGE_CONTENT_UPDATE 的发送节点。
     *   - overlay dismiss：传 rootId（整页结构发生变化，全页刷新合理）。
     *   - 旋转恢复：传 focusedId（只刷新目标节点，避免全页重扫触发系统落焦到 DFS 第一项）。
     */
    private fun forceRestoreAccessibilityFocusSignals(
        focusedId: Int,
        pageUpdateNodeId: Int = focusedId,
    ) {
        // 1. 标记为活跃元素，向 ArkUI 暗示此节点是新焦点目标。
        sendEvent(focusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SELECTED)
        // 2. HOVER_ENTER/FOCUSED_INPUT (0x80)：强制重置 ArkUI C++ 引擎的遍历游标。
        @Suppress("UNCHECKED_CAST")
        sendEvent(focusedId, 0x00000080u as platform.arkui.ArkUI_AccessibilityEventType)
        // 3. PAGE_CONTENT_UPDATE + requestFocusId：引导系统焦点重置逻辑。
        sendEvent(pageUpdateNodeId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = focusedId)
        // 4. ACCESSIBILITY_FOCUSED：触发 TTS 播报，确保读屏立刻朗读正确节点。
        sendEvent(focusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
        // 5. FOCUS_NODE_UPDATE：深度同步物理坐标，确保黄色高亮边框稳固贴合到新位置。
        sendEvent(focusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
    }

    /**
     * 在从列表移除 overlay [SemanticsOwner] 之前调用：对 overlay 根发 [PAGE_OPEN] 的配对 [PAGE_CLOSE]，
     * 避免 dispose 里再发 PAGE_STATE 导致 Kit 在子树已撤后仍查 id → -10002。
     */
    internal fun emitOverlayPageCloseBeforeUnregister() {
        if (!accessibilityEnabled) return
        if (!isOverlayMediator) return
        if (!COMPOSE_A11Y_OVERLAY_PAGE_OPEN_CLOSE_ENABLED) return
        val overlayRootId = semanticsOwner.rootSemanticsNode.id
        val overlayFocusedId = accessibilityFocusedId
        if (overlayFocusedId > 0 && getSemanticsNode(overlayFocusedId) != null) {
            accessibilityFocusedId = -1
            // P0 FIX: Silence focus-clearing signals for transient overlays.
            // Sending FOCUS_CLEARED here during handle dismissal triggers a global focus reset in ArkUI.
            // Let the system handle native view removal naturally.
            val isMajorOverlay = semanticsOwner.rootSemanticsNode.config.contains(SemanticsProperties.IsDialog) ||
                                 semanticsOwner.rootSemanticsNode.config.contains(SemanticsProperties.PaneTitle)
            if (isMajorOverlay) {
                sendEvent(overlayFocusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
            }
        }
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d(
                "ComposeA11y:",
                "emitOverlayPageCloseBeforeUnregister: rootId=$overlayRootId (pairs emitMajorPageStructuralSignal PAGE_OPEN)",
            )
        }
        
        // P0 FIX: Only send PAGE_CLOSE for major overlays (Dialogs or those with a PaneTitle).
        // Transient overlays like selection handles should not trigger page-level structural signals
        // as they disrupt the focus context of the underlying main page.
        val isMajorOverlay = semanticsOwner.rootSemanticsNode.config.contains(SemanticsProperties.IsDialog) ||
                             semanticsOwner.rootSemanticsNode.config.contains(SemanticsProperties.PaneTitle)
        if (isMajorOverlay) {
            sendEvent(overlayRootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CLOSE)
        }
    }

    private var pendingStaleA11yVirtualIdForHostKitSync: Int = -1

    private fun notePendingStaleA11yVirtualIdForHostKitSync(virtualId: Int) {
        if (virtualId > 0) pendingStaleA11yVirtualIdForHostKitSync = virtualId
    }

    private fun noteAccessibilityVirtualIdBecameStale(virtualId: Int) {
        notePendingStaleA11yVirtualIdForHostKitSync(virtualId)
    }

    /** 供宿主 notifyPageChanged 等路径消费一次（多 Mediator 时可扩展为合并）。 */
    internal fun consumePendingStaleA11yVirtualIdForHostKitSync(): Int {
        val v = pendingStaleA11yVirtualIdForHostKitSync
        pendingStaleA11yVirtualIdForHostKitSync = -1
        return v
    }

    /** 弹层 Owner 销毁时把虚拟 id 记入 pending，供 ArkTS 侧 stale 链对齐。 */
    internal fun markVirtualIdStaleForHostKitSync(virtualId: Int) {
        if (virtualId > 0) noteAccessibilityVirtualIdBecameStale(virtualId)
    }

    fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
        if (!accessibilityEnabled) return
        needsInitialFocus = true
        currentSemanticsNodesInvalidated = true
        checkForSemanticsChanges()
    }

    private fun findInitialFocusCandidate(node: SemanticsNode): SemanticsNode? {
        // Use the consistent order lists (Visual vs DFS) that the rest of the system uses
        sortedNodesPool = null
        val nodes = if (useVisualSpatialOrder) getNodesInVisualOrder(node.id) else getNodesInDfsOrder(node.id)

        // 1. Structural Priority: First focusable item in the consistent reading order.
        // This is the most natural landing spot (e.g., the Back button in a TopAppBar).
        nodes.find { it.semanticsNode.isFocusableForAccessibility }?.let { return it.semanticsNode }

        // 2. Semantic Fallback: PaneTitle (Standard for page titles if no interaction found)
        nodes.find { it.semanticsNode.config.getOrNull(SemanticsProperties.PaneTitle)?.isNotEmpty() == true }?.let { return it.semanticsNode }

        // 3. Semantic Fallback: Heading
        nodes.find { it.semanticsNode.config.contains(SemanticsProperties.Heading) }?.let { return it.semanticsNode }

        return null
    }

    /**
     * 路由稳定扫描落地 id：在 [findInitialFocusCandidate] 给出 [dfsCandidateId]（常为 DFS/视觉序首个可聚焦内容区）
     * 之前，若读屏已通过 GAIN 把 [accessibilityFocusedId] 落在仍存在于树内、可聚焦且有几何意义的节点上（如 TopBar 标题），
     * 则优先保留该 id，避免 [notifyNavigationFinished] 延迟脉冲把焦点从 10 抢回 103。
     */
    private fun resolveStableLandingFocusIdPreferCurrent(dfsCandidateId: Int): Int {
        if (dfsCandidateId <= 0) return dfsCandidateId
        val current = accessibilityFocusedId
        if (current <= 0 || current == dfsCandidateId) return dfsCandidateId

        val wrapper = getSemanticsNode(current) ?: run {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "stable landing: currentFocus=$current not in tree, using dfsCandidate=$dfsCandidateId",
                )
            }
            return dfsCandidateId
        }
        if (!wrapper.semanticsNode.isFocusableForAccessibility) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "stable landing: currentFocus=$current not focusable-for-a11y, using dfsCandidate=$dfsCandidateId",
                )
            }
            return dfsCandidateId
        }
        if (!isValidGeometryForStickyAccessibilityFocus(wrapper)) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "stable landing: currentFocus=$current has no valid a11y geometry, using dfsCandidate=$dfsCandidateId",
                )
            }
            return dfsCandidateId
        }
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d(
                "ComposeA11y:",
                "stable landing: preferring currentFocus=$current over dfsCandidate=$dfsCandidateId",
            )
        }
        return current
    }

    /** True when Provider Find* may return ElementInfo (Full session OR Inspect latch). */
    internal val isProviderQueryEnabled: Boolean
        get() = accessibilityEnabled || structureQueryEnabled

    /**
     * a11y OFF 但结构查询闩已开：Provider `Find*` 可读树，事件/焦点热路径保持关闭。
     * 供注册侧判定「UI Viewer 应可见」（现场区分「闩未开」与「查询未到达 Provider」）。
     */
    internal val isInspectLatchOnly: Boolean
        get() = structureQueryEnabled && !accessibilityEnabled

    /**
     * Inspect-only: open structure queries without Full enable (events/focus hot path stay off).
     * Soft-disable of system a11y keeps this true so UI Viewer still sees CMP nodes.
     */
    internal fun setStructureQueryEnabled(enabled: Boolean) {
        if (structureQueryEnabled == enabled) return
        structureQueryEnabled = enabled
        if (enabled) {
            // Drop stale empty cache from prior Full-off so next Find* rebuilds from live tree.
            currentSemanticsNodesInvalidated = true
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "structureQueryEnabled=true (Inspect latch)")
            }
        }
    }

    internal fun setAccessibilityEnabled(
        enabled: Boolean,
        screenReaderEnabled: Boolean = false,
        animationReduceEnabled: Boolean = false,
        touchMode: Int = 0,
        seniorModeEnabled: Boolean = false
    ) {
        // 同步底层状态到 LocalAccessibilityManager.current
        (accessibilityManager as? OHOSAccessibilityManager)?.apply {
            this.isScreenReaderEnabled = screenReaderEnabled
            this.isAnimationReduceEnabled = animationReduceEnabled
            this.touchMode = touchMode
            this.isSeniorModeEnabled = seniorModeEnabled
        }

        if (accessibilityEnabled == enabled) return
        accessibilityEnabled = enabled
        if (enabled) {
            onAccessibilityEnabled()
            // Owner / FrameNode may have been ready while a11y was off; retry ExportTree binds.
            val composeId = hostArkUIViewControllerId
            if (composeId.isNotEmpty()) {
                AccessibilityExportTreeBindingManager.retryPendingBinds(composeId)
            }
            if (accessibilityExportTreeBindDebugMode) {
                kLog.w(
                    "ComposeA11y:",
                    "ExportTree DEBUG mode ON platformSupported=" +
                        "${AccessibilityExportTreeBindingManager.isPlatformBindSupported()} " +
                        "focusablePlaceholder=$accessibilityExportTreeDebugFocusablePlaceholder " +
                        "(set accessibilityExportTreeBindDebugMode=false after real OS Bind)",
                )
            }
            currentSemanticsNodesInvalidated = true
            // Late enable (settings toggle without process restart): OS/Inspector may have
            // cached an empty Provider tree from FindById while disabled — force re-query.
            sendEvent(
                semanticsOwner.rootSemanticsNode.id,
                ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
            )
        }
        if (!enabled) {
            _allSemanticsNodes = null
            _previousSemanticsNodes = null
            transientSnackBarTrackedSemanticsIds.clear()
            currentSemanticsNodesInvalidated = true
            accessibilityJob?.cancel()
            accessibilityJob = null
        }
    }

    fun findAccessibilityNodeInfosById(
        elementId: Int,
        mode: ArkUI_AccessibilitySearchMode,
        requestId: Int,
        elementList: ArkUIAccessibilityElementInfoList
    ): Boolean {
        // Full OR Inspect: UI Viewer FindById must work with system a11y OFF.
        if (!isProviderQueryEnabled) return false
        return try {
            var found = false
            if (mode == ARKUI_ACCESSIBILITY_NATIVE_SEARCH_MODE_PREFETCH_RECURSIVE_CHILDREN) {
                val rootId = if (elementId > 0) elementId else semanticsOwner.rootSemanticsNode.id
                var attached = 0
                for (node in getSemanticsNodesSubtree(rootId)) {
                    if (attached >= MAX_RECURSIVE_PREFETCH_NODES) break
                    val slot = elementList.addAndGetAccessibilityElementInfo() ?: break
                    if (createNodeInfo(node.semanticsNode.id, slot, node)) {
                        attached++
                        found = true
                    }
                }
            } else {
                val id = if (elementId > 0) elementId else semanticsOwner.rootSemanticsNode.id
                val node = getSemanticsNode(id)
                if (node != null) {
                    val slot = elementList.addAndGetAccessibilityElementInfo() ?: return false
                    found = createNodeInfo(id, slot, node)
                } else {
                    if (id == accessibilityFocusedId) {
                        if (COMPOSE_A11Y_FOCUS_LOOKUP_DIAG) {
                            kLog.d("ComposeA11y:", "Focused node $id not found in tree, clearing stale focus silently")
                        }
                        accessibilityFocusedId = -1
                        sendEvent(id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
                        sendEvent(-1, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                        found = false
                    }
                }
            }
            found
        } catch (t: Throwable) {
            kLog.e("ComposeA11y:", "findAccessibilityNodeInfosById failed", t)
            false
        }
    }

    fun findAccessibilityNodeInfosByText(
        text: String,
        elementId: Int,
        requestId: Int,
        elementList: ArkUIAccessibilityElementInfoList
    ): Boolean {
        if (!isProviderQueryEnabled) return false
        return try {
            var found = false
            var matches = 0
            val scopeRoot = if (elementId > 0) elementId else semanticsOwner.rootSemanticsNode.id
            
            // Consistent order applied to text search targeting
            val searchScopeNodes = if (useVisualSpatialOrder) {
                getNodesInVisualOrder(scopeRoot)
            } else {
                getNodesInDfsOrder(scopeRoot)
            }
            
            for (node in searchScopeNodes) {
                if (matches >= MAX_TEXT_SEARCH_RESULTS) break
                val nodeText = node.semanticsNode.allContentText
                if (nodeText?.contains(text, ignoreCase = true) == true) {
                    val slot = elementList.addAndGetAccessibilityElementInfo() ?: break
                    if (createNodeInfo(node.semanticsNode.id, slot, node)) {
                        found = true
                        matches++
                    }
                }
            }
            found
        } catch (t: Throwable) {
            kLog.e("ComposeA11y:", "findAccessibilityNodeInfosByText failed", t)
            false
        }
    }

    fun findFocusedAccessibilityNode(
        elementId: Int,
        type: Int,
        requestId: Int,
        info: ArkUIAccessibilityElementInfo
    ): Boolean {
        if (!accessibilityEnabled) return false
        if (COMPOSE_A11Y_HOTPATH_TRACE) {
            kLog.d("ComposeA11y:", "findFocusedNode id=$elementId type=$type req=$requestId currentFocus=$accessibilityFocusedId")
        }

        // NATIVE FOCUS LOCK: If focus is handed off to native, tell ArkUI we have no focus here.
        if (isNativeFocusActive && type == ARKUI_ACCESSIBILITY_NATIVE_FOCUS_TYPE_ACCESSIBILITY) {
            if (COMPOSE_A11Y_HOTPATH_TRACE) {
                kLog.d("ComposeA11y:", "findFocusedNode: Native Focus Active, returning null to avoid stealing back.")
            }
            return false
        }

        // Sticky focus: 节点仍在树中且有效面积非 0 时才维持；否则清内存焦点，避免 0×0 仍 STICKY 与宿主 requestFocus 打架。
        // 未 placement（isPlaced=false）的 Lazy 子项仍可能被读出非零 rect，但宿主随后 FindNodeById 常 -10002；见 BOUNDS_DIAG。
        if (type == ARKUI_ACCESSIBILITY_NATIVE_FOCUS_TYPE_ACCESSIBILITY && accessibilityFocusedId != -1) {
            val targetId = accessibilityFocusedId
            val node = getSemanticsNode(targetId)
            val nowMsSticky = nowMs
            val inFreshFocusGrace = (nowMsSticky - lastInternalFocusAssignmentTimeMs) < A11Y_TIME_MEDIUM_MS
            val allowStickyDespiteEmptyRect =
                navigationProtectionJob?.isActive == true || isNavigationPending || inFreshFocusGrace
            val placedOk = node?.semanticsNode?.layoutNode?.isPlaced == true
            val geometryOk = node != null && isValidGeometryForStickyAccessibilityFocus(node)
            val stickyOk =
                if (COMPOSE_A11Y_STICKY_REQUIRES_PLACED) {
                    (placedOk && geometryOk) || allowStickyDespiteEmptyRect
                } else {
                    geometryOk || allowStickyDespiteEmptyRect
                }
            when {
                node != null && stickyOk -> {
                    if (COMPOSE_A11Y_HOTPATH_TRACE) {
                        kLog.d("ComposeA11y:", "findFocusedNode returning STICKY target node id=$targetId")
                    }
                    return createNodeInfo(targetId, info, node)
                }
                node != null -> {
                    val reason = buildString {
                        if (!geometryOk) append("zero effective rect")
                        if (COMPOSE_A11Y_STICKY_REQUIRES_PLACED && !placedOk) {
                            if (isNotEmpty()) append("; ")
                            append("not placed")
                        }
                        if (isEmpty()) append("sticky ineligible")
                    }
                    if (COMPOSE_A11Y_HOTPATH_TRACE) {
                        kLog.d("ComposeA11y:", "findFocusedNode STICKY dropped id=$targetId ($reason, clear internal focus)")
                    }
                    accessibilityFocusedId = -1
                    markVirtualIdStaleForHostKitSync(targetId)
                    sendEvent(targetId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
                    sendEvent(-1, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                }
                else -> { }
            }
        }

        val focusedNode = when (type) {
            ARKUI_ACCESSIBILITY_NATIVE_FOCUS_TYPE_ACCESSIBILITY -> getSemanticsNode(accessibilityFocusedId)
            ARKUI_ACCESSIBILITY_NATIVE_FOCUS_TYPE_INPUT -> semanticsOwner.findFocusedInputSemanticsNodeWithAdjustedBounds()
            else -> null
        }
        if (focusedNode != null) {
            return createNodeInfo(focusedNode.semanticsNode.id, info, focusedNode)
        }
        if (type == ARKUI_ACCESSIBILITY_NATIVE_FOCUS_TYPE_ACCESSIBILITY && accessibilityFocusedId != -1) {
            logFocusTargetResolution("findFocusedAccessibilityNode_miss", accessibilityFocusedId)
        }
        return false
    }

    private fun linearFocusableNodesForNavigation(): List<SemanticsNodeWithAdjustedBounds> {
        return if (useVisualSpatialOrder) {
            getNodesInVisualOrder(semanticsOwner.rootSemanticsNode.id)
        } else {
            getNodesInDfsOrder(semanticsOwner.rootSemanticsNode.id)
        }.filter {
            val node = it.semanticsNode
            val isInteractive = node.config.contains(SemanticsActions.OnClick) ||
                node.config.contains(SemanticsProperties.EditableText) ||
                node.config.contains(SemanticsProperties.Focused)
            val isCollectionItem = node.config.contains(SemanticsProperties.CollectionItemInfo) ||
                node.unmergedConfig.contains(SemanticsProperties.CollectionItemInfo)
            
            val isPlacedAndVisible = it.semanticsNode.layoutNode.isPlaced && it.adjustedBounds.width > 0f && it.adjustedBounds.height > 0f
            
            // P0 Fix: When horizontal auto-scroll skip is enabled, we strictly enforce 
            // physical visibility for ALL navigation candidates. This prevents focus 
            // from jumping to off-screen list items which causes oscillation.
            val canBypassVisibility = !COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL && (isInteractive || isCollectionItem)

            it.semanticsNode.isFocusableForAccessibility && (
                isPlacedAndVisible ||
                canBypassVisibility || 
                node.id == accessibilityFocusedId
            )
        }
    }

    /** @return anchor index in [nodes], or -1 */
    private fun indexOfLinearFocusAnchor(nodes: List<SemanticsNodeWithAdjustedBounds>, elementId: Int): Int {
        var index = nodes.indexOfFirst { it.semanticsNode.id == elementId }
        if (index == -1) {
            _allSemanticsNodes?.get(elementId)?.let { current ->
                val center = current.adjustedBounds.center
                var minDistance = Float.MAX_VALUE
                nodes.forEachIndexed { i, node ->
                    val dist = (node.adjustedBounds.center - center).getDistanceSquared()
                    if (dist < minDistance) {
                        minDistance = dist
                        index = i
                    }
                }
                if (index != -1) {
                    if (COMPOSE_A11Y_HOTPATH_TRACE) {
                        kLog.d(
                            "ComposeA11y:",
                            "linearFocusAnchor: id=$elementId lost in linear list; geometric match index=$index distSq=$minDistance",
                        )
                    }
                }
            }
        }
        return index
    }

    /**
     * 仅诊断：记录“刚 CLEAR 当前焦点后下一次 GAIN 回到顶部”的异常序列，不修改焦点目标。
     * 用户反馈强制重写目标会带来副作用，因此这里保持 ArkUI 原始目标，仅输出可复现上下文用于根因定位。
     */
    private fun logUnexpectedGainFallbackAfterClear(requestedElementId: Int) {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) return
        val clearedId = lastClearedFocusedIdForSequentialTraversal
        if (requestedElementId <= 0 || clearedId <= 0) return
        val nowMs = nowMs
        if (nowMs - lastClearedFocusedAtMs > COMPOSE_A11Y_FOCUS_CLEAR_COOLDOWN_MS) return
        if (requestedElementId == clearedId) return
        val nodes = linearFocusableNodesForNavigation()
        if (nodes.isEmpty()) return
        val clearedIdx = indexOfLinearFocusAnchor(nodes, clearedId)
        val requestedIdx = indexOfLinearFocusAnchor(nodes, requestedElementId)
        if (clearedIdx < 0 || requestedIdx < 0) return
        if (requestedIdx > 3) return
        if (clearedIdx < 6) return
        val expectedNextId = nodes.getOrNull(clearedIdx + 1)?.semanticsNode?.id ?: -1
        kLog.w(
            "ComposeA11y:",
            "gainFallbackDiag requested=$requestedElementId(topIdx=$requestedIdx) " +
                "afterClear=$clearedId(idx=$clearedIdx) expectedNext=$expectedNextId",
        )
    }

    /**
     * 宿主在 CLEAR(当前 item) 后若把 GAIN 落到不同滚动容器（常见：从内层 Lazy 跳到外层顶部文本），
     * 将目标纠偏到被 CLEAR 项同容器内的相邻项，避免读屏焦点“外跳”。
     */
    private fun maybeOverrideGainFocusTargetAfterClear(requestedElementId: Int): Int {
        if (!COMPOSE_A11Y_GAIN_FOCUS_KEEP_WITHIN_SCROLL_CONTAINER_AFTER_CLEAR) return requestedElementId
        val nowMs = nowMs
        fun isDirectActionableTarget(id: Int): Boolean {
            if (id <= 0) return false
            val requestedWrapper = getSemanticsNode(id) ?: return false
            val cfg = requestedWrapper.semanticsNode.config
            val uncfg = requestedWrapper.semanticsNode.unmergedConfig
            return cfg.getOrNull(SemanticsActions.OnClick) != null ||
                uncfg.getOrNull(SemanticsActions.OnClick) != null ||
                cfg.getOrNull(SemanticsActions.SetText) != null ||
                uncfg.getOrNull(SemanticsActions.SetText) != null ||
                cfg.getOrNull(SemanticsActions.SetSelection) != null ||
                uncfg.getOrNull(SemanticsActions.SetSelection) != null ||
                cfg.contains(SemanticsProperties.ToggleableState) ||
                uncfg.contains(SemanticsProperties.ToggleableState) ||
                cfg.getOrNull(SemanticsProperties.Selected) != null ||
                uncfg.getOrNull(SemanticsProperties.Selected) != null
        }
        // 用户直接点外部可交互控件时应允许切出，不应用“顺序导航防外跳”纠偏。
        if (isDirectActionableTarget(requestedElementId)) return requestedElementId
        val explicitActionFresh =
            lastExplicitUserActionTargetId > 0 &&
                nowMs - lastExplicitUserActionAtMs <= COMPOSE_A11Y_GAIN_FOCUS_EXPLICIT_ACTION_BYPASS_WINDOW_MS
        if (explicitActionFresh && requestedElementId == lastExplicitUserActionTargetId) {
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "gainOverride bypass by explicitAction target=$requestedElementId dtMs=${nowMs - lastExplicitUserActionAtMs}",
                )
            }
            return requestedElementId
        }

        fun innermostScrollableAncestorOf(id: Int): Int? {
            if (id <= 0) return null
            val node = getSemanticsNode(id)?.semanticsNode ?: return null
            return collectScrollableAncestorsInnermostFirst(node).firstOrNull()
        }
        val primaryClearFresh =
            lastClearedFocusedIdForSequentialTraversal > 0 &&
                nowMs - lastClearedFocusedAtMs <= COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_AFTER_CLEAR_WINDOW_MS
        val auxiliaryClearFresh =
            lastAuxiliaryClearedIdForSequentialTraversal > 0 &&
                nowMs - lastAuxiliaryClearedAtMs <= COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_AFTER_CLEAR_WINDOW_MS
        val clearAnchorId =
            when {
                primaryClearFresh -> lastClearedFocusedIdForSequentialTraversal
                auxiliaryClearFresh -> lastAuxiliaryClearedIdForSequentialTraversal
                else -> -1
            }
        val focusedAnchorFresh =
            accessibilityFocusedId > 0 &&
                auxiliaryClearFresh &&
                nowMs - lastAuxiliaryClearedAtMs <= COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_AFTER_CLEAR_WINDOW_MS
        val clearAnchorContainer = innermostScrollableAncestorOf(clearAnchorId)
        val focusedAnchorContainer = innermostScrollableAncestorOf(accessibilityFocusedId)
        val anchorId =
            when {
                clearAnchorId > 0 &&
                    clearAnchorContainer != null &&
                    (focusedAnchorContainer == null || clearAnchorContainer == focusedAnchorContainer) -> clearAnchorId
                focusedAnchorFresh && focusedAnchorContainer != null -> accessibilityFocusedId
                clearAnchorId > 0 && clearAnchorContainer != null -> clearAnchorId
                focusedAnchorFresh -> accessibilityFocusedId
                else -> -1
            }
        if (requestedElementId <= 0 || anchorId <= 0) return requestedElementId
        if (requestedElementId == anchorId) return requestedElementId

        val nodes = linearFocusableNodesForNavigation()
        if (nodes.isEmpty()) return requestedElementId
        val clearedIdx = indexOfLinearFocusAnchor(nodes, anchorId)
        val requestedIdx = indexOfLinearFocusAnchor(nodes, requestedElementId)
        if (clearedIdx < 0) return requestedElementId

        val clearedNode = getSemanticsNode(anchorId)?.semanticsNode ?: return requestedElementId
        val requestedNode = getSemanticsNode(requestedElementId)?.semanticsNode
        val clearedScrollableAncestor = collectScrollableAncestorsInnermostFirst(clearedNode).firstOrNull()
        
        // P0 FIX: During layout transients (active typing), relax the scroll-container requirement.
        // We want to pin focus to the TextField even if it's not inside a scrollable container.
        val now = nowMs
        val isLikelyLayoutTransient = now - lastLayoutActivityTimeMs < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS
        if (clearedScrollableAncestor == null && !isLikelyLayoutTransient) return requestedElementId
        
        val requestedScrollableAncestor =
            requestedNode?.let { collectScrollableAncestorsInnermostFirst(it).firstOrNull() }
        // 若 requested 仍在同内层容器，视为正常切焦点，不介入。
        if (requestedScrollableAncestor == clearedScrollableAncestor) return requestedElementId
        val stableFocusedId =
            accessibilityFocusedId.takeIf { focusedId ->
                focusedId > 0 &&
                    nowMs - lastInternalFocusAssignmentTimeMs <= COMPOSE_A11Y_GAIN_FOCUS_REUSE_CURRENT_FOCUS_WINDOW_MS &&
                    innermostScrollableAncestorOf(focusedId) == clearedScrollableAncestor
            }
        if (stableFocusedId != null && stableFocusedId != requestedElementId) {
            lastGainOverrideAtMs = nowMs
            lastGainOverrideEffectiveId = stableFocusedId
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.w(
                    "ComposeA11y:",
                    "gainOverrideDiag requested=$requestedElementId(topIdx=$requestedIdx) " +
                        "afterClear=$anchorId(idx=$clearedIdx) " +
                        "reuseCurrentFocus=$stableFocusedId requestedContainer=$requestedScrollableAncestor " +
                        "clearedContainer=$clearedScrollableAncestor",
                )
            }
            return stableFocusedId
        }

        val maxSpan = COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_NEARBY_SCAN_SPAN
        val continuityBaseId =
            if (lastGainOverrideEffectiveId > 0 &&
                nowMs - lastGainOverrideAtMs <= COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_CONTINUITY_WINDOW_MS
            ) {
                val continuityNode = getSemanticsNode(lastGainOverrideEffectiveId)?.semanticsNode
                val continuityContainer =
                    continuityNode?.let { collectScrollableAncestorsInnermostFirst(it).firstOrNull() }
                if (continuityContainer != null && continuityContainer == clearedScrollableAncestor) {
                    lastGainOverrideEffectiveId
                } else {
                    anchorId
                }
            } else {
                anchorId
            }
        val continuityBaseIdx = indexOfLinearFocusAnchor(nodes, continuityBaseId).takeIf { it >= 0 } ?: clearedIdx
        val forwardCandidates = mutableListOf<Int>()
        val backwardCandidates = mutableListOf<Int>()
        for (step in 1..maxSpan) {
            nodes.getOrNull(continuityBaseIdx + step)?.semanticsNode?.id?.let { forwardCandidates.add(it) }
            nodes.getOrNull(continuityBaseIdx - step)?.semanticsNode?.id?.let { backwardCandidates.add(it) }
        }
        val orderedCandidates = linkedSetOf<Int>()
        // Prefer continuity without jump: try current clear anchor first, then near neighbors.
        orderedCandidates.add(anchorId)
        orderedCandidates.addAll(forwardCandidates)
        orderedCandidates.addAll(backwardCandidates)
        if (orderedCandidates.isEmpty()) return requestedElementId

        fun isViableCandidate(candidateId: Int): Boolean {
            if (candidateId <= 0) return false
            val candidateNode = getSemanticsNode(candidateId)?.semanticsNode ?: return false
            val candidateAncestor = collectScrollableAncestorsInnermostFirst(candidateNode).firstOrNull()
            val candidateBounds = getSemanticsNode(candidateId)?.adjustedBounds
            return candidateAncestor != null &&
                candidateAncestor == clearedScrollableAncestor &&
                candidateBounds != null &&
                candidateBounds.width > 1f &&
                candidateBounds.height > 1f
        }

        val replacementId =
            orderedCandidates.firstOrNull { candidateId -> isViableCandidate(candidateId) } ?: return requestedElementId
        if (replacementId != requestedElementId) {
            lastGainOverrideAtMs = nowMs
            lastGainOverrideEffectiveId = replacementId
        }

        if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
            kLog.w(
                "ComposeA11y:",
                "gainOverrideDiag requested=$requestedElementId(topIdx=$requestedIdx) " +
                    "afterClear=$anchorId(idx=$clearedIdx) " +
                    "base=$continuityBaseId(baseIdx=$continuityBaseIdx) " +
                    "requestedContainer=$requestedScrollableAncestor clearedContainer=$clearedScrollableAncestor " +
                    "-> replacement=$replacementId",
            )
        }
        return replacementId
    }

    /**
     * 当 GAIN 被从外层 requested 改写到内部 effective 时，补一条 announce，避免「焦点框在内层但读到外层文案」。
     */
    private fun maybeAnnounceForOverriddenGain(requestedElementId: Int, effectiveElementId: Int) {
        if (!COMPOSE_A11Y_ANNOUNCE_ON_GAIN_OVERRIDE) return
        if (requestedElementId <= 0 || effectiveElementId <= 0) return
        if (requestedElementId == effectiveElementId) return
        val effective = getSemanticsNode(effectiveElementId)?.semanticsNode ?: return
        val announceText = effective.allContentText?.trim().orEmpty()
        if (announceText.isEmpty()) return
        sendEvent(
            effectiveElementId,
            ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ANNOUNCE_FOR_ACCESSIBILITY,
            announceText = announceText,
        )
        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
            kLog.w(
                "ComposeA11y:",
                "gainOverrideAnnounce requested=$requestedElementId effective=$effectiveElementId text=\"$announceText\"",
            )
        }
    }

    fun findNextFocusAccessibilityNode(
        elementId: Int,
        direction: ArkUI_AccessibilityFocusMoveDirection,
        requestId: Int,
        info: ArkUIAccessibilityElementInfo
    ): Boolean {
        if (!isProviderQueryEnabled) return false
        if (COMPOSE_A11Y_HOTPATH_TRACE) {
            kLog.d("ComposeA11y:", "findNextFocus elementId=$elementId direction=$direction focus=$accessibilityFocusedId useVisualOrder=$useVisualSpatialOrder")
        }

        val nodes = linearFocusableNodesForNavigation()

        if (nodes.isEmpty()) {
            if (COMPOSE_A11Y_HOTPATH_TRACE) {
                kLog.w("ComposeA11y:", "findNext: Focusable nodes is empty")
            }
            return false
        }

        val index = indexOfLinearFocusAnchor(nodes, elementId)

        if (index == -1) {
            if (COMPOSE_A11Y_HOTPATH_TRACE) {
                kLog.w("ComposeA11y:", "findNext: Failed to locate anchor id=$elementId in nodes(size=${nodes.size})")
            }
            sortedNodesPool = null
            return false
        }

        val forwardConst = platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_FORWARD.toInt()
        val backwardConst = platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_BACKWARD.toInt()
        val rightConst = platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_RIGHT.toInt()
        val leftConst = platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_LEFT.toInt()

        // Match ArkUI NDK direction enum: 16=Forward, 32=Backward. 
        // Also handle logical mapping for LEFT/RIGHT swipes if reported as direction.
        val isForward = when (direction.toInt()) {
            forwardConst -> true
            backwardConst -> false
            rightConst -> true // Mapping spatial RIGHT to linear FORWARD
            leftConst -> false // Mapping spatial LEFT to linear BACKWARD
            1 -> true  // Fallback for legacy "1" as Next
            2 -> false // Fallback for legacy "2" as Previous
            else -> true
        }

        val nextIndex = if (isForward) {
            if (COMPOSE_A11Y_HOTPATH_TRACE) {
                kLog.d("ComposeA11y:", "findNext FORWARD from=$elementId fullSequence=${nodes.map { it.semanticsNode.id }}")
            }
            index + 1
        } else {
            if (COMPOSE_A11Y_HOTPATH_TRACE) {
                kLog.d("ComposeA11y:", "findNext BACKWARD from=$elementId fullSequence=${nodes.map { it.semanticsNode.id }}")
            }
            index - 1
        }

        if (COMPOSE_A11Y_HOTPATH_TRACE) {
            kLog.d("ComposeA11y:", "findNext result: id=$elementId index=$index direction=$direction nextIndex=$nextIndex total=${nodes.size}")
        }

        if (nextIndex >= 0 && nextIndex < nodes.size) {
            val nextNode = nodes[nextIndex]
            val nextId = nextNode.semanticsNode.id
            // Cross ExportTree bindId: yield to OHOS unified traversal instead of skipping native subtree.
            if (shouldHandoffForBoundExportTree(elementId, nextId)) {
                if (COMPOSE_A11Y_HOTPATH_TRACE) {
                    kLog.d(
                        "ComposeA11y:",
                        "findNext ExportTree handoff from=$elementId nextCmp=$nextId dir=$direction",
                    )
                }
                sortedNodesPool = null
                return false
            }
            // 在读屏真正 GAIN 下一项之前先按「下一项」几何 ScrollBy，减轻 Lazy 未 placed / 绿框滞后（依赖 Kit 先 findNext 再 execute）。
            if (COMPOSE_A11Y_HOTPATH_TRACE) {
                kLog.d("ComposeA11y:", "findNext: triggering prefetch for nextId=$nextId before returning")
            }
            tryPrefetchEnsureVisibleForLinearNeighbor(nextId)
            // 避免仍走 [_allSemanticsNodes] 命中滚动前的快照；直接按 id 重查几何供 createNodeInfo。
            val freshWrapper =
                semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(nextId, allowUnplaced = true) ?: nextNode
            return createNodeInfo(nextId, info, freshWrapper)
        }

        // ============================================================================
        // BOUNDARY HANDOFF: Focus is trying to leave the Compose tree
        // ============================================================================
        // In the sandwich architecture (XComponent + NodeContainer), when focus reaches
        // the edge of the Compose tree, we need to signal ArkUI to transfer focus to
        // sibling views in the parent NodeContainer.
        //
        // Mechanism:
        // 1. XComponent is registered as an accessibility child tree via 
        //    JsThirdProviderInteractionOperation (see accessibility_child_tree_analysis.md)
        // 2. Compose root's parentId = HOST_VIEW_PARENT_ID (-2100000) tells ArkUI 
        //    that our parent is the host view
        // 3. When findNext returns false, ArkUI should look for siblings of XComponent
        // 4. We send PAGE_CONTENT_UPDATE with requestFocusId=-1 as an additional hint
        //
        // Expected behavior:
        // - ArkUI receives findNext=false + PAGE_CONTENT_UPDATE event
        // - ArkUI looks for the next focusable sibling of XComponent in NodeContainer
        // - Focus transfers to that sibling (e.g., a Button on the right side)
        // ============================================================================
        
        val rootId = semanticsOwner.rootSemanticsNode.id
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d(
                "ComposeA11y:",
                "BOUNDARY_HANDOFF: direction=$direction from elementId=$elementId. " +
                    "RootId=$rootId, HostParentId=$HOST_VIEW_PARENT_ID. " +
                    "Sending PAGE_CONTENT_UPDATE with requestFocusId=-1 to trigger sibling focus search.",
            )
        }
        
        // Send the boundary signal
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "BOUNDARY_HANDOFF: clearing internal focus id=$accessibilityFocusedId to allow host handoff.")
        }
        clearFocusedFocusAccessibilityNode()
        // P0 FIX: Do NOT send requestFocusId = -1 here. 
        // Returning 'false' is already the standard signal for ArkUI to find the next sibling.
        // Sending -1 forces a global reset to the "Back" button, breaking sandwich navigation.
        sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE)
        
        // Return false to indicate no more focusable nodes within Compose tree
        // This is the key signal for ArkUI to try its own focus navigation logic
        return false
    }

    private fun findNearestNodeInDirection(
        currentNode: SemanticsNodeWithAdjustedBounds,
        allNodes: List<SemanticsNodeWithAdjustedBounds>,
        direction: ArkUI_AccessibilityFocusMoveDirection,
    ): SemanticsNodeWithAdjustedBounds? {
        val currentRect = currentNode.adjustedBounds
        val currentCenterX = currentRect.left + currentRect.width / 2
        val currentCenterY = currentRect.top + currentRect.height / 2
        // Horizontal spatial nav: map LEFT/RIGHT to layout start/end so RTL matches Compose reading order.
        val isRtl = currentNode.semanticsNode.layoutNode.layoutDirection == LayoutDirection.Rtl
        var bestNode: SemanticsNodeWithAdjustedBounds? = null
        var minDistance = Float.MAX_VALUE
        for (node in allNodes) {
            if (node.semanticsNode.id == currentNode.semanticsNode.id) continue
            val nodeRect = node.adjustedBounds
            val nodeCenterX = nodeRect.left + nodeRect.width / 2
            val nodeCenterY = nodeRect.top + nodeRect.height / 2
            val isCorrectDirection = when (direction) {
                ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_UP -> nodeCenterY < currentCenterY
                ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_DOWN -> nodeCenterY > currentCenterY
                ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_LEFT ->
                    if (isRtl) nodeCenterX > currentCenterX else nodeCenterX < currentCenterX
                ARKUI_ACCESSIBILITY_NATIVE_DIRECTION_RIGHT ->
                    if (isRtl) nodeCenterX < currentCenterX else nodeCenterX > currentCenterX
                else -> false
            }
            if (isCorrectDirection) {
                val dx = nodeCenterX - currentCenterX
                val dy = nodeCenterY - currentCenterY
                val distance = dx * dx + dy * dy
                if (distance < minDistance) {
                    minDistance = distance
                    bestNode = node
                }
            }
        }
        return bestNode
    }

    fun getAccessibilityNodeCursorPosition(elementId: Int, requestId: Int): Int {
        if (!accessibilityEnabled) return -1
        val node = getSemanticsNode(elementId) ?: return -1
        val selection = node.semanticsNode.unmergedConfig.getOrNull(SemanticsProperties.TextSelectionRange)
        return selection?.start ?: -1
    }

    fun executeAccessibilityAction(
        elementId: Int,
        action: ArkUI_Accessibility_ActionType,
        actionArguments: ArkUIAccessibilityActionArguments,
        requestId: Int
    ): Boolean {
        if (!accessibilityEnabled) return false
        if (COMPOSE_A11Y_HOTPATH_TRACE) {
            kLog.d("ComposeA11y:", "executeAction id=$elementId action=$action req=$requestId")
        }

        // Relaxed Navigation Protection: If node exists, allow the focus transition
        if (isNavigationPending && action == ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_GAIN_ACCESSIBILITY_FOCUS) {
            if (getSemanticsNode(elementId) == null) {
                logFocusTargetResolution("executeAction_GAIN_FOCUS_rejected_nav_pending", elementId)
                if (COMPOSE_A11Y_HOTPATH_TRACE) {
                    kLog.d("ComposeA11y:", "executeAction REJECTED: Targeting stone-dead node $elementId during navigation pending window")
                }
                return false
            }
        }

        return try {
            val node =
                getSemanticsNode(elementId) ?: run {
                    if (action == ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_GAIN_ACCESSIBILITY_FOCUS) {
                        logFocusTargetResolution("executeAction_node_missing", elementId)
                    }
                    return false
                }
            val config = node.semanticsNode.config
            val unmergedConfig = node.semanticsNode.unmergedConfig
            val onClickAction = config.getOrNull(SemanticsActions.OnClick) ?: unmergedConfig.getOrNull(SemanticsActions.OnClick)
            val onLongClickAction = config.getOrNull(SemanticsActions.OnLongClick) ?: unmergedConfig.getOrNull(SemanticsActions.OnLongClick)
            val expandAction = config.getOrNull(SemanticsActions.Expand) ?: unmergedConfig.getOrNull(SemanticsActions.Expand)
            val collapseAction = config.getOrNull(SemanticsActions.Collapse) ?: unmergedConfig.getOrNull(SemanticsActions.Collapse)
            val dismissAction = config.getOrNull(SemanticsActions.Dismiss) ?: unmergedConfig.getOrNull(SemanticsActions.Dismiss)
            val scrollByAction = config.getOrNull(SemanticsActions.ScrollBy) ?: unmergedConfig.getOrNull(SemanticsActions.ScrollBy)
            val pageDownAction = config.getOrNull(SemanticsActions.PageDown) ?: unmergedConfig.getOrNull(SemanticsActions.PageDown)
            val pageUpAction = config.getOrNull(SemanticsActions.PageUp) ?: unmergedConfig.getOrNull(SemanticsActions.PageUp)
            val setProgressAction = config.getOrNull(SemanticsActions.SetProgress) ?: unmergedConfig.getOrNull(SemanticsActions.SetProgress)
            val copyTextAction = config.getOrNull(SemanticsActions.CopyText) ?: unmergedConfig.getOrNull(SemanticsActions.CopyText)
            val cutTextAction = config.getOrNull(SemanticsActions.CutText) ?: unmergedConfig.getOrNull(SemanticsActions.CutText)
            val pasteTextAction = config.getOrNull(SemanticsActions.PasteText) ?: unmergedConfig.getOrNull(SemanticsActions.PasteText)
            val setTextAction = config.getOrNull(SemanticsActions.SetText) ?: unmergedConfig.getOrNull(SemanticsActions.SetText)
            val setSelectionAction = config.getOrNull(SemanticsActions.SetSelection) ?: unmergedConfig.getOrNull(SemanticsActions.SetSelection)
            val rangeInfo = config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) ?: unmergedConfig.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
            val customActions = config.getOrNull<List<CustomAccessibilityAction>>(SemanticsActions.CustomActions) ?: unmergedConfig.getOrNull<List<CustomAccessibilityAction>>(SemanticsActions.CustomActions)
            val actionId = action.toInt()
            if (actionId >= 100 && customActions != null) {
                val index = actionId - 100
                return if (index in customActions.indices) {
                    customActions[index].action?.invoke() ?: false
                } else {
                    false
                }
            }

            val result = when (action) {
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CLICK -> {
                    val guardedClickTargetId = maybeOverrideClickTargetAfterOverlayDismiss(elementId)
                    if (guardedClickTargetId != elementId) {
                        return executeAccessibilityAction(guardedClickTargetId, action, actionArguments, requestId)
                    }
                    lastExplicitUserActionTargetId = elementId
                    lastExplicitUserActionAtMs = nowMs
                    val success = when {
                        onClickAction != null -> onClickAction.action?.invoke() ?: false
                        dismissAction != null -> executeDismissAction(elementId)
                        expandAction != null -> executeExpandCollapseAction(elementId, isExpand = true)
                        collapseAction != null -> executeExpandCollapseAction(elementId, isExpand = false)
                        else -> false
                    }
                    if (success) {
                        applyUserActionFocusProtection(elementId)
                        // Switch/Checkbox 等会触发语义重算 + 根级 PAGE_CONTENT；若不带 requestFocusId，ArkUI 常把焦点挪到 DFS 靠前的 TopBar「返回」。
                        val role = config.getOrNull(SemanticsProperties.Role) ?: unmergedConfig.getOrNull(SemanticsProperties.Role)
                        val isToggleLike =
                            config.contains(SemanticsProperties.ToggleableState) ||
                                unmergedConfig.contains(SemanticsProperties.ToggleableState) ||
                                config.contains(SemanticsProperties.Selected) ||
                                unmergedConfig.contains(SemanticsProperties.Selected) ||
                                role == Role.Checkbox || role == Role.Switch || role == Role.RadioButton

                        if (isToggleLike) {
                            // 延时上报 CLICKED，等待语义树更新完成。否则 ArkUI 会在收到 CLICKED 后马上 mode=8 查树，读到旧状态导致播报反了。
                            pendingClickedElementIds.add(elementId)
                            coroutineScope.launch {
                                delay(A11Y_TIME_TINY_MS)
                                if (pendingClickedElementIds.remove(elementId)) {
                                    sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_CLICKED)
                                }
                            }
                        } else {
                            sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_CLICKED)
                        }
                    }
                    success
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_LONG_CLICK -> {
                    lastExplicitUserActionTargetId = elementId
                    lastExplicitUserActionAtMs = nowMs
                    val success = onLongClickAction?.action?.invoke() ?: false
                    if (success) {
                        applyUserActionFocusProtection(elementId)
                        sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_LONG_CLICKED)
                    }
                    success
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_GAIN_ACCESSIBILITY_FOCUS -> {
                    // P0: 拒绝不可见节点。必须用 live 裁剪矩形：缓存 adjusted 可能仍非空而 win 已 0×0
                    //（例如 CLEAR 可见 Tab 后 GAIN 到屏外 Lazy 项 → 朗读与绿框错位）。
                    val liveClipped = node.semanticsNode.toSemanticsNodeWithAdjustedBounds().adjustedBounds
                    if (liveClipped.width <= 0f || liveClipped.height <= 0f) {
                        kLog.w(
                            "ComposeA11y:",
                            "executeAction GAIN_FOCUS rejected: Node $elementId not visible " +
                                "liveClipped=$liveClipped cachedAdj=${node.adjustedBounds} " +
                                "win=${node.semanticsNode.boundsInWindow.roundToIntRect()}",
                        )
                        return false
                    }

                    // 通用焦点锁：旋转恢复窗口内阻断系统对非目标节点的 GAIN 请求。
                    val nowLock = nowMs
                    if (focusLockTargetId > 0 &&
                        nowLock < focusLockUntilMs &&
                        elementId != focusLockTargetId
                    ) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w("ComposeA11y:", "executeAction GAIN_FOCUS blocked by focusLock: " +
                                "elementId=$elementId != lockTarget=$focusLockTargetId remainMs=${focusLockUntilMs - nowLock}")
                        }
                        return false
                    }

                    val explicitActionFreshForGain =
                        lastExplicitUserActionTargetId > 0 &&
                            (nowMs) - lastExplicitUserActionAtMs <=
                            COMPOSE_A11Y_GAIN_FOCUS_EXPLICIT_ACTION_BYPASS_WINDOW_MS &&
                            lastExplicitUserActionTargetId == elementId
                    // 一次性 CLEAR 令牌：仅拦截“同 id 立刻回灌”的第一跳，不用时间窗口。
                    if (lastHostClearActionElementId > 0 && elementId != lastHostClearActionElementId) {
                        lastHostClearActionElementId = -1
                    }
                    val nowDupHostGainMs = nowMs
                    if (!explicitActionFreshForGain &&
                        elementId > 0 &&
                        elementId == hostExecutedGainBroadcastDedup.virtualId &&
                        hostExecutedGainBroadcastDedup.hasTimestampAnchor() &&
                        nowDupHostGainMs - hostExecutedGainBroadcastDedup.atMs <
                        COMPOSE_A11Y_SUPPRESS_HOST_DUPLICATE_GAIN_SAME_REQUESTED_ID_MS &&
                        (
                            accessibilityFocusedId == -1 ||
                                accessibilityFocusedId == elementId
                        ) &&
                        lastHostClearActionElementId != elementId
                    ) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w(
                                "ComposeA11y:",
                                "suppress duplicate host GAIN id=$elementId " +
                                    "dtMsSinceLastExecutedBroadcast=${nowDupHostGainMs - hostExecutedGainBroadcastDedup.atMs} " +
                                    "clearToken=$lastHostClearActionElementId",
                            )
                        }
                        if (COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED) {
                            hostStaleRegainSuppressedIdsThisRefresh.add(elementId)
                        }
                        return true
                    }
                    val nowReplayGuardMs = nowMs
                    if (!explicitActionFreshForGain &&
                        elementId > 0 &&
                        elementId == staleRegainReplayGuard.virtualId &&
                        staleRegainReplayGuard.hasTimestampAnchor() &&
                        nowReplayGuardMs - staleRegainReplayGuard.atMs <
                        COMPOSE_A11Y_SUPPRESS_HOST_GAIN_REPLAY_MS_AFTER_STALE_SUPPRESS &&
                        (
                            accessibilityFocusedId == -1 ||
                                accessibilityFocusedId == elementId
                        ) &&
                        lastHostClearActionElementId != elementId
                    ) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w(
                                "ComposeA11y:",
                                "suppress host GAIN replay storm id=$elementId " +
                                    "dtMsSinceStaleSuppress=${nowReplayGuardMs - staleRegainReplayGuard.atMs} " +
                                    "clearToken=$lastHostClearActionElementId",
                            )
                        }
                        if (COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED) {
                            hostStaleRegainSuppressedIdsThisRefresh.add(elementId)
                        }
                        return true
                    }
                    val suppressStaleRegainAfterClear =
                        COMPOSE_A11Y_SUPPRESS_STALE_REGAIN_AFTER_HOST_CLEAR &&
                            elementId > 0 &&
                            accessibilityFocusedId == -1 &&
                            lastHostClearActionElementId == elementId &&
                            !explicitActionFreshForGain
                    if (suppressStaleRegainAfterClear) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w(
                                "ComposeA11y:",
                                "suppress stale regain after clear id=$elementId token=one-shot",
                            )
                        }
                        if (COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED) {
                            hostStaleRegainSuppressedIdsThisRefresh.add(elementId)
                        }
                        // 仅当本轮 CLEAR 曾清掉「当前焦点」时记锚：避免无真落焦的 stale（1.log ~366）挡住稍后第一次真 GAIN（~607）。
                        if (lastClearedFocusedIdForSequentialTraversal == elementId) {
                            staleRegainReplayGuard.record(
                                elementId,
                                nowMs,
                            )
                        }
                        lastHostClearActionElementId = -1
                        return true
                    }
                    logUnexpectedGainFallbackAfterClear(elementId)
                    val pageShowGuardedRequestedElementId = maybeOverrideGainFocusTargetAfterPageShowRefresh(elementId)
                    val guardedRequestedElementId = maybeOverrideGainFocusTargetAfterOverlayDismiss(pageShowGuardedRequestedElementId)
                    var effectiveElementId = maybeOverrideGainFocusTargetAfterClear(guardedRequestedElementId)
                    
                    // P0 FIX: During active typing or layout churn, if the system tries to GAIN focus 
                    // on a "Reset Target" (like the Back button in the header) while we already have 
                    // a stable TextField focused, FORCE the focus to stay on the current TextField.
                    // However, if the target is another content node (likely user swipe), ALLOW it.
                    val now = nowMs
                    if (now - lastLayoutActivityTimeMs < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS &&
                        accessibilityFocusedId > 0 && 
                        effectiveElementId != accessibilityFocusedId
                    ) {
                        val currentNode = getSemanticsNode(accessibilityFocusedId)
                        val isCurrentInput = currentNode?.semanticsNode?.unmergedConfig?.contains(SemanticsActions.SetText) == true ||
                                            currentNode?.semanticsNode?.unmergedConfig?.getOrNull(SemanticsProperties.Focused) == true

                        if (isCurrentInput) {
                            val nodes = linearFocusableNodesForNavigation()
                            val currentIndex = indexOfLinearFocusAnchor(nodes, accessibilityFocusedId)
                            val targetIndex = indexOfLinearFocusAnchor(nodes, effectiveElementId)
                            
                            // Heuristic: If target is at the very beginning of the navigation sequence (index 0 or 1, 
                            // typically the Back button or Title) and it's NOT a sequential move from a neighbor,
                            // it's almost certainly a system-initiated focus reset.
                            val isTargetInHeaderSequence = targetIndex >= 0 && targetIndex < 2
                            val isSignificantJump = abs(targetIndex - currentIndex) > 1

                            if (isTargetInHeaderSequence && isSignificantJump) {
                                effectiveElementId = accessibilityFocusedId
                            }
                        }
                    }
                    if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                        val nowMs = nowMs
                        val deltaClear = if (lastClearedFocusedAtMs > 0L) nowMs - lastClearedFocusedAtMs else -1L
                        kLog.w(
                            "ComposeA11y:",
                            "gainTrace requested=$elementId effective=$effectiveElementId currentFocus=$accessibilityFocusedId " +
                                "afterClear(id=$lastClearedFocusedIdForSequentialTraversal,dtMs=$deltaClear) " +
                                "afterAuxClear(id=$lastAuxiliaryClearedIdForSequentialTraversal," +
                                "dtMs=${if (lastAuxiliaryClearedAtMs > 0L) nowMs - lastAuxiliaryClearedAtMs else -1L})",
                        )
                    }
                    if (accessibilityFocusedId != effectiveElementId) {
                        cancelNavigationLandingProtection("GAIN_ACCESSIBILITY_FOCUS id=$effectiveElementId")
                        needsInitialFocus = false
                        val oldId = accessibilityFocusedId
                        markInternalAccessibilityFocusAssigned()
                        accessibilityFocusedId = effectiveElementId
                        if (pendingPageShowAwaitingAutoFocusSeed &&
                            !explicitActionFreshForGain &&
                            oldId == -1 &&
                            effectiveElementId > 0
                        ) {
                            pendingPageShowAutoFocusedIdForClearSuppress = effectiveElementId
                            pendingPageShowAwaitingAutoFocusSeed = false
                            if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                                kLog.w(
                                    "ComposeA11y:",
                                    "pageShow auto-focus seed id=$effectiveElementId (suppress next passive CLEAR)",
                                )
                            }
                        }
                        if (oldId != -1) sendEvent(oldId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
                        if (effectiveElementId != elementId) {
                            // Re-anchor host traversal context to the overridden internal node.
                            // Avoid emitting extra CLEAR for requested outer id: it can reinforce host's outer chain.
                            sendEvent(
                                effectiveElementId,
                                ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
                                requestFocusId = effectiveElementId
                            )
                        }
                        // 先通知 FOCUSED，再在 maybeEnsureVisibleAfterGainAccessibilityFocus 中执行落焦后补滚，
                        // 避免「预滚动发生在下一次落焦准备阶段」导致焦点框仍按旧坐标落下。
                        sendEvent(effectiveElementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                        recordHostExecutedGainBroadcastDedupAnchor(elementId)
                        maybeAnnounceForOverriddenGain(elementId, effectiveElementId)
                        if (COMPOSE_A11Y_GAIN_FOCUSED_BOUNDS_REFRESH && !isNavigationPending) {
                            sendFocusNodeUpdateForAccessibilityBounds(effectiveElementId)
                        }
                        maybeEnsureVisibleAfterGainAccessibilityFocus(effectiveElementId)
                    } else {
                        val nowMsReanchor = nowMs
                        val suppressRedundantHostReanchor =
                            shouldSuppressRedundantHostReanchorAfterOverlayRestore(
                                requestedElementId = elementId,
                                effectiveElementId = effectiveElementId,
                                nowMs = nowMsReanchor,
                            )
                        val throttleMismatchPageContent =
                            effectiveElementId != elementId &&
                                lastOverlayDismissPageContentReanchorSentAtMs > 0L &&
                                nowMsReanchor >= lastOverlayDismissPageContentReanchorSentAtMs &&
                                nowMsReanchor - lastOverlayDismissPageContentReanchorSentAtMs <=
                                COMPOSE_A11Y_OVERLAY_RESTORE_REANCHOR_MIN_INTERVAL_MS
                        if (effectiveElementId != elementId && !suppressRedundantHostReanchor) {
                            if (!throttleMismatchPageContent) {
                                sendEvent(
                                    effectiveElementId,
                                    ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
                                    requestFocusId = effectiveElementId
                                )
                                lastOverlayDismissPageContentReanchorSentAtMs = nowMsReanchor
                            } else if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                                kLog.w(
                                    "ComposeA11y:",
                                    "overlayRestore throttle host PAGE_CONTENT only " +
                                        "requested=$elementId effective=$effectiveElementId " +
                                        "dtMsSinceRestore=${nowMsReanchor - lastOverlayDismissRestoredAtMs} " +
                                        "dtMsSinceLast2048=" +
                                        "${nowMsReanchor - lastOverlayDismissPageContentReanchorSentAtMs}",
                                )
                            }
                            // 轻量对齐：节流 2048 时仍发，避免宿主 traversal/朗读停在 requested(Back) 而 CLICK 走纠偏锚点。
                            sendEvent(effectiveElementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                            recordHostExecutedGainBroadcastDedupAnchor(elementId)
                            sendEvent(effectiveElementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
                            if (throttleMismatchPageContent) {
                                maybeAnnounceForOverriddenGain(elementId, effectiveElementId)
                            }
                        } else if (effectiveElementId != elementId &&
                            suppressRedundantHostReanchor &&
                            COMPOSE_A11Y_TRACE_FOCUS_RESTORE
                        ) {
                            kLog.w(
                                "ComposeA11y:",
                                "overlayRestore suppress host re-anchor " +
                                    "requested=$elementId effective=$effectiveElementId " +
                                    "reason=redundant " +
                                    "dtMsSinceRestore=${nowMsReanchor - lastOverlayDismissRestoredAtMs} " +
                                    "dtMsSinceLast2048=" +
                                    "${if (lastOverlayDismissPageContentReanchorSentAtMs > 0L) nowMsReanchor - lastOverlayDismissPageContentReanchorSentAtMs else -1L}",
                            )
                        }
                        maybeEnsureVisibleAfterGainAccessibilityFocus(effectiveElementId)
                    }
                    lastClearedFocusedIdForSequentialTraversal = -1
                    true
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CLEAR_ACCESSIBILITY_FOCUS -> {
                    val clearNowMs = nowMs
                    val explicitActionFreshForClear =
                        lastExplicitUserActionTargetId > 0 &&
                            clearNowMs - lastExplicitUserActionAtMs <=
                            COMPOSE_A11Y_GAIN_FOCUS_EXPLICIT_ACTION_BYPASS_WINDOW_MS &&
                            lastExplicitUserActionTargetId == elementId
                    if (COMPOSE_A11Y_SUPPRESS_PASSIVE_CLEAR_AFTER_PAGE_SHOW_AUTO_FOCUS &&
                        !explicitActionFreshForClear &&
                        elementId > 0 &&
                        pendingPageShowAutoFocusedIdForClearSuppress == elementId &&
                        accessibilityFocusedId == elementId
                    ) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w(
                                "ComposeA11y:",
                                "suppress passive CLEAR after pageShow auto-focus id=$elementId " +
                                    "(seedId=$pendingPageShowAutoFocusedIdForClearSuppress)",
                            )
                        }
                        pendingPageShowAutoFocusedIdForClearSuppress = -1
                        pendingPageShowAwaitingAutoFocusSeed = false
                        return true
                    }

                    // focusLock 双向守卫：旋转恢复窗口内，若系统对锁目标节点发起 CLEAR，假装成功但不实际清焦。
                    // 配合 GAIN(10) 的阻断，形成完整的"双向锁"，确保焦点始终钉在目标节点上直到窗口自动到期。
                    val nowClearLock = clearNowMs
                    if (focusLockTargetId > 0 &&
                        nowClearLock < focusLockUntilMs &&
                        elementId == focusLockTargetId
                    ) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w("ComposeA11y:", "executeAction CLEAR_FOCUS suppressed by focusLock: " +
                                "elementId=$elementId == lockTarget=$focusLockTargetId remainMs=${focusLockUntilMs - nowClearLock}")
                        }
                        return true // 假装 CLEAR 成功，但不实际清零 accessibilityFocusedId
                    }

                    lastHostClearActionElementId = elementId
                    lastAuxiliaryClearedIdForSequentialTraversal = elementId
                    lastAuxiliaryClearedAtMs = clearNowMs

                    val isLikelyLayoutTransient = clearNowMs - lastLayoutActivityTimeMs < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS
                    
                    if (isLikelyLayoutTransient && accessibilityFocusedId == elementId) {
                        return true // Pretend we did it, but keep the focus
                    }

                    // 1.log：GAIN(新) 后常跟 CLEAR(64)，且 cleared id 多为「邻项」而非当前 accessibilityFocusedId，须在 != 时也预滚。
                    if (COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_LINEAR_NEIGHBOR &&
                        COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS &&
                        !isNavigationPending
                    ) {
                        if (accessibilityFocusedId == elementId) {
                            prefetchLinearNeighborsBidirectionalOnClear(elementId)
                        } else {
                            maybePrefetchOnAuxiliaryClearBeforeGain(accessibilityFocusedId, elementId)
                        }
                    }
                    if (accessibilityFocusedId == elementId) {
                        cancelNavigationLandingProtection("CLEAR_ACCESSIBILITY_FOCUS id=$elementId")
                        lastClearedFocusedIdForSequentialTraversal = elementId
                        lastClearedFocusedAtMs = clearNowMs
                        if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                            kLog.w("ComposeA11y:", "clearTrace id=$elementId")
                        }
                        // 不在此清 post-clear 闩锁：宿主对 title 连发 CLEAR 时若每轮都清闩，每轮 GAIN 又会放行一次 FOCUSED。
                        if (COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY) {
                            pendingAllowOneFocusedAfterHostClearVirtualId = elementId
                        }
                        accessibilityFocusedId = -1
                        sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
                    } else if (
                        COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY &&
                        accessibilityFocusedId == -1 &&
                        elementId > 0
                    ) {
                        // 内部已无当前焦（如 stale GAIN 已吞），宿主仍对同一 split 清焦：补置 pending，
                        // 与 [shouldSuppressCoalescedRepeatFocused] / 节流 bypass 对齐，避免连发 FOCUSED 仍被当成全新。
                        pendingAllowOneFocusedAfterHostClearVirtualId = elementId
                    }
                    true
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_FORWARD -> {
                    // Slider：ArkUI 无独立 SET_PROGRESS，仅 SCROLL_*；须与 populate 中 setScrollable+range 一致，读屏才会单指竖滑调值。
                    if (rangeInfo != null && setProgressAction != null && rangeInfo !== ProgressBarRangeInfo.Indeterminate) {
                        return executeSetProgressAction(elementId, actionArguments, forward = true)
                    }

                    val isHorizontal = config.contains(SemanticsProperties.HorizontalScrollAxisRange) ||
                        unmergedConfig.contains(SemanticsProperties.HorizontalScrollAxisRange)
                    val vRange = config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: unmergedConfig.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                    val hRange = config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) ?: unmergedConfig.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
                    val canScrollFwd = (vRange != null && vRange.value() < vRange.maxValue()) || (hRange != null && hRange.value() < hRange.maxValue())

                    // Otherwise treat as scrollable
                    var success = if (scrollByAction != null && canScrollFwd) {
                        if (isHorizontal) {
                            // SemanticsActions.ScrollBy expects logical delta (positive = towards end).
                            // Compose scrollables are already RTL-aware, so FORWARD is always positive.
                            scrollByAction.action?.invoke(SCROLL_AMOUNT_DP, 0f) ?: false
                        } else {
                            scrollByAction.action?.invoke(0f, SCROLL_AMOUNT_DP) ?: false
                        }
                    } else if (pageDownAction != null) {
                        pageDownAction.action?.invoke() ?: false
                    } else {
                        false
                    }

                    if (success) {
                        applyUserActionFocusProtection(elementId, updateFocusedId = false)
                        sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SCROLLED)
                    } else if (!isHorizontal && tryMoveEditableCursorOnVerticalScroll(elementId, forward = true)) {
                        success = true
                    }
                    if (!success) {
                        logScrollActionFailure(
                            elementId = elementId,
                            forward = true,
                            hasScrollBy = scrollByAction != null,
                            hasPage = pageDownAction != null,
                            canScroll = canScrollFwd,
                            isHorizontal = isHorizontal,
                            vRange = vRange,
                            hRange = hRange,
                        )
                    }
                    success
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_BACKWARD -> {
                    if (rangeInfo != null && setProgressAction != null && rangeInfo !== ProgressBarRangeInfo.Indeterminate) {
                        return executeSetProgressAction(elementId, actionArguments, forward = false)
                    }

                    val isHorizontal = config.contains(SemanticsProperties.HorizontalScrollAxisRange) ||
                        unmergedConfig.contains(SemanticsProperties.HorizontalScrollAxisRange)

                    val vRange = config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: unmergedConfig.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                    val hRange = config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) ?: unmergedConfig.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
                    val canScrollBwd = (vRange != null && vRange.value() > 0f) || (hRange != null && hRange.value() > 0f)

                    // Otherwise treat as scrollable
                    var success = if (scrollByAction != null && canScrollBwd) {
                        if (isHorizontal) {
                            // SemanticsActions.ScrollBy expects logical delta (positive = towards end).
                            // Compose scrollables are already RTL-aware, so BACKWARD is always negative.
                            scrollByAction.action?.invoke(-SCROLL_AMOUNT_DP, 0f) ?: false
                        } else {
                            scrollByAction.action?.invoke(0f, -SCROLL_AMOUNT_DP) ?: false
                        }
                    } else if (pageUpAction != null) {
                        pageUpAction.action?.invoke() ?: false
                    } else {
                        false
                    }

                    if (success) {
                        applyUserActionFocusProtection(elementId, updateFocusedId = false)
                        sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SCROLLED)
                    } else if (!isHorizontal && tryMoveEditableCursorOnVerticalScroll(elementId, forward = false)) {
                        success = true
                    }
                    if (!success) {
                        logScrollActionFailure(
                            elementId = elementId,
                            forward = false,
                            hasScrollBy = scrollByAction != null,
                            hasPage = pageUpAction != null,
                            canScroll = canScrollBwd,
                            isHorizontal = isHorizontal,
                            vRange = vRange,
                            hRange = hRange,
                        )
                    }
                    success
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_COPY -> copyTextAction?.action?.invoke() ?: false
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CUT -> cutTextAction?.action?.invoke() ?: false
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_PASTE -> pasteTextAction?.action?.invoke() ?: false
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SET_TEXT -> {
                    lastLayoutActivityTimeMs = nowMs
                    val text = actionArguments.getText() ?: return false
                    val success = setTextAction?.action?.invoke(androidx.compose.ui.text.AnnotatedString(text)) ?: false
                    if (success) sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE)
                    success
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SELECT_TEXT -> {
                    if (setSelectionAction == null) {
                        false
                    } else {
                        val hasEditable =
                            config.getOrNull(SemanticsProperties.EditableText) != null ||
                                unmergedConfig.getOrNull(SemanticsProperties.EditableText) != null
                        val start = accessibilityArgInt(actionArguments, "selectTextBegin", "selectTextStart")
                        val end = accessibilityArgInt(
                            actionArguments,
                            "selectTextEnd",
                            "TextEnd",
                            "textEnd",
                        )
                        val inForward = accessibilityArgBool(
                            actionArguments,
                            "selectTextInForward",
                            "selectTextInForWard",
                            "TextInForward",
                            "textInForward",
                        )
                        when {
                            start != null && end != null -> {
                                val success =
                                    setSelectionAction.action?.invoke(start, end, inForward ?: true) ?: false
                                if (success) sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE)
                                success
                            }
                            start != null && end == null -> {
                                val success =
                                    setSelectionAction.action?.invoke(start, start, inForward ?: true) ?: false
                                if (success) sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE)
                                success
                            }
                            hasEditable && start == null && end == null && inForward != null ->
                                tryMoveEditableCursorOnVerticalScroll(elementId, forward = inForward)
                            else -> false
                        }
                    }
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SET_CURSOR_POSITION -> {
                    if (setSelectionAction == null) return false
                    val cursor =
                        accessibilityArgInt(actionArguments, "cursorPosition", "offset") ?: return false
                    val success = setSelectionAction.action?.invoke(cursor, cursor, true) ?: false
                    if (success) sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE)
                    success
                }
                else -> false
            }
            result
        } catch (t: Throwable) {
            kLog.e("ComposeA11y:", "executeAccessibilityAction failed", t)
            false
        }
    }

    /** ArkUI / 文档里 action 参数 key 存在多种拼写，与系统读屏对齐解析。 */
    private fun accessibilityArgInt(
        arguments: ArkUIAccessibilityActionArguments,
        vararg keys: String,
    ): Int? {
        for (key in keys) {
            arguments[key]?.toIntOrNull()?.let { return it }
        }
        return null
    }

    private fun accessibilityArgBool(
        arguments: ArkUIAccessibilityActionArguments,
        vararg keys: String,
    ): Boolean? {
        for (key in keys) {
            when (arguments[key]?.trim()?.lowercase()) {
                "true", "1", "yes" -> return true
                "false", "0", "no" -> return false
            }
        }
        return null
    }

    /**
     * Host FindPrev 常在跨行时先对滚动祖先发 SCROLL_BACKWARD；失败则整次走焦中止（1.log：id=17 action=512）。
     * 常开 WARN 区分：无 ScrollBy / range 顶死 / invoke 返回 false。
     */
    private fun logScrollActionFailure(
        elementId: Int,
        forward: Boolean,
        hasScrollBy: Boolean,
        hasPage: Boolean,
        canScroll: Boolean,
        isHorizontal: Boolean,
        vRange: androidx.compose.ui.semantics.ScrollAxisRange?,
        hRange: androidx.compose.ui.semantics.ScrollAxisRange?,
    ) {
        val dir = if (forward) "FORWARD" else "BACKWARD"
        val v =
            if (vRange != null) {
                "v=${vRange.value()}/${vRange.maxValue()}"
            } else {
                "v=null"
            }
        val h =
            if (hRange != null) {
                "h=${hRange.value()}/${hRange.maxValue()}"
            } else {
                "h=null"
            }
        val reason =
            when {
                !hasScrollBy && !hasPage -> "no_ScrollBy_or_Page"
                !canScroll -> "range_blocks_dir"
                else -> "ScrollBy_or_Page_returned_false"
            }
        kLog.w(
            "ComposeA11y:",
            "scrollFail id=$elementId dir=$dir reason=$reason " +
                "hasScrollBy=$hasScrollBy hasPage=$hasPage canScroll=$canScroll " +
                "horizontal=$isHorizontal $v $h focus=$accessibilityFocusedId",
        )
    }

    /**
     * 重点保护：用户显式执行无障碍操作（点击、长滑、调值等）后，
     * 我们不仅要抑制根级 PAGE_CONTENT，还要显式记录一次“内部焦点赋值”，激活 STICKY_FOCUS_BOUNDS 保护。
     * 这样即使组件在操作后因为动画/重绘导致 bounds 瞬间变为 0x0，findNodeById 依然能向宿主返回缓存坐标，
     * 防止宿主因读不到坐标而将焦点回退到顶部「返回」。
     */
    private fun applyUserActionFocusProtection(targetId: Int, updateFocusedId: Boolean = true) {
        val now = nowMs
        lastLayoutActivityTimeMs = now
        temporarilySuppressRootPageContentUpdateUntilMs = now + COMPOSE_A11Y_ROOT_PAGE_CONTENT_COOLDOWN_MS
        lastCoalescedAccessibilityFocusedVirtualId = -1 // Reset redundancy tracker on user interaction
        if (updateFocusedId && targetId > 0) {
            accessibilityFocusedId = targetId
        }
        markInternalAccessibilityFocusAssigned()
        needsInitialFocus = false
    }

    /**
     * 读屏「上下滑动」常映射为 SCROLL_FORWARD/BACKWARD；TextField 无 ScrollBy，需用 SetSelection 按字符移动光标
     * （对齐 TalkBack 对编辑框的 traverse 体验，见 AndroidComposeViewAccessibilityDelegateCompat）。
     */
    private fun tryMoveEditableCursorOnVerticalScroll(elementId: Int, forward: Boolean): Boolean {
        if (!accessibilityEnabled) return false
        return try {
            val sn = getSemanticsNode(elementId) ?: return false
            val node = sn.semanticsNode
            if (!node.isEnabled) return false
            val cfg = node.config
            val unc = node.unmergedConfig
            val setSelection =
                cfg.getOrNull(SemanticsActions.SetSelection) ?: unc.getOrNull(SemanticsActions.SetSelection)
                    ?: return false
            val editable =
                cfg.getOrNull(SemanticsProperties.EditableText) ?: unc.getOrNull(SemanticsProperties.EditableText)
                    ?: return false
            val text = editable.text
            val len = text.length
            val range =
                cfg.getOrNull(SemanticsProperties.TextSelectionRange) ?: unc.getOrNull(SemanticsProperties.TextSelectionRange)
            val s = range?.start ?: 0
            val e = range?.end ?: 0
            val collapsed = s == e
            val newPos =
                if (forward) {
                    val from = if (collapsed) e else max(s, e)
                    val next = from + 1
                    if (next > len) return false
                    next
                } else {
                    val from = if (collapsed) s else min(s, e)
                    val next = from - 1
                    if (next < 0) return false
                    next
                }
            val ok = setSelection.action?.invoke(newPos, newPos, true) ?: false
            if (ok) {
                applyUserActionFocusProtection(elementId)
                sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE)
            }
            ok
        } catch (t: Throwable) {
            kLog.e("ComposeA11y:", "tryMoveEditableCursorOnVerticalScroll failed", t)
            false
        }
    }

    private fun executeExpandCollapseAction(
        elementId: Int,
        isExpand: Boolean
    ): Boolean {
        if (!accessibilityEnabled) return false
        return try {
            val node = getSemanticsNode(elementId) ?: return false
            val config = node.semanticsNode.config
            val unmergedConfig = node.semanticsNode.unmergedConfig
            val action = if (isExpand) {
                config.getOrNull(SemanticsActions.Expand) ?: unmergedConfig.getOrNull(SemanticsActions.Expand)
            } else {
                config.getOrNull(SemanticsActions.Collapse) ?: unmergedConfig.getOrNull(SemanticsActions.Collapse)
            }
            val success = action?.action?.invoke() ?: false
            if (success) {
                applyUserActionFocusProtection(elementId)
                sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE)
            }
            success
        } catch (t: Throwable) {
            kLog.e("ComposeA11y:", "executeExpandCollapseAction failed", t)
            false
        }
    }

    private fun executeDismissAction(elementId: Int): Boolean {
        if (!accessibilityEnabled) return false
        return try {
            val node = getSemanticsNode(elementId) ?: return false
            val config = node.semanticsNode.config
            val unmergedConfig = node.semanticsNode.unmergedConfig
            val success =
                (config.getOrNull(SemanticsActions.Dismiss) ?: unmergedConfig.getOrNull(SemanticsActions.Dismiss))
                    ?.action?.invoke() ?: false
            if (success) {
                applyUserActionFocusProtection(elementId)
                sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CLOSE)
            }
            success
        } catch (t: Throwable) {
            kLog.e("ComposeA11y:", "executeDismissAction failed", t)
            false
        }
    }

    private fun isAdjustableProgressSemantics(
        config: SemanticsConfiguration,
        unmergedConfig: SemanticsConfiguration,
    ): Boolean {
        val rangeInfo =
            config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                ?: unmergedConfig.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                ?: return false
        if (rangeInfo === ProgressBarRangeInfo.Indeterminate) return false
        return config.contains(SemanticsActions.SetProgress) ||
            unmergedConfig.contains(SemanticsActions.SetProgress)
    }

    /**
     * SetProgress 成功后由本节点同步发事件：API 24+ 用目标值覆盖 rangeInfo 发 TEXT_UPDATE（对齐原生 Slider
     * 无 accessibilityText 时仅 event:16 + rangeInfo →「百分之 N」）；API 23 及以下保持历史同步 TEXT_UPDATE。
     */
    private fun notifyAdjustableProgressChanged(elementId: Int, progressCurrent: Float) {
        if (COMPOSE_A11Y_HOTPATH_TRACE) {
            kLog.d(
                "ComposeA11y:",
                "adjustableProgressSync id=$elementId current=$progressCurrent api=$harmonyApiVersion",
            )
        }
        sendEvent(
            elementId,
            ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE,
            rangeInfoCurrentOverride =
                if (useApi24SliderRangeInfoPath) progressCurrent else null,
        )
    }

    private fun executeSetProgressAction(
        elementId: Int,
        actionArguments: ArkUIAccessibilityActionArguments,
        forward: Boolean,
    ): Boolean {
        if (!accessibilityEnabled) return false
        return try {
            val node = getSemanticsNode(elementId) ?: return false
            val config = node.semanticsNode.config
            val unmergedConfig = node.semanticsNode.unmergedConfig
            val rangeInfo =
                config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                    ?: unmergedConfig.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                    ?: return false
            if (rangeInfo === ProgressBarRangeInfo.Indeterminate) return false
            val setProgressAction =
                config.getOrNull(SemanticsActions.SetProgress)
                    ?: unmergedConfig.getOrNull(SemanticsActions.SetProgress)
                    ?: return false

            // Try to get progress value from arguments (若系统直接传目标值)
            val progressStr = actionArguments["progress"]
            if (progressStr != null) {
                val progress = progressStr.toDoubleOrNull() ?: return false
                val clampedProgress = progress.coerceIn(rangeInfo.range.start.toDouble(), rangeInfo.range.endInclusive.toDouble())
                val success = setProgressAction.action?.invoke(clampedProgress.toFloat()) ?: false
                if (success) {
                    applyUserActionFocusProtection(elementId)
                    notifyAdjustableProgressChanged(elementId, clampedProgress.toFloat())
                }
                return success
            }

            val max = rangeInfo.range.endInclusive.coerceAtLeast(rangeInfo.range.start)
            val min = rangeInfo.range.start.coerceAtMost(rangeInfo.range.endInclusive)
            val increment = if (rangeInfo.steps > 0) {
                (max - min) / (rangeInfo.steps + 1)
            } else {
                (max - min) / ACCESSIBILITY_SLIDER_STEPS_COUNT
            }
            val delta = if (forward) increment else -increment
            val newProgress = (rangeInfo.current + delta).coerceIn(min.toFloat(), max.toFloat())
            val success = setProgressAction.action?.invoke(newProgress) ?: false
            if (success) {
                applyUserActionFocusProtection(elementId)
                notifyAdjustableProgressChanged(elementId, newProgress)
            }
            success
        } catch (t: Throwable) {
            kLog.e("ComposeA11y:", "executeSetProgressAction failed", t)
            false
        }
    }

    /**
     * 同一 [accessibilityFocusedBroadcastCoalesceKey] 下对同 virtualId 的重复 [ACCESSIBILITY_FOCUSED] 抑制。
     * 与上次已成功发出的 FOCUSED（[lastCoalesced*]）同 id、同 [accessibilityFocusedBroadcastCoalesceKey] 时返回 true。
     * 若 [pendingAllowOneFocusedAfterHostClearVirtualId] 等于本次 id（宿主刚 CLEAR 当前焦点），消费 pending 并返回 false，
     * 避免仅按「与上次同 id」抑制时，把宿主新一轮 CLEAR 后仍需同步的首包 FOCUSED 误挡；无 pending 的重复 GAIN 仍被抑制。
     */
    private fun shouldSuppressCoalescedRepeatFocused(elementId: Int): Boolean {
        if (!COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY) return false
        if (elementId <= 0) return false
        if (elementId != lastCoalescedAccessibilityFocusedVirtualId) {
            return false
        }
        if (lastCoalescedAccessibilityFocusedBroadcastKey != accessibilityFocusedBroadcastCoalesceKey) return false
        if (elementId == pendingAllowOneFocusedAfterHostClearVirtualId) {
            pendingAllowOneFocusedAfterHostClearVirtualId = -1
            return false
        }
        return true
    }

    /**
     * 无副作用、不消费 [pendingAllowOneFocusedAfterHostClearVirtualId]。
     * 与 [shouldSuppressCoalescedRepeatFocused] 在「同 coalesce、同 id、且无 pending 放行」时等价，用于在仍须发
     * [PAGE_CONTENT_UPDATE] 时把 [requestFocusId] 置为 -1，避免宿主按 2048 的 requestFocus 再次对焦/朗读 title
     *（1.log：已 skip restore FOCUSED 后仍带 keepFocusId 发 root 2048）。
     */
    private fun isRedundantPageContentRequestFocusForCoalescedRestore(elementId: Int): Boolean {
        if (!COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY) return false
        if (elementId <= 0) return false
        if (elementId != lastCoalescedAccessibilityFocusedVirtualId) return false
        if (lastCoalescedAccessibilityFocusedBroadcastKey != accessibilityFocusedBroadcastCoalesceKey) return false
        if (elementId == pendingAllowOneFocusedAfterHostClearVirtualId) return false
        return true
    }

    private fun sendEvent(
        elementId: Int, 
        eventType: platform.arkui.ArkUI_AccessibilityEventType,
        requestFocusId: Int = -1,
        announceText: String? = null,
        bypassCooldown: Boolean = false,
        rangeInfoCurrentOverride: Float? = null,
    ) {
        if (!accessibilityEnabled) return
        if (eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE &&
            requestFocusId != -1 &&
            COMPOSE_A11Y_ENSURE_VISIBLE_DIAG
        ) {
            kLog.w(
                "ComposeA11y:",
                "pageContentTrace elementId=$elementId requestFocusId=$requestFocusId " +
                    "currentFocus=$accessibilityFocusedId navPending=$isNavigationPending",
            )
        }

        // NATIVE FOCUS LOCK: Suppress non-structural events (like FOCUS_NODE_UPDATE) when native has focus.
        if (isNativeFocusActive && !isStructuralAccessibilityBroadcast(eventType)) {
            // kLog.d("ComposeA11y:", "sendEvent Suppressed (Native Focus Active): type=$eventType id=$elementId")
            return
        }
        // 必须在 [shouldSuppressCoalescedRepeatFocused] 之前快照：该函数会消费 [pendingAllowOneFocusedAfterHostClearVirtualId]，
        // 否则节流里再读 pending 恒为 false，宿主 CLEAR 后该放行的一包也会被短时节流误挡（或反复误判）。
        val pendingHostClearResyncThisSend =
            eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED &&
                elementId > 0 &&
                COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY &&
                elementId == pendingAllowOneFocusedAfterHostClearVirtualId
        if (!bypassCooldown && eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED &&
            elementId > 0
        ) {
            val nowGlobalCd = nowMs
            if (elementId == globalSameVirtualIdFocusedCooldown.virtualId &&
                globalSameVirtualIdFocusedCooldown.hasTimestampAnchor() &&
                nowGlobalCd - globalSameVirtualIdFocusedCooldown.atMs <
                COMPOSE_A11Y_SAME_VIRTUAL_ID_FOCUSED_GLOBAL_COOLDOWN_MS
            ) {
                if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                    kLog.w(
                        "ComposeA11y:",
                        "suppress same-id FOCUSED global cooldown id=$elementId dtMs=" +
                            (nowGlobalCd - globalSameVirtualIdFocusedCooldown.atMs),
                    )
                }
                return
            }
        }
        if (!bypassCooldown && eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED &&
            elementId > 0 &&
            shouldSuppressCoalescedRepeatFocused(elementId)
        ) {
            if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                kLog.w(
                    "ComposeA11y:",
                    "coalesce repeat FOCUSED id=$elementId key=$accessibilityFocusedBroadcastCoalesceKey",
                )
            }
            return
        }
        if (!bypassCooldown && eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED &&
            elementId > 0
        ) {
            val nowMsThrottle = nowMs
            if (!pendingHostClearResyncThisSend &&
                throttledAccessibilityFocusedEmit.virtualId == elementId &&
                nowMsThrottle - throttledAccessibilityFocusedEmit.atMs <
                COMPOSE_A11Y_THROTTLE_REPEAT_FOCUSED_SAME_ID_MS
            ) {
                if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                    kLog.w(
                        "ComposeA11y:",
                        "throttle repeat FOCUSED id=$elementId dtMs=" +
                            (nowMsThrottle - throttledAccessibilityFocusedEmit.atMs),
                    )
                }
                return
            }
        }
        if (!bypassCooldown && eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED &&
            elementId > 0 &&
            COMPOSE_A11Y_DEBOUNCE_DUPLICATE_FOCUSED_EVENT &&
            lastSentAccessibilityFocusedEventId == elementId &&
            accessibilityFocusedId == elementId
        ) {
            if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                kLog.d("ComposeA11y:", "debounce duplicate focused id=$elementId")
            }
            return
        }

        if (COMPOSE_A11Y_HOTPATH_TRACE) {
            kLog.d("ComposeA11y:", "sendEvent elementId=$elementId eventType=$eventType requestFocusId=$requestFocusId announceText=$announceText")
        }
        val eventInfo = ArkUIAccessibilityEventInfo() ?: run {
            kLog.e("ComposeA11y:", "sendEvent: OH_ArkUI_CreateAccessibilityEventInfo failed")
            return
        }
        eventInfo.setEventType(eventType)
        if (requestFocusId != -1) eventInfo.setRequestFocusId(requestFocusId)
        if (announceText != null) eventInfo.setTextAnnouncedForAccessibility(announceText)

        val elementInfo = ArkUIAccessibilityElementInfo() ?: run {
            kLog.e("ComposeA11y:", "sendEvent: OH_ArkUI_CreateAccessibilityElementInfo failed")
            destroyAccessibilityEventInfo(eventInfo)
            return
        }
        val node = getSemanticsNode(elementId)
        if (createNodeInfo(elementId, elementInfo, node, rangeInfoCurrentOverride)) {
            eventInfo.setElementInfo(elementInfo)
            provider.sendEvent(eventInfo, elementInfo)
            if (eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE &&
                elementId == semanticsOwner.rootSemanticsNode.id
            ) {
                lastRootPageContentUpdateSentAtMs =
                    nowMs
            }
            trackFocusedEventDispatch(eventType, elementId)
        } else if (eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED) {
            // Enhanced dead-node focus clear:补齐基本属性确保引擎接受此事件
            elementInfo.setElementId(elementId)
            elementInfo.setParentId(HOST_VIEW_PARENT_ID)
            elementInfo.setScreenRect(androidx.compose.ui.unit.IntRect(0, 0, 1, 1))
            elementInfo.setComponentType(ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM)
            elementInfo.setVisible(true)
            elementInfo.setEnabled(true)
            elementInfo.applySyntheticA11yHitAttrs()
            eventInfo.setElementInfo(elementInfo)
            provider.sendEvent(eventInfo, elementInfo)
            trackFocusedEventDispatch(eventType, elementId)
            // kLog.d("ComposeA11y:", "sendEvent forced clear focus for dead node id=$elementId")
        } else if (elementId == -1 && eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED) {
            // Special case: clearing focus to no element (id=-1)
            // Create minimal info to ensure the event is sent
            elementInfo.setElementId(-1)
            elementInfo.setParentId(HOST_VIEW_PARENT_ID)
            elementInfo.setScreenRect(androidx.compose.ui.unit.IntRect(0, 0, 0, 0))
            elementInfo.setComponentType(ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM)
            elementInfo.setVisible(false)
            elementInfo.setEnabled(false)
            elementInfo.setFocusable(false)
            elementInfo.applySyntheticA11yHitAttrs(hitTestBehavior = "None")
            eventInfo.setElementInfo(elementInfo)
            provider.sendEvent(eventInfo, elementInfo)
            trackFocusedEventDispatch(eventType, elementId)
            // kLog.d("ComposeA11y:", "sendEvent cleared focus (id=-1)")
        } else if (isStructuralAccessibilityBroadcast(eventType)) {
            // 与 0abbe66 一致：占位 element 仍走 NDK；carrierId 用原 id（若 >=0）否则语义根，避免转场时整段无 SendAccessibilityAsync
            val rootSemanticId = semanticsOwner.rootSemanticsNode.id
            val carrierId = if (elementId >= 0) elementId else rootSemanticId
            elementInfo.setElementId(carrierId)
            elementInfo.setParentId(HOST_VIEW_PARENT_ID)
            elementInfo.setScreenRect(androidx.compose.ui.unit.IntRect(0, 0, 1, 1))
            elementInfo.setComponentType(ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM)
            elementInfo.setVisible(true)
            elementInfo.setEnabled(true)
            val hitForStructural =
                if (carrierId == rootSemanticId) "None" else "Transparent"
            elementInfo.applySyntheticA11yHitAttrs(hitTestBehavior = hitForStructural)
            eventInfo.setElementInfo(elementInfo)
            provider.sendEvent(eventInfo, elementInfo)
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "sendEvent structuralPlaceholder carrierId=$carrierId origElementId=$elementId eventType=$eventType",
                )
            }
        } else {
            // kLog.w("ComposeA11y:", "sendEvent FAILED: createNodeInfo returned false for id=$elementId type=$eventType")
        }
    }

    private fun trackFocusedEventDispatch(
        eventType: platform.arkui.ArkUI_AccessibilityEventType,
        elementId: Int,
    ) {
        when (eventType) {
            ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED -> {
                lastSentAccessibilityFocusedEventId = if (elementId > 0) elementId else -1
                lastSentAccessibilityFocusedEventTimeMs = nowMs
                if (COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY && elementId > 0) {
                    if (pendingAllowOneFocusedAfterHostClearVirtualId > 0 &&
                        pendingAllowOneFocusedAfterHostClearVirtualId != elementId
                    ) {
                        pendingAllowOneFocusedAfterHostClearVirtualId = -1
                    }
                    // 不在「换 id」时 bump key：diff/子树 2048 会对其它 virtualId 补发 FOCUSED，会把 key 顶上去，
                    // 宿主对 title 的 CLEAR→GAIN 风暴里对 10 的重复 FOCUSED 就无法与上一轮对上。
                    lastCoalescedAccessibilityFocusedVirtualId = elementId
                    lastCoalescedAccessibilityFocusedBroadcastKey = accessibilityFocusedBroadcastCoalesceKey
                }
                if (elementId > 0) {
                    throttledAccessibilityFocusedEmit.record(
                        elementId,
                        nowMs,
                    )
                }
                if (elementId > 0) {
                    globalSameVirtualIdFocusedCooldown.record(
                        elementId,
                        nowMs,
                    )
                }
            }
            ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED -> {
                if (elementId <= 0 || lastSentAccessibilityFocusedEventId == elementId) {
                    lastSentAccessibilityFocusedEventId = -1
                }
            }
        }
    }

    fun clearFocusedFocusAccessibilityNode(): Boolean {
        if (!accessibilityEnabled) return false
        val oldId = accessibilityFocusedId
        if (oldId != -1) {
            cancelNavigationLandingProtection("clearFocusedFocusAccessibilityNode")
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "clearFocusedFocusAccessibilityNode: clearing id=", oldId)
            }
            accessibilityFocusedId = -1
            if (COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY && oldId > 0) {
                pendingAllowOneFocusedAfterHostClearVirtualId = oldId
            }
            sendEvent(oldId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
            // Explicitly set focus to -1 to tell ArkUI there's no focused element
            sendEvent(-1, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
            // Cleanup: Removed redundant PAGE_STATE_UPDATE here to reduce disruptive announcements.
        }
        return true
    }

    /**
     * Aggressively clears focus and notifies the system. Used during page transitions.
     */
    fun forceClearFocus() {
        if (!accessibilityEnabled) return
        if (accessibilityFocusedId != -1) {
            lastFocusedIdBeforeNavigation = accessibilityFocusedId
            lastNavigationLandingTime = nowMs
        }
        clearFocusedFocusAccessibilityNode()
        // Aggressive: notify root that everything has changed.
        // Multi-instance: only the Navigation Winner is allowed to send root-level updates.
        val isWinner = SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)
        if (isWinner) {
            // NOTE: We used to send PAGE_CONTENT_UPDATE with requestFocusId = -1 here.
            // However, this causes ArkUI to reset focus to the first focusable node (e.g. Back button)
            // in hybrid/sandwich layouts. We should rely on FOCUS_CLEARED (sent by clearFocused above)
            // and let the system decide or wait for the next explicit focus acquisition.
            sendEvent(semanticsOwner.rootSemanticsNode.id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE)
        }
        
        // NOTE: Do NOT call onRequestHostTransparency(true) here.
        // Page-level focus clearing (onPageShow) should not change the hit-test behavior.
        // Transparency is only triggered by onAccessibilityBoundaryExit (explicit exploration exit).
    }

    private fun createNodeInfo(
        virtualViewId: Int,
        info: ArkUIAccessibilityElementInfo,
        node: SemanticsNodeWithAdjustedBounds? = null,
        rangeInfoCurrentOverride: Float? = null,
    ): Boolean {
        val semanticsNodeWithAdjustedBounds = node ?: getSemanticsNode(virtualViewId) ?: run {
            if (virtualViewId != -1) {
                if (COMPOSE_A11Y_FOCUS_LOOKUP_DIAG) {
                    kLog.d("ComposeA11y:", "createNodeInfo failed (node not found) id=$virtualViewId")
                }
            }
            return false
        }
        val semanticsNode = semanticsNodeWithAdjustedBounds.semanticsNode

        // ============================================================================
        // PARENT ID SETUP: Critical for sandwich architecture focus handoff
        // ============================================================================
        // For the root node, we set parentId = HOST_VIEW_PARENT_ID (-2100000)
        // This tells ArkUI that the XComponent's parent is the host view (NodeContainer).
        // When findNext returns false at boundary, ArkUI should look for siblings of 
        // XComponent in the NodeContainer based on this parent relationship.
        // ============================================================================
        val parentId =
            if (semanticsNode.id == semanticsOwner.rootSemanticsNode.id) {
                // Root node: parent is the host view
                HOST_VIEW_PARENT_ID
            } else {
                // Child nodes: parent is their actual semantics parent or root
                semanticsNode.parent?.id ?: semanticsOwner.rootSemanticsNode.id
            }
        
        // Log root node parent setup for debugging
        if (semanticsNode.id == semanticsOwner.rootSemanticsNode.id) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "ROOT_NODE_PARENT: rootId=${semanticsNode.id}, parentId=$parentId (HOST_VIEW_PARENT_ID). " +
                        "This enables ArkUI to find sibling views in NodeContainer when focus reaches boundary.",
                )
            }
        }
        
        info.setElementId(virtualViewId)
        info.setParentId(parentId)

        // Sticky Bounds: 为焦点节点维护最后一次有效 bounds，避免 LazyGrid/LazyList 竞态导致
        // ArkUI 在 FOCUSED 事件后回查时拿到 0x0 坐标并触发内置焦点恢复（默认落到 Title）。
        // 恢复 1.9.2（74a10a190e8）的终点 live 重算：缓存 adjustedBounds 在动画 motion-defer /
        // 纯位移布局（语义不变）后会过期（探针包 -12 实证：切全屏后 78 节点中 66 个报出分栏旧坐标）。
        // createNodeInfo 是全部查询路径（递归预取/FindByText/单点/FindNext/sendEvent）的公共出口，
        // 此处一律用实时裁剪坐标；merge 上游时勿回退为缓存值（上游 ca51ef7809a 即缓存写法）。
        val rawBounds = semanticsNode.toSemanticsNodeWithAdjustedBounds().adjustedBounds
        val effectiveAdjustedBounds: androidx.compose.ui.geometry.Rect = if (virtualViewId == accessibilityFocusedId) {
            val nowMs = nowMs
            if (rawBounds.width > 1f && rawBounds.height > 1f) {
                // Valid bounds — update sticky cache
                stickyFocusBounds = rawBounds
                stickyFocusBoundsId = virtualViewId
                stickyFocusBoundsCachedAtMs = nowMs
                rawBounds
            } else {
                // 0x0 bounds: use sticky cache within grace period
                val cached = stickyFocusBounds
                if (cached != null && stickyFocusBoundsId == virtualViewId &&
                    nowMs - stickyFocusBoundsCachedAtMs < STICKY_FOCUS_BOUNDS_GRACE_MS) {
                    if (COMPOSE_A11Y_BOUNDS_DIAG) {
                        kLog.d("ComposeA11y:", "STICKY_BOUNDS: id=$virtualViewId 0x0→reusing cached ${cached.left},${cached.top},${cached.right},${cached.bottom}")
                    }
                    cached
                } else {
                    rawBounds // grace period expired; let ArkUI see 0x0 so findNearestVisible logic fires
                }
            }
        } else {
            rawBounds
        }

        // Both renderers report clipped root-local bounds; ArkUI applies the host offset.
        val boundsForArkUi = effectiveAdjustedBounds
        val finalScreenRect = boundsForArkUi.roundToIntRect()

        info.setScreenRect(finalScreenRect)
        
        // Ensure root node allows sibling navigation and hit-testing in mixed layouts
        if (semanticsNode.id == semanticsOwner.rootSemanticsNode.id) {
            info.setAccessibilityLevel("auto")
            info.setAccessibilityGroup(false)
        }

        if (COMPOSE_A11Y_BOUNDS_DIAG) {
            logAccessibilityBoundsDiagnostics(virtualViewId, semanticsNode, boundsForArkUi, finalScreenRect)
        }
        semanticsNode.populateArkUIAccessibilityElementInfo(
            info,
            boundsForArkUi,
            parentId,
            rangeInfoCurrentOverride,
        )
        return true
    }

    /**
     * 对比上报给 ArkUI 的 [setScreenRect]（touch/root 语义矩形）与 [SemanticsNode.boundsInWindow]，
     * 用于判断焦点绿框偏移是坐标系问题还是纯布局滞后；转场后多次 findNodeById 会打出 RECT_CHANGED。
     */
    private fun logAccessibilityBoundsDiagnostics(
        virtualViewId: Int,
        semanticsNode: SemanticsNode,
        adjustedBoundsForArkUi: androidx.compose.ui.geometry.Rect,
        setScreenRectInt: androidx.compose.ui.unit.IntRect,
    ) {
        val win = semanticsNode.boundsInWindow
        val rootSem = semanticsNode.boundsInRoot
        val winInt = win.roundToIntRect()
        val rootInt = rootSem.roundToIntRect()
        kLog.w(
            "ComposeA11y:",
            "BOUNDS_DIAG id=$virtualViewId setScreenRect=$setScreenRectInt " +
                "adjusted=${adjustedBoundsForArkUi.left.toInt()},${adjustedBoundsForArkUi.top.toInt()}.." +
                "${adjustedBoundsForArkUi.right.toInt()},${adjustedBoundsForArkUi.bottom.toInt()} " +
                "win=$winInt root=$rootInt placed=${semanticsNode.layoutNode.isPlaced} " +
                "focus=$accessibilityFocusedId",
        )
        if (lastBoundsDiagFocusId == virtualViewId && lastBoundsDiagSetScreenRect != null && lastBoundsDiagSetScreenRect != setScreenRectInt) {
            kLog.w(
                "ComposeA11y:",
                "BOUNDS_DIAG RECT_CHANGED_AFTER_PREV id=$virtualViewId prev=$lastBoundsDiagSetScreenRect now=$setScreenRectInt " +
                    "(e.g. post-transition layout; ArkUI should re-query findNodeById)",
            )
        }
        lastBoundsDiagFocusId = virtualViewId
        lastBoundsDiagSetScreenRect = setScreenRectInt
    }

    /**
     * [RootNodeOwner] 上报的 [layoutSemanticsId] 为发生 layout 的 [androidx.compose.ui.node.LayoutNode.semanticsId]。
     * 若该节点是当前焦点在语义树上的祖先、或焦点子树内的节点，则推送一次 [PAGE_CONTENT_UPDATE] 刷新绿框矩形。
     */
    private fun shouldLayoutChangeRefreshAccessibilityBounds(layoutSemanticsId: Int): Boolean {
        val fid = accessibilityFocusedId
        if (fid == -1) return false
        if (layoutSemanticsId == fid) return true
        val focusedWrapper = getSemanticsNode(fid) ?: return false
        var p = focusedWrapper.semanticsNode.parent
        while (p != null) {
            if (p.id == layoutSemanticsId) return true
            p = p.parent
        }
        val changedWrapper = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(layoutSemanticsId, allowUnplaced = true)
        if (changedWrapper != null) {
            var q: SemanticsNode? = changedWrapper.semanticsNode
            while (q != null) {
                if (q.id == fid) return true
                q = q.parent
            }
        }
        return false
    }

    private fun getEffectiveParentId(node: SemanticsNode): Int {
        var p = node.parent
        val rootId = semanticsOwner.rootSemanticsNode.id
        while (p != null && p.id != rootId) {
            val w = getSemanticsNode(p.id)
            if (w != null && (w.semanticsNode.isFocusableForAccessibility || 
                w.semanticsNode.config.contains(SemanticsProperties.Text) ||
                w.semanticsNode.config.contains(SemanticsProperties.ContentDescription))) {
                return p.id
            }
            p = p.parent
        }
        return rootId
    }

    internal fun notifyNavigationFinished(targetId: Int) {
        if (!accessibilityEnabled) return
        
        // P0 FIX: If we are already handling a navigation, CANCEL IT and start fresh (A-B-C fix).
        // Do not use DEBOUNCE return here.
        navigationProtectionJob?.cancel()

        // 多实例：各 XComponent 的 onNavigationStable 都会调到本实例；
        // 现由 setActiveNavigationMediator 动态声明当前实例为“授权发射者”，
        // 避免多个主场景同时发信号导致的播报冲突。
        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.setActiveNavigationMediator(this)
        
        val rootId = semanticsOwner.rootSemanticsNode.id
        if (targetId != -1) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "notifyNavigationFinished [START]: targetId=$targetId")
            }
            logFocusTargetResolution("notifyNavigationFinished_at_start", targetId)

            // 勿在此处写 accessibilityFocusedId=targetId：首帧目标常为 Lazy/转场 0×0，会抢走读屏已落在 TopBar(10) 的焦点，
            // 随后 findFocused STICKY 又因 0×0 清焦点，形成 10↔103 乱跳。落地前保持用户/系统当前焦点，仅在延迟后同步。
            isNavigationPending = true
            requestId++
            
            navigationProtectionJob = coroutineScope.launch {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "navigation stabilizer window OPEN (targetId=$targetId)")
                }
                
                // 单条根级刷新即可让 ArkUI 重查树；勿沿 sendPathUpdate 对链上每个 id 各发一条 PAGE_CONTENT（会触发读屏连扫与焦点拉锯）。
                sendPathUpdate(targetId)
                
                // Wait for tree to stabilize and animations (alpha transitions) to reveal content
                delay(600)
                
                // Final Landing Sequence Phase 2: Force coordinate refresh right before focus signal
                currentSemanticsNodesInvalidated = true
                _allSemanticsNodes = null
                sendPathUpdate(targetId)
                
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "Sending final focus landing signal for id=$targetId")
                }
                logFocusTargetResolution("notifyNavigationFinished_before_ACCESSIBILITY_FOCUSED", targetId)
                markInternalAccessibilityFocusAssigned()
                accessibilityFocusedId = targetId
                var sentLandingFocus = false
                if (COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS && shouldRunEnsureVisibleForElement(targetId)) {
                    val scrolledLanding = ensureVisible(targetId)
                    if (scrolledLanding) {
                        delay(COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS)
                        sentLandingFocus = sendAccessibilityFocusBoundsRefreshAfterScroll(targetId)
                    }
                }
                if (!sentLandingFocus) {
                    sendEvent(targetId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                }

                lastNavigationLandingTime = nowMs
                isNavigationPending = false
                SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.setActiveNavigationMediator(null)

                maybeEnsureVisibleAfterGainAccessibilityFocus(targetId)

                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "navigation stabilizer window CLOSED")
                }
            }
        }
    }

    private fun SemanticsNode.populateArkUIAccessibilityElementInfo(
        info: ArkUIAccessibilityElementInfo,
        adjustedBounds: androidx.compose.ui.geometry.Rect,
        parentId: Int,
        rangeInfoCurrentOverride: Float? = null,
    ) {
        val unmergedConfig = unmergedConfig
        val config = config
        val hidesFromAccessibility =
            unmergedConfig.contains(SemanticsProperties.HideFromAccessibility) ||
                config.contains(SemanticsProperties.HideFromAccessibility)
        // Use local mutable list to avoid race conditions in concurrent calls
        val actions = mutableListOf<Pair<ArkUI_Accessibility_ActionType, String?>>()
        
        fun fillChildList(node: SemanticsNodeWithAdjustedBounds): LongArray {
            val composeId = hostArkUIViewControllerId
            val childIds = node.semanticsNode.replacedChildren
                // Match subtree traversal: measurement-only nodes must not leave dangling child IDs.
                .filter { (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake }
                .filter { it.isVisible }
                .filter { child ->
                    val token = child.exportTreeTokenOrNull()
                    if (token == null) {
                        true
                    } else {
                        // Only expose bindId after platform Bind succeeds.
                        AccessibilityExportTreeBindingManager.isBoundBindId(composeId, child.id)
                    }
                }
                .map { it.id }
            if (tempChildIds.size < childIds.size) {
                tempChildIds = LongArray(maxOf(childIds.size * 2, 16))
            }
            childIds.forEachIndexed { index, id ->
                tempChildIds[index] = id.toLong()
            }
            return tempChildIds.sliceArray(0 until childIds.size)
        }

        // Refined Scroll mapping (aligned with standard Compose actions).
        // Only advertise directions that can actually move — at scroll top, declaring
        // SCROLL_BACKWARD makes FocusStrategy try scroll-ancestor first; execute then
        // fails (scrollFail range_blocks_dir v=0) and never hand off to TopBar title.
        val vRangeForActions =
            config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                ?: unmergedConfig.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val hRangeForActions =
            config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
                ?: unmergedConfig.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
        val canScrollForwardAction =
            (vRangeForActions != null && vRangeForActions.value() < vRangeForActions.maxValue()) ||
                (hRangeForActions != null && hRangeForActions.value() < hRangeForActions.maxValue())
        val canScrollBackwardAction =
            (vRangeForActions != null && vRangeForActions.value() > 0f) ||
                (hRangeForActions != null && hRangeForActions.value() > 0f)
        // PageUp/PageDown 不要求 ScrollAxisRange：分页组件常只声明 pageUp/pageDown 而不提供
        // 范围（上游同口径，见 AndroidAccessibilityTest#pagerActionsWithoutRole_shouldSetPagerActions）。
        // 只有 ScrollBy 需要范围求方向与边界；完全无范围时由分页动作自证可前进/后退，
        // 否则执行层（SCROLL_* 的 pageDown/pageUp 兜底分支）会支持而导出层却隐藏动作。
        val hasAnyScrollRange = vRangeForActions != null || hRangeForActions != null
        val hasScrollByAction =
            config.contains(SemanticsActions.ScrollBy) ||
                unmergedConfig.contains(SemanticsActions.ScrollBy)
        val hasPageDownAction =
            config.contains(SemanticsActions.PageDown) ||
                unmergedConfig.contains(SemanticsActions.PageDown)
        val hasPageUpAction =
            config.contains(SemanticsActions.PageUp) ||
                unmergedConfig.contains(SemanticsActions.PageUp)
        val canScrollForward =
            (hasScrollByAction && canScrollForwardAction) ||
                (hasPageDownAction && (!hasAnyScrollRange || canScrollForwardAction))
        val canScrollBackward =
            (hasScrollByAction && canScrollBackwardAction) ||
                (hasPageUpAction && (!hasAnyScrollRange || canScrollBackwardAction))
        if (canScrollForward) {
            actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_FORWARD to null)
        }
        if (canScrollBackward) {
            actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_BACKWARD to null)
        }

        val hasScrollBySemantics =
            config.contains(SemanticsActions.ScrollBy) ||
                unmergedConfig.contains(SemanticsActions.ScrollBy) ||
                config.contains(SemanticsActions.PageDown) ||
                unmergedConfig.contains(SemanticsActions.PageDown) ||
                config.contains(SemanticsActions.PageUp) ||
                unmergedConfig.contains(SemanticsActions.PageUp)
        val canEditableVerticalScroll =
            isEnabled &&
                (config.contains(SemanticsActions.SetSelection) || unmergedConfig.contains(SemanticsActions.SetSelection)) &&
                (config.contains(SemanticsProperties.EditableText) || unmergedConfig.contains(SemanticsProperties.EditableText))
        if (canEditableVerticalScroll && !hasScrollBySemantics) {
            // TextField cursor traverse: keep both directions (no ScrollAxisRange gate).
            actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_FORWARD to null)
            actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_BACKWARD to null)
        }

        val onClickAction =
            config.getOrNull(SemanticsActions.OnClick) ?: unmergedConfig.getOrNull(SemanticsActions.OnClick)
        val onLongClickAction =
            config.getOrNull(SemanticsActions.OnLongClick) ?: unmergedConfig.getOrNull(SemanticsActions.OnLongClick)
        val expandAction =
            config.getOrNull(SemanticsActions.Expand) ?: unmergedConfig.getOrNull(SemanticsActions.Expand)
        val collapseAction =
            config.getOrNull(SemanticsActions.Collapse) ?: unmergedConfig.getOrNull(SemanticsActions.Collapse)
        val dismissAction =
            config.getOrNull(SemanticsActions.Dismiss) ?: unmergedConfig.getOrNull(SemanticsActions.Dismiss)
        val hasOnClick = onClickAction != null
        val hasOnLongClick = onLongClickAction != null
        val hasClickFallbackAction = expandAction != null || collapseAction != null || dismissAction != null

        val role = config.getOrNull(SemanticsProperties.Role) ?: unmergedConfig.getOrNull(SemanticsProperties.Role)
        val type = when {
            // Tier 1: Structural Roles (The skeleton of the tree)
            SemanticsProperties.CollectionInfo in config -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_LIST
            SemanticsProperties.CollectionItemInfo in config -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_LIST_ITEM
            unmergedConfig.getOrNull(SemanticsProperties.Heading) != null -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_HEADER
            unmergedConfig.getOrNull(SemanticsProperties.PaneTitle) != null -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_DIALOG
            
            // Tier 2: Explicit Functional Roles (Explicitly defined by developer)
            role == Role.Checkbox -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CHECKBOX
            role == Role.Switch -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_SWITCH
            role == Role.RadioButton -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_RADIO_BUTTON
            role == Role.Tab -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_TAB
            role == Role.DropdownList -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_SPINNER
            role == Role.Button -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_BUTTON
            
            // Tier 3: Functional Signatures (Specialized components)
            unmergedConfig.contains(SemanticsProperties.EditableText) || unmergedConfig.contains(SemanticsActions.SetText) -> {
                ARKUI_ACCESSIBILITY_COMPONENT_TYPE_TEXT_INPUT
            }
            SemanticsProperties.ProgressBarRangeInfo in config || SemanticsProperties.ProgressBarRangeInfo in unmergedConfig -> {
                if (config.contains(SemanticsActions.SetProgress) || unmergedConfig.contains(SemanticsActions.SetProgress)) ARKUI_ACCESSIBILITY_COMPONENT_TYPE_SLIDER
                else ARKUI_ACCESSIBILITY_COMPONENT_TYPE_PROGRESS
            }
            role == Role.Image -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_IMAGE
            
            // 可点击 + 文本：与鸿蒙「Text」类更一致，且避免仅因 OnClick 落到 Button；显式 Role.Button 已在 Tier 2
            hasOnClick &&
                (unmergedConfig.contains(SemanticsProperties.Text) || config.contains(SemanticsProperties.Text)) -> {
                ARKUI_ACCESSIBILITY_COMPONENT_TYPE_TEXT
            }
            
            // Tier 4: Inferred Roles (Interaction-based fallback)
            hasOnClick || hasClickFallbackAction -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_BUTTON
            
            // Tier 5: Atomic Content & Generic Fallback
            unmergedConfig.contains(SemanticsProperties.Text) ||
                config.contains(SemanticsProperties.Text) ||
                config.contains(SemanticsProperties.ContentDescription) -> {
                ARKUI_ACCESSIBILITY_COMPONENT_TYPE_TEXT
            }
            else -> ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM
        }
        val isA11yFocused = id == accessibilityFocusedId //TODO
        info.setComponentType(type)
        info.setAccessibilityOpacity(1f)
        
        // 1. Calculate interactivity and meaningfulness early
        val isClickable = hasOnClick ||
                          hasOnLongClick ||
                          hasClickFallbackAction ||
                          config.contains(SemanticsActions.SetText) || unmergedConfig.contains(SemanticsActions.SetText) ||
                          config.contains(SemanticsActions.CopyText) || unmergedConfig.contains(SemanticsActions.CopyText) ||
                          config.contains(SemanticsActions.CutText) || unmergedConfig.contains(SemanticsActions.CutText) ||
                          config.contains(SemanticsActions.PasteText) || unmergedConfig.contains(SemanticsActions.PasteText) ||
                          config.contains(SemanticsActions.SetSelection) || unmergedConfig.contains(SemanticsActions.SetSelection)

        val isScrollable = config.contains(SemanticsActions.ScrollBy) || unmergedConfig.contains(SemanticsActions.ScrollBy)
        
        val isActionable = isClickable || 
                          isScrollable ||
                          config.contains(SemanticsActions.SetProgress) || unmergedConfig.contains(SemanticsActions.SetProgress) ||
                          config.contains(SemanticsProperties.Focused) ||
                          config.contains(SemanticsProperties.Selected)

        val childIds = fillChildList(SemanticsNodeWithAdjustedBounds(this, adjustedBounds))
        val hasChildren = childIds.isNotEmpty()

        val isRootNode = id == semanticsOwner.rootSemanticsNode.id
        
        // "Atomic" nodes are those that should act as a single unit for exploration and hit-testing.
        // Structural containers (Columns, Rows, Boxes with no explicit interaction) should be transparent.
        val isAtomic = type != ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM ||
                      role != null ||
                      unmergedConfig.isMergingSemanticsOfDescendants ||
                      isClickable || // Explicitly clickable nodes should Block
                      !hasChildren   // Leaf nodes are inherently atomic

        val isMeaningful = isActionable || 
                          type != ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM ||
                          isFocusableForAccessibility ||
                          config.contains(SemanticsProperties.Text) || unmergedConfig.contains(SemanticsProperties.Text) ||
                          config.contains(SemanticsProperties.ContentDescription)

        // 2. Accessibility Level & Hit-Test Pass-through (Sandwich Layout support)
        // Rule: Structural containers and the Root node should be "no" + "Transparent" to allow 
        // accessibility hits to reach native ArkUI components in the background.
        // Atomic interactive nodes (Text, Buttons, etc.) should be "yes" + "Block" to capture focus.
        // HideFromAccessibility：API 22 及以下除 focusable=false 外须 level=no + hitTest=None，否则仍可能落焦；
        // API 23+ 保持历史 focusable-only。
        val level = when {
            hidesFromAccessibility && suppressHideFromAccessibilityExplorationHit -> "no"
            unmergedConfig.contains(SemanticsProperties.Heading) || config.contains(SemanticsProperties.Heading) -> "1"
            isMeaningful && isAtomic && !isRootNode -> "yes"
            else -> "no" // Root and structural containers are hidden from exploration hit-test
        }
        info.setAccessibilityLevel(level)

        // Root node uses "None" to signal the highest level of pass-through for haptic exploration.
        // Structural containers use "Transparent" to pass through to siblings.
        val hitTestBehavior = when {
            hidesFromAccessibility && suppressHideFromAccessibilityExplorationHit -> "None"
            isRootNode -> "None"
            type == ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM -> "None" // Pass-through for mixed native views
            isMeaningful && isAtomic -> "Block"
            else -> "Transparent"
        }
        info.setHitTestBehavior(hitTestBehavior)

        if (COMPOSE_A11Y_BOUNDS_ATTRS_DIAG) {
            kLog.d("ComposeA11y:", "A11Y_ATTRS id=$id type=$type isAtomic=$isAtomic level=$level hitTest=$hitTestBehavior hasChildren=$hasChildren")
        }


        // Only mark as A11yGroup if it has meaningful focusable children or is a semantic container itself.
        // Material3 Surface 等非交互容器使用 isContainer（IsTraversalGroup 新 API 尚未全覆盖）。
        val isTraversalGroup =
            unmergedConfig.getOrNull(SemanticsProperties.IsTraversalGroup) == true ||
                config.getOrNull(SemanticsProperties.IsTraversalGroup) == true
        val isContainerSemantics =
            unmergedConfig.getOrNull(SemanticsProperties.IsContainer) == true ||
                config.getOrNull(SemanticsProperties.IsContainer) == true

        val isAdjustableProgressNode = isAdjustableProgressSemantics(config, unmergedConfig)
        // API 24+ Slider：label 进 accessibilityText，数值走 rangeInfo（避免 mergeDescendants 的 allContentText 拼入 stale StateDescription）。
        val useSliderRangeTextSplit =
            useApi24SliderRangeInfoPath &&
                (isAdjustableProgressNode || rangeInfoCurrentOverride != null)
        val sliderLabelOnly: String? =
            if (useSliderRangeTextSplit) {
                config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(", ") { it }
                    ?: unmergedConfig.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(", ") { it }
            } else {
                null
            }

        val combinedDescription = buildString {
            config.getOrNull(SemanticsProperties.ContentDescription)?.let { descList ->
                descList.forEach { desc ->
                    if (isNotEmpty()) append(", ")
                    append(desc)
                }
            }
            if (!useSliderRangeTextSplit) {
                config.getOrNull(SemanticsProperties.StateDescription)?.let { state ->
                    if (isNotEmpty()) {
                        if (!this.endsWith(".") && !this.endsWith(",")) append(". ")
                        else append(" ")
                    }
                    append(state)
                }
            }
        }.let {
            // If the user explicitly provided an empty description list, but the property exists, 
            // we should treat it as "" instead of null to ensure setAccessibilityText(null) isn't called,
            // which can cause ArkUI to skip the node.
            if (it.isEmpty() && config.contains(SemanticsProperties.ContentDescription)) "" 
            else if (it.isEmpty()) null
            else it
        }

        val textVal =
            if (useSliderRangeTextSplit) {
                sliderLabelOnly
            } else {
                config.getOrNull(SemanticsProperties.Text)?.joinToString("\n") { it.text }
                    ?: config.getOrNull(SemanticsProperties.EditableText)?.text
                    ?: (if (unmergedConfig.isMergingSemanticsOfDescendants) allContentText else null)
            }

        // Refinement: A node should be an A11yGroup ONLY if it carries meaningful content or interaction.
        // Pure layout containers (like a full-screen Column with 1 button) should NOT be groups,
        // otherwise they become a "solid shield" that blocks ArkTS siblings in mixed "sandwich" layouts.
        val hasInformativeContent = combinedDescription != null || 
                                    textVal != null ||
                                    config.contains(SemanticsProperties.StateDescription)
        
        val isA11yGroup =
            !isRootNode &&
            (isTraversalGroup || isContainerSemantics || config.contains(SemanticsProperties.Heading) || 
             config.isMergingSemanticsOfDescendants) &&
                (hasChildren || isFocusableForAccessibility) &&
                (hasInformativeContent || isActionable || role != null)
        // Material3 Slider 的 progressSemantics(mergeDescendants) 会误标 group；读屏对 group 只播 label 不播 rangeInfo。
        val exportAsAtomicSlider = isAdjustableProgressNode && useSliderRangeTextSplit
        val exportChildIds = if (exportAsAtomicSlider) LongArray(0) else childIds
        info.setAccessibilityGroup(if (exportAsAtomicSlider) false else isA11yGroup)
        info.setAccessibilityFocused(isA11yFocused)
        info.setChildNodeIds(exportChildIds.size, exportChildIds)

        val finalAccessibilityText = when {
            // 原生 Slider 不设 accessibilityText，读屏靠 componentType+rangeInfo 播「百分之 N」；
            // accessibilityText 优先级更高，设了 label 会压住 rangeInfo（third_guide 朗读优先级）。
            exportAsAtomicSlider -> null
            useSliderRangeTextSplit -> sliderLabelOnly ?: combinedDescription
            else -> textVal ?: combinedDescription
        }
        
        info.setAccessibilityText(finalAccessibilityText)
        // API 24+ Slider：数值走 rangeInfo；contents 置空。label 进 accessibilityDescription。
        info.setContents(if (useSliderRangeTextSplit) null else textVal)
        
        info.setCheckable(isCheckable)

        info.setChecked(config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On)

        val isSelectableRole = role == Role.Tab ||
                config.contains(SemanticsProperties.CollectionItemInfo) ||
                unmergedConfig.contains(SemanticsProperties.CollectionItemInfo)
        (config.getOrNull(SemanticsProperties.Selected) ?: unmergedConfig.getOrNull(SemanticsProperties.Selected))?.let {
            if (isSelectableRole) info.setSelected(it) else info.setChecked(it)
        }
        (config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) ?: unmergedConfig.getOrNull(SemanticsProperties.ProgressBarRangeInfo))?.let {
            val current = rangeInfoCurrentOverride?.toDouble() ?: it.current.toDouble()
            val rangeSet = info.setRangeInfo(
                it.range.start.toDouble(),
                it.range.endInclusive.toDouble(),
                current,
            )
            if (isAdjustableProgressNode && !rangeSet) {
                kLog.w(
                    "ComposeA11y:",
                    "setRangeInfo failed id=$id min=${it.range.start} max=${it.range.endInclusive} current=$current",
                )
            } else if (COMPOSE_A11Y_HOTPATH_TRACE && isAdjustableProgressNode) {
                kLog.d(
                    "ComposeA11y:",
                    "sliderRangeInfo id=$id min=${it.range.start} max=${it.range.endInclusive} " +
                        "current=$current override=${rangeInfoCurrentOverride != null} setOk=$rangeSet",
                )
            }
        }
        (config.getOrNull<String>(SemanticsProperties.PaneTitle) ?: unmergedConfig.getOrNull<String>(SemanticsProperties.PaneTitle))?.let {
            // TODO: info.setPageTitle(it) - Pending NDK API availability
        }
        (config.getOrNull<LiveRegionMode>(SemanticsProperties.LiveRegion) ?: unmergedConfig.getOrNull<LiveRegionMode>(SemanticsProperties.LiveRegion))?.let {
            val type = when (it) {
                LiveRegionMode.Polite -> 1
                LiveRegionMode.Assertive -> 2
                else -> 0
            }
            // TODO: info.setLiveRegion(type) - Pending NDK API availability
        }
        (config.getOrNull<CollectionInfo>(SemanticsProperties.CollectionInfo) ?: unmergedConfig.getOrNull<CollectionInfo>(SemanticsProperties.CollectionInfo))?.let {
            info.setGridInfo(it.rowCount, it.columnCount, 0)
        }
        (config.getOrNull<CollectionItemInfo>(SemanticsProperties.CollectionItemInfo) ?: unmergedConfig.getOrNull<CollectionItemInfo>(SemanticsProperties.CollectionItemInfo))?.let {
            info.setGridItemInfo(false, false, it.columnIndex, it.rowIndex, it.columnSpan, it.rowSpan)
        }
        (config.getOrNull<Float>(SemanticsProperties.TraversalIndex) ?: unmergedConfig.getOrNull<Float>(SemanticsProperties.TraversalIndex))?.let {
            // TODO: info.setTraversalIndex(it) - Pending NDK API availability
        }
        (config.getOrNull<List<CustomAccessibilityAction>>(SemanticsActions.CustomActions) ?: unmergedConfig.getOrNull<List<CustomAccessibilityAction>>(SemanticsActions.CustomActions))?.let { customActions ->
            // TODO: info.addCustomAction - Pending NDK API implementation
        }

        (config.getOrNull(SemanticsProperties.TextSelectionRange) ?: unmergedConfig.getOrNull(SemanticsProperties.TextSelectionRange))?.let {
            info.setSelectedTextStart(it.start)
            info.setSelectedTextEnd(it.end)
        }
        // 与原生可调进度条一致：有滚动轴即标 scrollable（1.9 同构）。
        // 勿按 canScroll* 收窄：双指滚屏后 range 瞬时边沿会导致 setScrollable 翻转，宿主丢焦/无法续切。
        // 顶边交出 Title 只靠下方「不导出 SCROLL_BACKWARD action」，不靠关掉 scrollable。
        info.setScrollable(
            config.contains(SemanticsProperties.VerticalScrollAxisRange) ||
                config.contains(SemanticsProperties.HorizontalScrollAxisRange) ||
                unmergedConfig.contains(SemanticsProperties.VerticalScrollAxisRange) ||
                unmergedConfig.contains(SemanticsProperties.HorizontalScrollAxisRange) ||
                isAdjustableProgressNode,
        )

        if (!unmergedConfig.isMergingSemanticsOfDescendants || replacedChildren.isEmpty() || exportAsAtomicSlider) {
            // Avoid double-reading: Only set description if it's not already identical to the main text.
            // For images, main text is the description, so we skip this to prevent the OS from reading it twice.
            // Progress/Slider：强制 set description，便于 ArkUI 走 rangeInfo 播报（尤其 mergeDescendants 场景）。
            if (combinedDescription != finalAccessibilityText
            || type == ARKUI_ACCESSIBILITY_COMPONENT_TYPE_PROGRESS
            || (type == ARKUI_ACCESSIBILITY_COMPONENT_TYPE_SLIDER && exportAsAtomicSlider)) {
                info.setAccessibilityDescription(combinedDescription)
            }
        }

        
        // Error state handling
        config.getOrNull(SemanticsProperties.Error)?.let { errorText ->
            info.setAccessibilityDescription(errorText)
            info.setIsHint(true) // Mark as having error state
        }
        val traversalIndexKey: androidx.compose.ui.semantics.SemanticsPropertyKey<Float> = SemanticsProperties.TraversalIndex
        unmergedConfig.getOrNull(traversalIndexKey)?.let { info.setZIndex(it.toInt()) }

        val collectionInfo =
            unmergedConfig.getOrNull(SemanticsProperties.CollectionInfo)
                ?: config.getOrNull(SemanticsProperties.CollectionInfo)
        collectionInfo?.let { ci ->
            val selectionMode = if (unmergedConfig.getOrNull(SemanticsProperties.SelectableGroup) != null) {
                MULTIPLE_SELECTION_MODE
            } else {
                SINGLE_SELECTION_MODE
            }
            info.setGridInfo(ci.rowCount, ci.columnCount, selectionMode)

            val totalItems = when {
                ci.rowCount >= 0 && ci.columnCount >= 0 -> maxOf(ci.rowCount, ci.columnCount)
                ci.rowCount >= 0 -> ci.rowCount
                ci.columnCount >= 0 -> ci.columnCount
                else -> -1
            }
            if (totalItems >= 0) {
                info.setItemCount(totalItems)
            }

            var minIndex = Int.MAX_VALUE
            var maxIndex = Int.MIN_VALUE
            replacedChildren.forEach { child ->
                child.unmergedConfig.getOrNull(SemanticsProperties.CollectionItemInfo)?.let { item ->
                    val index = if (ci.rowCount > 1) item.rowIndex else item.columnIndex
                    if (index < minIndex) minIndex = index
                    if (index > maxIndex) maxIndex = index
                }
            }
            if (minIndex != Int.MAX_VALUE) {
                info.setStartItemIndex(minIndex)
                info.setEndItemIndex(maxIndex)
            }

            val scrollAxis =
                unmergedConfig.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                    ?: config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                    ?: unmergedConfig.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
                    ?: config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
            if (scrollAxis != null) {
                val scrollVal = scrollAxis.value()
                if (scrollVal.isFinite()) {
                    info.setAccessibilityOffset(scrollVal.toInt())
                    if (minIndex == Int.MAX_VALUE) {
                        val approxFirst =
                            (scrollVal / COMPOSE_LAZY_ACCESSIBILITY_SCROLL_INDEX_QUANTUM).toInt().coerceAtLeast(0)
                        info.setCurrentItemIndex(approxFirst)
                        if (replacedChildren.isNotEmpty()) {
                            val endFromVisible = approxFirst + replacedChildren.size - 1
                            val endCapped = if (totalItems >= 0) {
                                minOf(endFromVisible, totalItems - 1).coerceAtLeast(approxFirst)
                            } else {
                                endFromVisible
                            }
                            info.setStartItemIndex(approxFirst)
                            info.setEndItemIndex(endCapped)
                        } else if (totalItems >= 0) {
                            val idx = approxFirst.coerceIn(0, (totalItems - 1).coerceAtLeast(0))
                            info.setStartItemIndex(idx)
                            info.setEndItemIndex(idx)
                        }
                    }
                }
            }
        }
        unmergedConfig.getOrNull(SemanticsProperties.CollectionItemInfo)?.let {
            info.setGridItemInfo(
                heading = config.contains(SemanticsProperties.Heading) || unmergedConfig.contains(SemanticsProperties.Heading),
                selected = config.getOrNull(SemanticsProperties.Selected) ?: false,
                columnIndex = it.columnIndex,
                rowIndex = it.rowIndex,
                columnSpan = it.columnSpan,
                rowSpan = it.rowSpan
            )
        }
        info.setIsPassword(SemanticsProperties.Password in config || SemanticsProperties.Password in unmergedConfig)
        info.setEditable(SemanticsProperties.EditableText in config || SemanticsProperties.EditableText in unmergedConfig)
        info.setEnabled(isEnabled)
        
        // P0 Fix: Explicitly tell ArkUI the node is invisible if its physical bounds are zero.
        // This prevents the system from focusing on recycled/off-screen items in LazyRow/Column.
        val physicallyVisible = adjustedBounds.width > 0f && adjustedBounds.height > 0f
        info.setVisible(physicallyVisible)
        
        // LiveRegion support for dynamic content announcements.
        // NOTE: LiveRegion mode (assertive/polite) should NOT be set via setAccessibilityLevel,
        // as that field only accepts "yes"/"no"/"auto"/numeric level values.
        // The live region ANNOUNCEMENT is handled proactively in checkForSemanticsChanges via
        // ANNOUNCE_FOR_ACCESSIBILITY event. No additional metadata needed per-node here.
        // LiveRegion support: announcements are handled proactively in checkForSemanticsChanges
        // via ANNOUNCE_FOR_ACCESSIBILITY event. No per-node metadata needed here.
        // HideFromAccessibility：仍导出完整元素树（visible/childIds）供 Inspector；读屏侧 focusable=false。
        // API 22 及以下另由 level/hitTest 阻断探索命中；API 23+ 保持历史 focusable-only。
        val isExportTreePlaceholder = exportTreeTokenOrNull() != null
        val debugFocusableExportSlot =
            AccessibilityExportTreeBindingManager.isDebugFocusablePlaceholder(
                composeId = hostArkUIViewControllerId,
                semanticsNodeId = id,
                hasToken = isExportTreePlaceholder,
            )
        val isA11yFocusable =
            (!isExportTreePlaceholder || debugFocusableExportSlot) &&
                !hidesFromAccessibility &&
                (isActionable || isFocusableForAccessibility || debugFocusableExportSlot) &&
                !isMergedIntoAncestor() &&
                physicallyVisible
        
        // Diagnostic Log for focus issues
        if(COMPOSE_A11Y_FOCUS_LOOKUP_DIAG){
            if (isA11yFocusable || isFocusableForAccessibility) {
                kLog.i("ComposeA11y:", "NODE_DIAG id=$id type=$type group=$isA11yGroup actionable=$isActionable text=\"$textVal\" desc=\"$combinedDescription\" focusable=$isA11yFocusable")
            }
        }
        
        // All meaningful nodes must be focusable to receive accessibility focus ring
        info.setFocusable(isA11yFocusable)
        info.setFocused(config.getOrNull(SemanticsProperties.Focused) == true)
        
        if (isA11yFocusable) {
            if (id == accessibilityFocusedId) actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CLEAR_ACCESSIBILITY_FOCUS to null)
            else actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_GAIN_ACCESSIBILITY_FOCUS to null)
        }
        
        if (hasOnClick || hasClickFallbackAction) {
            // ArkUI has no dedicated Expand/Collapse/Dismiss action constants.
            // Expose CLICK and dispatch to OnClick/Expand/Collapse/Dismiss in executeAccessibilityAction.
            info.setClickable(true)
            if (isEnabled) {
                val clickDescription =
                    onClickAction?.label?.takeUnless { it.isEmpty() }
                        ?: ARKUI_ACCESSIBILITY_DEFAULT_CLICK_ACTION_DESCRIPTION
                actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CLICK to clickDescription)
            }
        }
        if (hasOnLongClick) {
            info.setLongClickable(true)
            if (isEnabled) {
                val longClickDescription =
                    onLongClickAction?.label?.takeUnless { it.isEmpty() }
                        ?: ARKUI_ACCESSIBILITY_DEFAULT_LONG_CLICK_ACTION_DESCRIPTION
                actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_LONG_CLICK to longClickDescription)
            }
        }
        (config.getOrNull(SemanticsActions.CopyText) ?: unmergedConfig.getOrNull(SemanticsActions.CopyText))
            ?.let { actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_COPY to it.label) }
        if (isEnabled) {
            (config.getOrNull(SemanticsActions.SetText) ?: unmergedConfig.getOrNull(SemanticsActions.SetText))
                ?.let { actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SET_TEXT to it.label) }
            (config.getOrNull(SemanticsActions.CutText) ?: unmergedConfig.getOrNull(SemanticsActions.CutText))
                ?.let { actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_CUT to it.label) }
            (config.getOrNull(SemanticsActions.PasteText) ?: unmergedConfig.getOrNull(SemanticsActions.PasteText))
                ?.let { if ((config.getOrNull(SemanticsProperties.Focused) ?: unmergedConfig.getOrNull(SemanticsProperties.Focused)) == true) actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_PASTE to it.label) }
            (config.getOrNull(SemanticsActions.SetSelection) ?: unmergedConfig.getOrNull(SemanticsActions.SetSelection))
                ?.let {
                actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SELECT_TEXT to it.label)
                actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SET_CURSOR_POSITION to it.label)
            }
        }
        // Material Slider 通常只有 SetProgress + range，无 ScrollBy；仍须声明 SCROLL_*，读屏才会把竖滑映射到与 execute 一致的调值。
        if (isAdjustableProgressNode && isEnabled) {
            if (actions.none { it.first == ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_FORWARD }) {
                actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_FORWARD to null)
            }
            if (actions.none { it.first == ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_BACKWARD }) {
                actions.add(ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_BACKWARD to null)
            }
        }
        info.setOperationActions(actions)

        // Only announce explicit action labels, identifying click and long-click separately.
        val semanticsErrorForHint = config.getOrNull(SemanticsProperties.Error)
        if (
            semanticsErrorForHint == null &&
                isEnabled &&
                (hasOnClick || hasClickFallbackAction || hasOnLongClick)
        ) {
            val hintParts = mutableListOf<String>()
            if (hasOnClick || hasClickFallbackAction) {
                val clickHint =
                    onClickAction?.label?.takeUnless { it.isBlank() }
                        ?: expandAction?.label?.takeUnless { it.isBlank() }
                        ?: collapseAction?.label?.takeUnless { it.isBlank() }
                        ?: dismissAction?.label?.takeUnless { it.isBlank() }
                clickHint?.let {
                    hintParts.add("${ARKUI_ACCESSIBILITY_DEFAULT_CLICK_ACTION_DESCRIPTION}:$it")
                }
            }
            if (hasOnLongClick) {
                onLongClickAction
                    ?.label
                    ?.takeUnless { it.isBlank() }
                    ?.let {
                        hintParts.add(
                            "${ARKUI_ACCESSIBILITY_DEFAULT_LONG_CLICK_ACTION_DESCRIPTION}:$it"
                        )
                    }
            }
            if (hintParts.isNotEmpty()) {
                val hintStr = hintParts.joinToString("，")
                // Enable screen-reader announcement of the non-empty action hint.
                info.setIsHint(true)
                info.setHintText(hintStr)
            }
        }

        // kLog.d("ComposeA11y:", "populateInfo id=$id parentId=$parentId type=$type isA11yGroup=$isA11yGroup actions=${actions.map { it.first }} children=${childIds.toList()} text=$textVal rect=$adjustedBounds")
    }

    internal fun onSemanticsChange() {
        // Inspect-only: keep Find* cache fresh without Full event/focus hot path.
        if (structureQueryEnabled && !accessibilityEnabled) {
            currentSemanticsNodesInvalidated = true
            sortedNodesPool = null
            return
        }
        if (!accessibilityEnabled) return
        
        lastLayoutActivityTimeMs = nowMs
        
        currentSemanticsNodesInvalidated = true
        sortedNodesPool = null // CRITICAL: Invalidate navigation cache
        accessibilityJob?.cancel()
        accessibilityJob = coroutineScope.launch {
            delay(A11Y_TIME_DEBOUNCE_MS)
            checkForSemanticsChanges()
        }
    }

    private fun formatSemanticsIdsForContentDiag(
        ids: Collection<Int>,
        map: Map<Int, SemanticsNodeWithAdjustedBounds>,
        limit: Int,
    ): String {
        if (ids.isEmpty()) return ""
        return ids.take(limit).joinToString(",") { id ->
            val w = map[id] ?: return@joinToString "$id:?"
            val n = w.semanticsNode
            val tags = buildList {
                if (isTransientAnnouncementSurface(n)) add("transient")
                if (n.unmergedConfig.contains(SemanticsProperties.IsDialog)) add("dialog")
                n.config.getOrNull(SemanticsProperties.Role)?.let { add(it.toString()) }
                if (n.unmergedConfig.getOrNull(SemanticsProperties.PaneTitle) != null) add("paneTitle")
                if (n.unmergedConfig.getOrNull(SemanticsProperties.LiveRegion) != null) add("liveRegion")
            }
            val t = tags.joinToString("|").ifEmpty { "sem" }
            "$id($t)"
        } + if (ids.size > limit) ",+${ids.size - limit}more" else ""
    }

    private fun logPageContentIncrementalDiag(
        phase: String,
        previousSemanticsSnapshot: Map<Int, SemanticsNodeWithAdjustedBounds>,
        newTree: Map<Int, SemanticsNodeWithAdjustedBounds>,
        addedIds: Set<Int>,
        removedIds: Set<Int>,
        changedRoots: Set<Int>,
        transientOnlySnackBarAdd: Boolean,
        extra: String = "",
    ) {
        if (!COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) return
        val addedStr = formatSemanticsIdsForContentDiag(addedIds, newTree, 16)
        val removedStr = formatSemanticsIdsForContentDiag(removedIds, previousSemanticsSnapshot, 16)
        val rootsStr = changedRoots.take(20).joinToString(",")
        kLog.d(
            "ComposeA11y:",
            "PAGE_CONTENT_DIAG phase=$phase prevSize=${previousSemanticsSnapshot.size} newSize=${newTree.size} " +
                "added(n=${addedIds.size})[$addedStr] removed(n=${removedIds.size})[$removedStr] " +
                "changedRoots(n=${changedRoots.size})[$rootsStr] transientOnlySnackBarAdd=$transientOnlySnackBarAdd $extra",
        )
    }

    private fun checkForSemanticsChanges(forceInitialFocus: Boolean = false) {
        if (!accessibilityEnabled && !forceInitialFocus) return
        val rootId = semanticsOwner.rootSemanticsNode.id
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d(
                "ComposeA11y:",
                "checkForSemanticsChanges: rootId=$rootId, needsInitialFocus=$needsInitialFocus, " +
                    "forceInitialFocus=$forceInitialFocus, previousTreeSize=${_previousSemanticsNodes?.size}",
            )
        }
        
        if (_previousSemanticsNodes == null) {
            val snapshot = semanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap()
            adoptSemanticsNodesSnapshot(snapshot)
            _previousSemanticsNodes = snapshot
            currentSemanticsNodesInvalidated = false

            // isStableScanning=true 表示正处于 stableScanJob 中间迭代轮（尚未确定赢家）。
            // 此时仅同步快照，绝不发任何 FOCUSED/PAGE_CONTENT_UPDATE 事件，
            // 否则 ArkUI 的 GAIN action 写入的 accessibilityFocusedId（可能是另一实例的 title）
            // 会被反复确认，造成多实例焦点振荡。最终调用时 isStableScanning 会被暂时重置为 false。
            if (isStableScanning) {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "checkForSemanticsChanges [null branch, isStableScanning=true]: snapshot synced, skipping focus events")
                }
                return
            }

            // 如果不是落焦赢家，仅静默同步快照，绝不发送 PAGE_CONTENT_UPDATE / FOCUSED 事件。
            // 否则在多实例页面加载时，多个实例轮流发送 2048 事件会导致读屏焦点频繁跳变。
            // P0 FIX: Overlay (Dialog/Popup) 必须允许触发首帧落焦，即便它不是全局 structural winner。
            // P1 FIX: 旋转等导致的缓存失效场景，若当前已持有焦点，必须允许通过以执行“坐标修正”落焦。
            // P2 FIX: 多实例内部跳转场景，若当前正处于导航挂起状态，必须允许通过。
            val isWinner = SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)
            if (!isWinner && !isOverlayMediator && accessibilityFocusedId == -1 && !isNavigationPending) {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "checkForSemanticsChanges [null branch, authorized=false, no_focus]: snapshot synced, skipping focus events")
                }
                clearStaleLocalAccessibilityFocusForInactiveEmbed("null_branch_non_navigation_winner")
                return
            }
            val now = nowMs
            val dtMsSinceLayoutChange = now - lastLayoutActivityTimeMs
            val isLikelyLayoutTransient = dtMsSinceLayoutChange < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS
            val hadFocusBeforeRebuild = accessibilityFocusedId > 0
            val keepFocusId = if (hadFocusBeforeRebuild && (accessibilityFocusedId in snapshot || isLikelyLayoutTransient)) {
                accessibilityFocusedId
            } else {
                -1
            }

            val nullBranchPageContentRequestFocusId = keepFocusId // P0 FIX: Never strip requestFocusId during cache rebuild (e.g. rotation)
            val nullBranchNowMs = nowMs
            val suppressRedundantNullBranchStructuralAndPageContent =
                lastRootPageContentUpdateSentAtMs > 0L &&
                    nullBranchNowMs - lastRootPageContentUpdateSentAtMs <
                    COMPOSE_A11Y_SUPPRESS_REDUNDANT_NULL_BRANCH_PAGE_REFRESH_MS &&
                    !isLikelyLayoutTransient // P0 FIX: Do not suppress if layout is actively changing (e.g. rotation)
            if (!suppressRedundantNullBranchStructuralAndPageContent) {
                // Major structural change (initial scan of a new layer/page)
                if (isNavigationPending || needsInitialFocus) {
                    emitMajorPageStructuralSignal(rootId)
                }
                
                val shouldEmitRoot = SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)
                // P3 FIX: Root signals (rootId=0) are HEAVY and trigger ArkUI's global DFS focus recovery.
                // We must ONLY use them during actual navigation transitions.
                // For all other cases (including rotation), use TARGETED signals to prevent focus jumping to the title.
                val forceTargeted = !isNavigationPending && keepFocusId > 0
                
                if (shouldEmitRoot && !forceTargeted) {
                    sendEvent(
                        rootId,
                        ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
                        requestFocusId = nullBranchPageContentRequestFocusId,
                    )
                } else if (keepFocusId > 0) {
                    // P0 FIX: 临时清零 accessibilityFocusedId，使 createNodeInfo 生成 action:{64}。
                    // 若保留 accessibilityFocusedId=keepFocusId，PAGE_CONTENT_UPDATE 里的节点信息会携带
                    // hasAccessibilityFocus:true, action:{128}，读屏软件收到后在旋转期间会触发强制重置。
                    val savedForPageContent = accessibilityFocusedId
                    accessibilityFocusedId = -1
                    sendEvent(
                        keepFocusId,
                        ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
                        requestFocusId = nullBranchPageContentRequestFocusId,
                    )
                    accessibilityFocusedId = savedForPageContent
                }
            } else if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE || COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "checkForSemanticsChanges [null]: skip redundant emitMajor+root PAGE_CONTENT " +
                        "dtMsSinceLastRoot2048=${nullBranchNowMs - lastRootPageContentUpdateSentAtMs}",
                )
            }

            if (keepFocusId > 0 && SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                // 宿主已在 GAIN 风暴中落焦时，首帧 null 分支再发一次 FOCUSED 会叠读 title（1.log ~607）。
                // P0 FIX: 旋转等大面积重排时，强行拉回焦点。
                if (isLikelyLayoutTransient || !shouldSuppressCoalescedRepeatFocused(keepFocusId)) {
                    // P0 FIX: Temporarily unset focus ID to bypass ArkUI native redundant event filter!
                    val savedFocusId = accessibilityFocusedId
                    accessibilityFocusedId = -1
                    sendEvent(
                        keepFocusId, 
                        ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED
                    )
                    accessibilityFocusedId = savedFocusId
                } else if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                    kLog.w(
                        "ComposeA11y:",
                        "checkForSemanticsChanges [null]: skip restore FOCUSED id=$keepFocusId " +
                            "(shouldSuppressCoalescedRepeatFocused; CLEAR+resync still sends when lastSent==-1)",
                    )
                }
            } else if (hadFocusBeforeRebuild && keepFocusId == -1) {
                // 旧焦点已失效（非布局剧变，且确实不在新快照中）：
                // 清除失效的旧 ID，触发初始候选搜索，避免焦点居无所之地职接丢失。
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "Config rebuild: old focusId=$accessibilityFocusedId not in new snapshot, triggering initial focus search")
                }
                accessibilityFocusedId = -1
                needsInitialFocus = true
            }
            
            // Focus logic:
            // 1. If forceInitialFocus is true (called by stable scan job), always focus.
            // 2. If needsInitialFocus is true AND keepFocusId==-1 (no existing focus to restore).
            // NOTE: When keepFocusId > 0, we already restored the existing focus above.
            //       Do NOT run initial focus search in that case, or it would overwrite the restoration.
            if (keepFocusId == -1 && (forceInitialFocus || (needsInitialFocus && !skipInitialFocusOnNextScan))) {
                val candidate = findInitialFocusCandidate(semanticsOwner.rootSemanticsNode)
                if (candidate != null) {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "checkForSemanticsChanges [Initial]: setting focus to id=${candidate.id}")
                    }
                    val skipInitialBroadcast =
                        COMPOSE_A11Y_SKIP_REDUNDANT_INITIAL_FOCUS_WHEN_ALREADY_FOCUSED &&
                            !forceInitialFocus &&
                            accessibilityFocusedId == candidate.id
                    if (skipInitialBroadcast) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w(
                                "ComposeA11y:",
                                "checkForSemanticsChanges [Initial]: skip sendFullPageRefreshEvents " +
                                    "(accessibilityFocusedId already=${candidate.id}, host pre-landed)",
                            )
                        }
                        if (COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED) {
                            hostStaleRegainSuppressedIdsThisRefresh.clear()
                        }
                    } else {
                        // Path Anchor: Ensure ArkUI knows the path from root to candidate
                        sendPathUpdate(candidate.id)
                        // null 分支若已发或未发但短时内刚有过根 2048（suppress），均不再发第二次 PAGE_STATE(32)；
                        // suppress 时根 2048 已由 requestIdentityRefresh 发过，再发根 2048(requestFocus) 易叠读 title。
                        if (suppressRedundantNullBranchStructuralAndPageContent &&
                            COMPOSE_A11Y_INITIAL_FOCUS_LIGHTWEIGHT_AFTER_REDUNDANT_NULL_SUPPRESS
                        ) {
                            val staleSet = hostStaleRegainSuppressedIdsThisRefresh
                            val skipFocusedAfterStaleRegain =
                                COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED &&
                                    staleSet.isNotEmpty() &&
                                    (
                                        COMPOSE_A11Y_LIGHTWEIGHT_INITIAL_SKIP_FOCUSED_WHEN_ANY_STALE_REGAIN ||
                                            candidate.id in staleSet
                                    )
                            if (!skipFocusedAfterStaleRegain) {
                                sendEvent(
                                    candidate.id,
                                    ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED,
                                )
                            } else if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                                kLog.w(
                                    "ComposeA11y:",
                                    "checkForSemanticsChanges [Initial]: skip FOCUSED id=${candidate.id} " +
                                        "staleSet=$staleSet anyStale=" +
                                        COMPOSE_A11Y_LIGHTWEIGHT_INITIAL_SKIP_FOCUSED_WHEN_ANY_STALE_REGAIN,
                                )
                            }
                            if (skipFocusedAfterStaleRegain) {
                                markInternalAccessibilityFocusAssigned()
                            }
                        } else {
                            sendFullPageRefreshEvents(
                                requestFocusId = candidate.id,
                                isMajorPageStateChange = false,
                            )
                        }
                        if (COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED) {
                            hostStaleRegainSuppressedIdsThisRefresh.clear()
                        }
                        accessibilityFocusedId = candidate.id
                    }
                    pendingInitialFocusId = candidate.id
                    needsInitialFocus = false
                    skipInitialFocusOnNextScan = false
                    
                    navigationProtectionJob?.cancel()
                    navigationProtectionJob = coroutineScope.launch {
                        delay(1200)
                        
                        if (pendingInitialFocusId != -1 && accessibilityFocusedId != pendingInitialFocusId) {
                            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                                kLog.d("ComposeA11y:", "[CORRECTION PULSE] Re-forcing focus to id=$pendingInitialFocusId (current drifted to $accessibilityFocusedId)")
                            }
                            sendPathUpdate(pendingInitialFocusId)
                            sendFullPageRefreshEvents(requestFocusId = pendingInitialFocusId, isMajorPageStateChange = false)
                            accessibilityFocusedId = pendingInitialFocusId
                        }

                        isNavigationPending = false
                        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.setActiveNavigationMediator(null)
                        isFocusPreLocked = false
                        pendingInitialFocusId = -1
                        if (COMPOSE_A11Y_INTERNAL_DIAG) {
                            kLog.d("ComposeA11y:", "Navigation protection window CLOSED")
                        }
                    }
                } else {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "checkForSemanticsChanges [Initial]: no candidate found yet.")
                    }
                }
            }
            return
        }
        val newTree = semanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap()
        val previousSemanticsSnapshot = _previousSemanticsNodes!!
        val addedIds = newTree.keys - previousSemanticsSnapshot.keys
        val removedIds = previousSemanticsSnapshot.keys - newTree.keys
        // 必须在 PaneTitle 判定**之前**登记：若后续因 PaneTitle/路由提前 return，仍保留 tracked 供 dismiss 帧求交。
        val snackBarAnnounceInsertPreNav =
            COMPOSE_A11Y_TRANSIENT_PANE_ANNOUNCE_ONLY &&
                removedIds.isEmpty() &&
                addedIds.isNotEmpty() &&
                isAddedSubtreeUnderTransientSnackBarHosts(newTree, addedIds)
        if (snackBarAnnounceInsertPreNav) {
            transientSnackBarTrackedSemanticsIds.addAll(addedIds)
        }
        val snackbarTrackedIdsAtFrameStart = transientSnackBarTrackedSemanticsIds.toSet()
        val transientSnackBarSubtreeRemovedForPaneTitle =
            removedIds.any { it in snackbarTrackedIdsAtFrameStart }
        /** 本帧移除的语义 id 是否全部属于此前登记的 Snackbar 子树（用于实验性抑制根级 2048）。 */
        val transientSnackBarTrackedSubtreeRemovalOnly =
            COMPOSE_A11Y_TRANSIENT_SNACKBAR_DISMISS_SUPPRESS_ROOT_PAGE_CONTENT &&
                COMPOSE_A11Y_TRANSIENT_PANE_ANNOUNCE_ONLY &&
                removedIds.isNotEmpty() &&
                removedIds.all { it in snackbarTrackedIdsAtFrameStart }
        val removedSubtreeSnackBarHostHeuristic =
            removedSubtreeContainedTransientSnackBarHost(removedIds, previousSemanticsSnapshot)

        // P0 FIX: Skip re-entrant navigation detection during stable scanning
        if (isStableScanning) {
            if (removedIds.isNotEmpty()) {
                transientSnackBarTrackedSemanticsIds.removeAll(removedIds)
            }
            adoptSemanticsNodesSnapshot(newTree)
            _previousSemanticsNodes = newTree
            currentSemanticsNodesInvalidated = false
            return
        }

        // 1. Precise route detection: IsRouteNode + optional NavBackStackEntry id (stable across id reuse)
        val oldRouteSigs = OhosRouteSurfaceSignatures.fromAccessibilityTree(previousSemanticsSnapshot)
        val newRouteSigs = OhosRouteSurfaceSignatures.fromAccessibilityTree(newTree)
        val routeNodesChanged =
            oldRouteSigs != newRouteSigs && (oldRouteSigs.isNotEmpty() || newRouteSigs.isNotEmpty())
        
        var pageNavigationDetected = false
        if (routeNodesChanged) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "Page navigation detected via IsRouteNode / route signatures ($oldRouteSigs -> $newRouteSigs)")
            }
            pageNavigationDetected = true
        } else {
            // Fallback: detect via PaneTitle changes.
            // NOTE: changeRate heuristic (> 0.5f) was intentionally removed — LazyList scroll with
            // two-finger swipe causes 50%+ node churn (lazy composition add/remove) which was
            // falsely detected as page navigation, resetting focus to the default first item.
            // IsRouteNode covers all Compose Navigation cases; PaneTitle covers manually annotated screens.
            //
            // Snackbar 消失时移除 transient 子树，树上其它带 PaneTitle 的节点（如本地化「提醒」）会与
            // [previousPaneTitle] 形成假差异，误触整段导航 stable scan → 焦点落到 TopBar Back。
            //
            // 退场可能分两帧：先出现 PaneTitle/合并语义抖动而 **removedIds 仍为空**（prev/new 同 key 数），
            // 此时 tracked 仍非空；仅靠 removedIds∩tracked 不足以 skip。此处已在 route 未变的 else 分支内，
            // 在「仍有登记的 Snackbar 子树且无增删 key」时暂时屏蔽 PaneTitle 回退。
            val skipPaneTitleDueToTrackedSnackBarIdleChurn =
                snackbarTrackedIdsAtFrameStart.isNotEmpty() &&
                    removedIds.isEmpty() &&
                    addedIds.isEmpty()
            val skipPaneTitleNavDueToTransientRemoval =
                removedSubtreeSnackBarHostHeuristic ||
                    transientSnackBarSubtreeRemovedForPaneTitle ||
                    skipPaneTitleDueToTrackedSnackBarIdleChurn
            if (skipPaneTitleNavDueToTransientRemoval) {
                if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "PAGE_CONTENT_DIAG skip PaneTitle pageNavigation: snackbar subtree removed " +
                            "(removedIds=$removedIds, hostHeuristic=$removedSubtreeSnackBarHostHeuristic, " +
                            "trackedSubtree=$transientSnackBarSubtreeRemovedForPaneTitle, " +
                            "idleChurnWhileTracked=$skipPaneTitleDueToTrackedSnackBarIdleChurn)",
                    )
                }
            } else {
                val now = nowMs
                val isLikelyLayoutTransient = (now - lastLayoutActivityTimeMs < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS)
                
                for (id in newTree.keys) {
                    val node = newTree[id]?.semanticsNode ?: continue
                    // SnackbarHost 等：PaneTitle + LiveRegion 且非 Dialog，不得触发「整页路由」判定。
                    if (isTransientAnnouncementSurface(node)) continue
                    val currentPaneTitle = node.unmergedConfig.getOrNull(SemanticsProperties.PaneTitle)
                    val prevTitle = previousPaneTitle
                    if (currentPaneTitle != null && currentPaneTitle.toString() != prevTitle) {
                        if (isLikelyLayoutTransient) {
                            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                                kLog.d("ComposeA11y:", "PaneTitle changed during layout transient, suppressing navigation detection to avoid focus jump. Title: '$currentPaneTitle'")
                            }
                            // Update the title cache but do NOT trigger pageNavigationDetected
                            previousPaneTitle = currentPaneTitle.toString()
                            continue
                        }

                        if (COMPOSE_A11Y_INTERNAL_DIAG) {
                            kLog.d("ComposeA11y:", "Page navigation detected via PaneTitle change: '$currentPaneTitle'")
                        }
                        previousPaneTitle = currentPaneTitle.toString()
                        pageNavigationDetected = true
                        break
                    }
                }
            }
        }

        // 在 PaneTitle / 路由判定之后再 prune，避免同一轮或紧挨着的两次 check 中先 removeAll 导致 dismiss 帧 tracked 已空。
        if (removedIds.isNotEmpty()) {
            transientSnackBarTrackedSemanticsIds.removeAll(removedIds)
        }
        
        // If page navigation detected, trigger full refresh
        if (pageNavigationDetected) {
            val oldFocusId = accessibilityFocusedId
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "Navigation detected, currentFocusId=$oldFocusId, isNavigationPending=$isNavigationPending")
            }

            // 仅在 oldRouteSigs 不为空（即非冷启动/首次加载路由）时夺权，防止多实例初次加载时轮流夺权导致抢焦点
            if (oldRouteSigs.isNotEmpty()) {
                SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.setActiveNavigationMediator(this)
            }

            // P0 FIX: Update Focus History (A-B-A)
            if (oldRouteSigs.isNotEmpty()) {
                // If the new signature is a subset of a previous one, it's a "BACK" navigation
                val backIndex = routeFocusHistory.indexOfLast { it.first == newRouteSigs }
                if (backIndex != -1) {
                    val history = routeFocusHistory[backIndex]
                    lastFocusedIdBeforeNavigation = history.second
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "Navigation BACK detected, restoring history focusId=$lastFocusedIdBeforeNavigation")
                    }
                    // Truncate stack to the back point
                    while (routeFocusHistory.size > backIndex) {
                        routeFocusHistory.removeLast()
                    }
                } else {
                    // Forward navigation - push current focus to history
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "Navigation FORWARD detected, saving focusId=$oldFocusId for signature=$oldRouteSigs")
                    }
                    routeFocusHistory.addLast(oldRouteSigs to oldFocusId)
                    if (routeFocusHistory.size > 20) routeFocusHistory.removeFirst()
                    lastFocusedIdBeforeNavigation = -1
                }
            }

            if (!SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "Navigation detected [non-owner main, multi-scene with heuristic owner]: " +
                            "sync snapshot only, skip PAGE_STATE/stableScan " +
                            "(hostArkUIViewControllerId=$hostArkUIViewControllerId, authorized=false)",
                    )
                }
                adoptSemanticsNodesSnapshot(newTree)
                _previousSemanticsNodes = newTree
                currentSemanticsNodesInvalidated = false
                skipInitialFocusOnNextScan = true
                clearStaleLocalAccessibilityFocusForInactiveEmbed("page_navigation_non_emitting_mediator")
                return
            }

            // 页面跳转判定：只发一次 PAGE_STATE_UPDATE
            sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE)
            
            // OR we just landed a focus (within 1s), SUPPRESS the reset signals 
            // to avoid wiping the focus ring that was just set up.
            // Use high-precision timing (ms)
            val isInLandingWindow = (nowMs - lastNavigationLandingTime < 1000)
            
            if (!isNavigationPending && !isInLandingWindow) {
                isNavigationPending = true // Block system-initiated focus immediately
                
                if (isFocusPreLocked && oldFocusId != -1) {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "Preserving pre-locked focusId=$oldFocusId during navigation detected in scan")
                    }
                } else {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "SOFT NUKE - keeping focus alive as ghost during transition")
                    }
                    // forceClearFocus() // SOFT NUKE: Do not clear focus globally, let it ghost-fail in findNodeById
                }
                
                if (isNavigationPending) {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "Navigation reset signals SUPPRESSED (Soft Nuke for protection window)")
                    }
                } else {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "NUKE system focus clear - pending navigation with no pre-locked candidate")
                    }
                    
                    // HARD CLEAR: If we have an existing focused ID, explicitly tell the system it's GONE 
                    // before we transition. This prevents the "Ghost Focus" ring from staying at the old position.
                    if (accessibilityFocusedId != -1) {
                        if (COMPOSE_A11Y_INTERNAL_DIAG) {
                            kLog.d("ComposeA11y:", "HARD CLEAR for previous focused id=$accessibilityFocusedId")
                        }
                        sendEvent(accessibilityFocusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
                    }
                    
                    clearFocusedFocusAccessibilityNode()
                }
            } else {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "Navigation reset signals SUPPRESSED due to pending landing sequence")
                }
            }

            skipInitialFocusOnNextScan = true
            
            // CRITICAL: Synchronize the snapshots IMMEDIATELY so any subsequent 
            // findNodeById or search calls from NDK hit the new tree.
            adoptSemanticsNodesSnapshot(newTree)
            _previousSemanticsNodes = newTree
            currentSemanticsNodesInvalidated = false
            
            requestIdentityRefresh(requestFocusId = oldFocusId, emitPageStateUpdate = false)
            
            // Stage 2: Steady Capture Scan
            // Repeatedly scan until tree size stabilizes and a valid focus candidate is found
            stableScanJob?.cancel()
            stableScanJob = coroutineScope.launch {
                isStableScanning = true
                try {
                    var retryCount = 0
                    var lastTreeSize = -1
                    while (retryCount < 5) {
                        delay((150 + retryCount * 50).toLong())
                        val currentSize = semanticsOwner.countSemanticsNodesInHierarchy()
                        if (COMPOSE_A11Y_INTERNAL_DIAG) {
                            kLog.d("ComposeA11y:", "Stable scan retry=$retryCount size=$currentSize lastSize=$lastTreeSize")
                        }
                        
                        val isSizeStable = currentSize > 0 && kotlin.math.abs(currentSize - lastTreeSize) < (lastTreeSize * 0.05).toInt().coerceAtLeast(1)
                        val candidate = if (isSizeStable) findInitialFocusCandidate(semanticsOwner.rootSemanticsNode) else null
                        
                        // Persistent Hunting: even if size is stable, if we can't find a candidate, keep hunting
                        if (isSizeStable && (candidate != null || retryCount >= 4)) {
                            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                                kLog.d("ComposeA11y:", "Tree stabilized (size=$currentSize, candidate=${candidate?.id}). Atomic sync.")
                            }
                            
                            // Stage 3: Atomic Reset & External Signal
                            // P1 Fix: Only call onNavigationStable once after delay
                            delay(A11Y_TIME_SHORT_MS)

                            val dfsCandidateId = candidate?.id ?: -1
                            val targetFocusId =
                                if (dfsCandidateId > 0) {
                                    resolveStableLandingFocusIdPreferCurrent(dfsCandidateId)
                                } else {
                                    -1
                                }
                            if (targetFocusId != -1) {
                                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                                    kLog.d(
                                        "ComposeA11y:",
                                        "STABLE LANDING trigger for id=$targetFocusId (dfsCandidate=$dfsCandidateId)",
                                    )
                                }
                                onNavigationStable.invoke(targetFocusId)
                            }
                            
                            // Final push: 只有当前 mediator 被授权为「导航发射者」时，才执行 forceInitialFocus。
                            // 多实例场景中非活跃 mediator 仅做快照同步，不发 FOCUSED 事件，
                            // 从而消除 N 个实例轮流抢焦点的震荡问题。
                            isStableScanning = false
                            val shouldEmitRoot = SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this@AccessibilityMediator)
                            if (shouldEmitRoot) {
                                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                                    kLog.d("ComposeA11y:", "stableScan: authorized instance, proceeding with forceInitialFocus")
                                }
                                checkForSemanticsChanges(forceInitialFocus = true)
                            } else {
                                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                                    kLog.d("ComposeA11y:", "stableScan: non-authorized instance, syncing snapshot only")
                                }
                                clearStaleLocalAccessibilityFocusForInactiveEmbed("stable_scan_non_navigation_winner")
                                // 仅同步快照，不触发落焦
                                checkForSemanticsChanges(forceInitialFocus = false)
                            }
                            break
                        }
                        
                        lastTreeSize = currentSize
                        checkForSemanticsChanges() // Keep snapshots updated quietly
                        retryCount++
                    }
                } finally {
                    isStableScanning = false
                }
            }
            return  
        }
        
        val changedRoots = diffSemanticsTrees(previousSemanticsSnapshot, newTree, rootId)
        val transientOnlySnackBarAdd =
            COMPOSE_A11Y_TRANSIENT_PANE_ANNOUNCE_ONLY &&
                removedIds.isEmpty() &&
                addedIds.isNotEmpty() &&
                isAddedSubtreeUnderTransientSnackBarHosts(newTree, addedIds)
        logPageContentIncrementalDiag(
            phase = "after_diff",
            previousSemanticsSnapshot = previousSemanticsSnapshot,
            newTree = newTree,
            addedIds = addedIds,
            removedIds = removedIds,
            changedRoots = changedRoots,
            transientOnlySnackBarAdd = transientOnlySnackBarAdd,
            extra = "pageNavigationDetected=false",
        )
        for (id in addedIds) {
            val node = newTree[id]!!.semanticsNode
            if (node.unmergedConfig.getOrNull(SemanticsProperties.PaneTitle) != null) {
                if (COMPOSE_A11Y_TRANSIENT_PANE_ANNOUNCE_ONLY && isTransientAnnouncementSurface(node)) {
                    val announceText = collectSubtreeTextForAnnounce(node)
                    if (announceText.isNotEmpty()) {
                        previousLiveRegionText[id] = announceText
                        sendEvent(
                            id,
                            ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ANNOUNCE_FOR_ACCESSIBILITY,
                            announceText = announceText,
                        )
                    }
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d(
                            "ComposeA11y:",
                            "transient PaneTitle+LiveRegion id=$id: ANNOUNCE only (skip PAGE_STATE/FOCUSED-toast)",
                        )
                    }
                    break
                }
                
                // P1 Fix: Only assert focus on a "new" title if we are actually navigating (navigation pending)
                // or if we have no valid focus to restore. This prevents stealing focus during rotation.
                val isNavigating = isNavigationPending || needsInitialFocus
                if (isNavigating || accessibilityFocusedId <= 0) {
                    // P1 Fix: Ensure PaneTitle identification carries requestFocusId
                    // Use PAGE_CONTENT_UPDATE instead of PAGE_STATE_UPDATE even for primary instance
                    // to avoid ArkUI's native host title (e.g. "Compose-Skia") fighting with internal title.
                    sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = id)
                    sendEvent(id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                    
                    accessibilityFocusedId = id
                    needsInitialFocus = false
                }
                break
            }
        }
        // 增量变更：只发**一次**根级 PAGE_CONTENT，避免对每个 changedRoot 各发一条导致 NDK/读屏在短窗口内收到几十条相同语义更新（日志里同 id 连发）。
        // 带上当前读屏焦点 requestFocusId，避免宿主在「整页内容更新」后默认把焦点落到 DFS 序靠前的 TopBar Back。
        if (changedRoots.isNotEmpty()) {
            val now = nowMs
            val dtMsSinceLayoutChange = now - lastLayoutActivityTimeMs
            val isLikelyLayoutTransient = dtMsSinceLayoutChange < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS
            val hadFocusBeforeRebuild = accessibilityFocusedId > 0
            val keepFocusId = if (hadFocusBeforeRebuild && (accessibilityFocusedId in newTree || isLikelyLayoutTransient)) {
                accessibilityFocusedId
            } else {
                -1
            }
            val isPureGeometry = addedIds.isEmpty() && removedIds.isEmpty()
            val nowMs = nowMs
            if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "PAGE_CONTENT_DIAG branch_select keepFocusId=$keepFocusId isPureGeometry=$isPureGeometry " +
                        "suppressRootUntil=${temporarilySuppressRootPageContentUpdateUntilMs > nowMs} nowMs=$nowMs",
                )
            }

            if (transientOnlySnackBarAdd) {
                if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                    kLog.d("ComposeA11y:", "PAGE_CONTENT_DIAG emit branch=transient_only_snackbar_add PAGE_CONTENT on focus subtree only")
                }
                transientSnackBarTrackedSemanticsIds.addAll(addedIds)
                adoptSemanticsNodesSnapshot(newTree)
                _previousSemanticsNodes = newTree
                currentSemanticsNodesInvalidated = false
                if (keepFocusId > 0) {
                    sendEvent(keepFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = keepFocusId)
                }
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "transient-only snackbar add: suppressed root PAGE_CONTENT/FOCUSED churn")
                }
            } else if (
                transientSnackBarTrackedSubtreeRemovalOnly &&
                    keepFocusId > 0 &&
                    keepFocusId in newTree
            ) {
                if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "PAGE_CONTENT_DIAG emit branch=transient_tracked_snackbar_dismiss " +
                            "PAGE_CONTENT id=$keepFocusId only (no root 2048), removedIds=$removedIds",
                    )
                }
                adoptSemanticsNodesSnapshot(newTree)
                _previousSemanticsNodes = newTree
                currentSemanticsNodesInvalidated = false
                sendEvent(keepFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = keepFocusId)
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "transient tracked snackbar dismiss: suppressed root PAGE_CONTENT, subtree PAGE_CONTENT id=$keepFocusId",
                    )
                }
            } else if (nowMs < temporarilySuppressRootPageContentUpdateUntilMs && keepFocusId > 0) {
                if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                    kLog.d("ComposeA11y:", "PAGE_CONTENT_DIAG emit branch=post_click_suppress_window PAGE_CONTENT id=$keepFocusId")
                }
                // 重点修复：用户刚点击过组件（如双击 Switch），本地重绘引起的 changedRoots 极易触发 ArkUI 的整页焦点清除机制（自动聚焦 TopBar Back）。
                // 为了保住焦点，在保护期内拦截对长辈节点的广播，直接只向当前焦点发送更新即可。
                // CRITICAL: Update cache BEFORE sending events
                adoptSemanticsNodesSnapshot(newTree)
                _previousSemanticsNodes = newTree
                currentSemanticsNodesInvalidated = false
                
                sendEvent(keepFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = keepFocusId)
                sendEvent(keepFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
            } else if (isPureGeometry && keepFocusId > 0) {
                if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                    kLog.d("ComposeA11y:", "PAGE_CONTENT_DIAG emit branch=pure_geometry PAGE_CONTENT id=$keepFocusId")
                }
                // 纯边界微调，完全不向长辈节点派发 PAGE_CONTENT
                // CRITICAL: Update cache BEFORE sending events
                adoptSemanticsNodesSnapshot(newTree)
                _previousSemanticsNodes = newTree
                currentSemanticsNodesInvalidated = false
                
                sendEvent(keepFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = keepFocusId)
            } else {
                // Fix: LazyGrid/LazyList two-finger scroll causes the focused item to leave
                // the viewport, making its adjustedBounds become 0x0.
                // Sending ACCESSIBILITY_FOCUSED to a 0x0 node causes ArkUI to re-query it,
                // find invalid bounds, and trigger its built-in recovery (→ DFS-first node = Title).
                val focusedWrapper = keepFocusId.takeIf { it > 0 }?.let { newTree[it] }
                val focusBoundsValid = focusedWrapper?.adjustedBounds?.let {
                    it.width > 1f && it.height > 1f
                } ?: false

                if (keepFocusId > 0 && !focusBoundsValid && focusedWrapper != null) {
                    if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                        kLog.d("ComposeA11y:", "PAGE_CONTENT_DIAG emit branch=scrolled_off_invalid_bounds keepFocusId=$keepFocusId")
                    }
                    // Focused item scrolled off screen. Find nearest visible alternative
                    // within the same scroll container using spatial proximity.
                    // CRITICAL: Update cache BEFORE sending events
                    adoptSemanticsNodesSnapshot(newTree)
                    _previousSemanticsNodes = newTree
                    currentSemanticsNodesInvalidated = false
                    
                    val nearestVisible = findNearestVisibleAlternativeInTree(
                        newTree, keepFocusId, previousSemanticsSnapshot
                    )
                    if (nearestVisible != null) {
                        val nearId = nearestVisible.semanticsNode.id
                        val nearText = nearestVisible.semanticsNode.config
                            .getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: ""
                        if (COMPOSE_A11Y_INTERNAL_DIAG) {
                            kLog.d(
                                "ComposeA11y:",
                                "scrolled-off focus fix: node $keepFocusId(0x0) -> nearest visible $nearId(\"$nearText\")",
                            )
                        }
                        if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                            kLog.d(
                                "ComposeA11y:",
                                "PAGE_CONTENT_DIAG emit branch=scrolled_off_nearest_subtree_only " +
                                    "PAGE_CONTENT id=$nearId requestFocusId=$nearId + FOCUSED (no root 2048; 1.log root+requestFocus 后与宿主异步 CLEAR 1373 打架 → GAIN title)",
                            )
                        }
                        accessibilityFocusedId = nearId
                        sendEvent(nearId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = nearId)
                        sendEvent(nearId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                        markInternalAccessibilityFocusAssigned()
                        // 与 GAIN_ACCESSIBILITY_FOCUS 一致：Lazy 大滑后布局/clip 仍收敛，仅 FOCUSED 时宿主 rect 易滞后（绿框与节点错位）。
                        if (COMPOSE_A11Y_GAIN_FOCUSED_BOUNDS_REFRESH && !isNavigationPending) {
                            sendFocusNodeUpdateForAccessibilityBounds(nearId)
                        }
                        maybeEnsureVisibleAfterGainAccessibilityFocus(nearId)
                    } else {
                        // No visible candidate: send PAGE_CONTENT without a focus hint
                        // to avoid ArkUI's default DFS recovery jumping to Title.
                        if (COMPOSE_A11Y_INTERNAL_DIAG) {
                            kLog.d("ComposeA11y:", "scrolled-off focus fix: $keepFocusId(0x0), no visible alt, suppressing FOCUSED")
                        }
                        if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                            sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE)
                        }
                    }
                } else {
                    // LazyGrid 双指大滑：本帧 diff 里当前读屏 id 可能已在 removedIds（池化回收）中，不再出现在 newTree。
                    // 若仍走 normal_root_incremental，会对 root 发 requestFocusId=已删除 id（1.log: 1060），宿主随后
                    // CLEAR/重查失败，再 DFS 到 title。此处只同步缓存，不发增量 2048，交给下方 focus_lost 恢复链。
                    val focusedIdStillInNewTree = keepFocusId <= 0 || keepFocusId in newTree
                    if (!focusedIdStillInNewTree) {
                        if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                            kLog.d(
                                "ComposeA11y:",
                                "PAGE_CONTENT_DIAG emit branch=lazy_recycle_skip_stale_focus_id " +
                                    "keepFocusId=$keepFocusId absent newTree added=${addedIds.size} removed=${removedIds.size} — " +
                                    "skip incremental PAGE_CONTENT (avoid root requestFocus on recycled id)",
                            )
                        }
                        adoptSemanticsNodesSnapshot(newTree)
                        _previousSemanticsNodes = newTree
                        currentSemanticsNodesInvalidated = false
                    } else {
                    val semanticsChurn = addedIds.size + removedIds.size
                    val changedRootsHeavy =
                        changedRoots.size >= COMPOSE_A11Y_CHANGED_ROOTS_SUBTREE_ONLY_THRESHOLD
                    val largeIncrementalNoRootRequestFocus =
                        COMPOSE_A11Y_LARGE_INCREMENTAL_SUPPRESS_ROOT_REQUEST_FOCUS &&
                            !pageNavigationDetected &&
                            keepFocusId > 0 &&
                            keepFocusId in newTree &&
                            focusBoundsValid &&
                            (
                                semanticsChurn >= COMPOSE_A11Y_LARGE_INCREMENTAL_CHURN_THRESHOLD ||
                                    changedRootsHeavy
                            )
                    if (largeIncrementalNoRootRequestFocus) {
                        if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                            kLog.d(
                                "ComposeA11y:",
                                "PAGE_CONTENT_DIAG emit branch=large_incremental_subtree_only " +
                                    "PAGE_CONTENT id=$keepFocusId requestFocusId=$keepFocusId only " +
                                    "(no root 2048, no ACCESSIBILITY_FOCUSED; same idea as snackbar_dismiss / pure_geometry) " +
                                    "churn=$semanticsChurn (added=${addedIds.size} removed=${removedIds.size}) " +
                                    "changedRoots=${changedRoots.size} heavy=$changedRootsHeavy",
                            )
                        }
                        // 1.log：root 2048(-1)+子树 2048+FOCUSED 后仍 CLEAR(103)→GAIN(10)。根级整页刷新与对焦点再发 FOCUSED
                        // 会诱发宿主重算焦点；仅子树 2048 一条与 transient tracked snackbar dismiss 一致。
                        adoptSemanticsNodesSnapshot(newTree)
                        _previousSemanticsNodes = newTree
                        currentSemanticsNodesInvalidated = false
                        val largeIncReqFocus =
                            if (isRedundantPageContentRequestFocusForCoalescedRestore(keepFocusId)) -1 else keepFocusId
                        sendEvent(
                            keepFocusId,
                            ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
                            requestFocusId = largeIncReqFocus,
                        )
                    } else {
                        if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                            kLog.d(
                                "ComposeA11y:",
                                "PAGE_CONTENT_DIAG emit branch=normal_root_incremental root PAGE_CONTENT " +
                                    "requestFocusId=$keepFocusId (changedRoots驱动：子树内容/几何/合并边界变化)",
                            )
                        }
                        // Normal path: focused node has valid bounds, assert focus normally.
                        // CRITICAL: Update cache BEFORE sending events to ensure getSemanticsNode returns fresh bounds
                        adoptSemanticsNodesSnapshot(newTree)
                        _previousSemanticsNodes = newTree
                        currentSemanticsNodesInvalidated = false

                        val normalIncReqFocus =
                            if (keepFocusId > 0 && isRedundantPageContentRequestFocusForCoalescedRestore(keepFocusId) && !isLikelyLayoutTransient) {
                                -1
                            } else {
                                keepFocusId
                            }

                        val shouldEmitRoot = SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)
                        // P3 FIX: Similar to null branch, incremental updates should be TARGETED unless navigating.
                        val forceTargeted = !isNavigationPending && keepFocusId > 0
                        
                        if (shouldEmitRoot && !forceTargeted) {
                            sendEvent(
                                rootId,
                                ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
                                requestFocusId = normalIncReqFocus,
                            )
                        } else if (keepFocusId > 0) {
                            // Targeted update: Refreshes only the focused node, safe from global DFS jumps.
                            sendEvent(
                                keepFocusId,
                                ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE,
                                requestFocusId = keepFocusId,
                            )
                        }

                        if (keepFocusId > 0 && keepFocusId in newTree && SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                            if (!shouldSuppressCoalescedRepeatFocused(keepFocusId)) {
                                sendEvent(keepFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                            }
                        }
                    }
                    }
                }
            }
        } else {
            if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "PAGE_CONTENT_DIAG skip_incremental changedRoots empty (无 diffSemanticsTrees 根变更，不发根级 2048)，同步缓存状态",
                )
            }
            adoptSemanticsNodesSnapshot(newTree)
            _previousSemanticsNodes = newTree
            currentSemanticsNodesInvalidated = false
        }
        
        // LiveRegion Monitoring: Check if nodes with LiveRegion have changed their content
        newTree.forEach { (id, wrapper) ->
            val liveRegionMode = wrapper.semanticsNode.unmergedConfig.getOrNull(SemanticsProperties.LiveRegion) ?: return@forEach
            val currentContentText = wrapper.semanticsNode.allContentText?.trim().orEmpty()
            val previousText = previousLiveRegionText[id]
            if (currentContentText.isNotEmpty() && currentContentText != previousText) {
                previousLiveRegionText[id] = currentContentText
                // Only announce if we have seen this node before (it's a change, not an appearance)
                if (previousText != null) {
                    sendEvent(id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ANNOUNCE_FOR_ACCESSIBILITY, announceText = currentContentText)
                }
            }
        }

        // Text & Selection Monitoring: Send TEXT_UPDATE events for meaningful text-related changes
        // This helps screen readers follow cursor movement and programmatic text updates.
        changedRoots.forEach { id ->
            val newNode = newTree[id]?.semanticsNode ?: return@forEach
            val oldNode = previousSemanticsSnapshot[id]?.semanticsNode ?: return@forEach
            if (newNode.config.contains(SemanticsProperties.HideFromAccessibility) ||
                newNode.unmergedConfig.contains(SemanticsProperties.HideFromAccessibility)
            ) {
                return@forEach
            }

            val textChanged = newNode.config.getOrNull(SemanticsProperties.Text) != oldNode.config.getOrNull(SemanticsProperties.Text)
            val editableChanged = newNode.config.getOrNull(SemanticsProperties.EditableText) != oldNode.config.getOrNull(SemanticsProperties.EditableText)
            val selectionChanged = newNode.config.getOrNull(SemanticsProperties.TextSelectionRange) != oldNode.config.getOrNull(SemanticsProperties.TextSelectionRange)

            if (textChanged || editableChanged || selectionChanged) {
                if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                    kLog.d("ComposeA11y:", "TEXT_UPDATE_DIAG id=$id textChanged=$textChanged editableChanged=$editableChanged selectionChanged=$selectionChanged")
                }
                sendEvent(id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_TEXT_UPDATE)
            }
        }

        // Cache already updated in all branches above before sending events

        // Focus Loss Recovery: If the current focused item is gone, trigger full refresh
        if (accessibilityFocusedId != -1 && accessibilityFocusedId !in newTree) {
            val oldFocusedId = accessibilityFocusedId
            val lostWrapper = previousSemanticsSnapshot[oldFocusedId]
            val anchor = lostWrapper?.let { findFocusAnchorAfterNodeRemoved(it, newTree) }
            val spatial = lostWrapper?.let { findSmartFocusRecoveryCandidate(newTree, oldFocusedId, previousSemanticsSnapshot) }
            val candidate =
                anchor?.semanticsNode ?: spatial?.semanticsNode
                    ?: findInitialFocusCandidate(semanticsOwner.rootSemanticsNode)

            // Lazy 池化：旧焦点 id 在 removedIds 中、非整页路由时，原先先 _allSemanticsNodes=null 再 sendPathUpdate/
            // sendFullPageRefreshEvents 会导致 getSemanticsNode(候选) 失败 → sendPathUpdate 再发一条无 request 的 root 2048，
            // 且宿主在布局未稳时查候选 id 报 -10002，最终 GAIN title（1.log 11:46:20）。
            val lazySoftRecovery =
                candidate != null &&
                    !pageNavigationDetected &&
                    oldFocusedId in removedIds
            if (lazySoftRecovery) {
                if (COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "PAGE_CONTENT_DIAG emit branch=focus_lost_lazy_soft_recovery " +
                            "oldFocusedId=$oldFocusedId -> candidate=${candidate.id} " +
                            "(keep newTree cache; subtree PAGE_CONTENT+FOCUSED only; skip null cache & multi root 2048)",
                    )
                }
                adoptSemanticsNodesSnapshot(newTree)
                _previousSemanticsNodes = newTree
                currentSemanticsNodesInvalidated = false
                accessibilityFocusedId = -1
                // 组合拳信号 1-5：128(Clear) -> FOCUSED(-1) -> PAGE_CONTENT(Structural) -> FOCUSED(id) -> FocusNodeUpdate(Bounds)
                sendEvent(oldFocusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
                sendEvent(-1, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                sendEvent(candidate.id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = candidate.id)
                sendEvent(candidate.id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                markInternalAccessibilityFocusAssigned()
                accessibilityFocusedId = candidate.id
                needsInitialFocus = false
                if (COMPOSE_A11Y_GAIN_FOCUSED_BOUNDS_REFRESH && !isNavigationPending) {
                    sendFocusNodeUpdateForAccessibilityBounds(candidate.id)
                }
                maybeEnsureVisibleAfterGainAccessibilityFocus(candidate.id)
                return
            }

            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "Focus lost (node $oldFocusedId removed), triggering identity refresh")
            }

            // Clear focus and invalidate cache
            accessibilityFocusedId = -1
            sendEvent(oldFocusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
            sendEvent(-1, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)

            currentSemanticsNodesInvalidated = true
            _allSemanticsNodes = null
            _previousSemanticsNodes = null
            transientSnackBarTrackedSemanticsIds.clear()
            needsInitialFocus = true

            // Notify ArkUI: Use root PAGE_CONTENT to trigger re-scan after focus loss.
            // PAGE_STATE_UPDATE is omitted here to avoid disruptive "Page updated" announcements
            // when just an item is removed.
            if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE)
            }

            if (candidate != null) {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "Focus recovery: id=${candidate.id} (anchor=${anchor != null} spatial=${spatial != null})",
                    )
                }
                sendPathUpdate(candidate.id)
                sendFullPageRefreshEvents(requestFocusId = candidate.id, isMajorPageStateChange = false)
                accessibilityFocusedId = candidate.id
                needsInitialFocus = false
            }
            return
        }

        // Flush deferred click events safely AFTER tree is populated
        val pendingClicks = pendingClickedElementIds.toList()
        if (pendingClicks.isNotEmpty()) {
            pendingClickedElementIds.clear()
            for (id in pendingClicks) {
                sendEvent(id, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_CLICKED)
            }
        }
    }

    /**
     * 下拉/弹层内节点被移除后，沿旧树父链在新树中找最近仍存在的可聚焦祖先（如 Dropdown 锚点）。
     */
    private fun findFocusAnchorAfterNodeRemoved(
        lost: SemanticsNodeWithAdjustedBounds,
        newTree: Map<Int, SemanticsNodeWithAdjustedBounds>,
    ): SemanticsNodeWithAdjustedBounds? {
        var parent = lost.semanticsNode.parent ?: return null
        while (true) {
            val w = newTree[parent.id]
            // Check both focusability and valid bounds
            if (w != null && 
                w.semanticsNode.isFocusableForAccessibility &&
                w.adjustedBounds.width > 0f &&
                w.adjustedBounds.height > 0f) {
                return w
            }
            parent = parent.parent ?: break
        }
        return null
    }

    private fun findSmartFocusRecoveryCandidate(
        newTree: Map<Int, SemanticsNodeWithAdjustedBounds>,
        lostFocusId: Int,
        oldMap: Map<Int, SemanticsNodeWithAdjustedBounds>,
    ): SemanticsNodeWithAdjustedBounds? {
        val oldNode = oldMap[lostFocusId] ?: return null

        // Filter out nodes with invalid bounds (0x0) to avoid focusing on invisible/unlaid-out nodes
        val candidates = newTree.values.filter {
            it.semanticsNode.isFocusableForAccessibility &&
                it.adjustedBounds.width > 0f &&
                it.adjustedBounds.height > 0f
        }
        return pickFocusRecoveryFromCandidates(candidates.toList(), lostFocusId, oldNode, oldMap)
    }

    /** 在 [linearFocusableNodesForNavigation] 队列里找与 [anchorCenter] 最近的、几何有效的下标（旧 id 已回收或 0×0 不在队列时用）。 */
    private fun linearAnchorIndexNearestToCenter(
        linear: List<SemanticsNodeWithAdjustedBounds>,
        anchorCenter: androidx.compose.ui.geometry.Offset,
    ): Int {
        if (linear.isEmpty()) return -1
        var bestI = -1
        var bestD = Float.MAX_VALUE
        linear.forEachIndexed { i, n ->
            val b = n.adjustedBounds
            if (b.width <= 1f || b.height <= 1f) return@forEachIndexed
            val d = (b.center - anchorCenter).getDistanceSquared()
            if (d < bestD) {
                bestD = d
                bestI = i
            }
        }
        return bestI
    }

    /**
     * 纯欧氏最小距离在 Lazy 里常有多项几乎等距；此前用 minDist×ratio+12 万平方像素带宽并「仅下标≥锚点 + 同距取最大下标」，
     * 会把几何更近的上一项排除掉，1.log 表现为双指滑一屏焦点在读屏序上**多跳一项（往后）**。
     * 现改为：仅在 [minDist + 窄附加带宽] 内按 |线性下标−锚点| 选最贴近原槽位者；带宽外仍严格最小距离。
     */
    private fun pickFocusRecoveryFromCandidates(
        candidates: List<SemanticsNodeWithAdjustedBounds>,
        lostFocusId: Int,
        lostNode: SemanticsNodeWithAdjustedBounds,
        oldMap: Map<Int, SemanticsNodeWithAdjustedBounds>,
    ): SemanticsNodeWithAdjustedBounds? {
        if (candidates.isEmpty()) return null
        val refBounds =
            oldMap[lostFocusId]?.adjustedBounds?.takeIf { it.width > 1f && it.height > 1f }
                ?: lostNode.adjustedBounds.takeIf { it.width > 1f && it.height > 1f }
        val refCenter = refBounds?.center
            ?: androidx.compose.ui.geometry.Offset(
                lostNode.adjustedBounds.left + lostNode.adjustedBounds.width / 2f,
                lostNode.adjustedBounds.top + lostNode.adjustedBounds.height / 2f,
            )
        val oldCenterX = refCenter.x
        val oldCenterY = refCenter.y

        val linear = linearFocusableNodesForNavigation()
        val lostIdxExclusive = linear.indexOfFirst { it.semanticsNode.id == lostFocusId }
        val anchorIdx =
            if (lostIdxExclusive >= 0) lostIdxExclusive
            else linearAnchorIndexNearestToCenter(linear, refCenter)

        fun linearIdxOf(id: Int): Int {
            val i = linear.indexOfFirst { it.semanticsNode.id == id }
            return if (i >= 0) i else Int.MAX_VALUE / 4
        }

        data class S(val w: SemanticsNodeWithAdjustedBounds, val distSq: Double)

        val scored = candidates.map { w ->
            val r = w.adjustedBounds
            val cx = r.left + r.width / 2f
            val cy = r.top + r.height / 2f
            val dx = cx - oldCenterX
            val dy = cy - oldCenterY
            S(w, (dx * dx + dy * dy).toDouble())
        }
        val minDist = scored.minOf { it.distSq }
        val tieSlack =
            minDist * COMPOSE_A11Y_SCROLL_RECOVERY_TIE_SLACK_FRACTION_OF_MIN +
                COMPOSE_A11Y_SCROLL_RECOVERY_TIE_EXTRA_DIST_SQ
        val close = scored.filter { it.distSq <= minDist + tieSlack }
        if (anchorIdx < 0) {
            return close.minByOrNull { it.distSq }?.w ?: scored.minByOrNull { it.distSq }!!.w
        }

        return close.minWith(
            compareBy<S> { it.distSq }
                .thenBy { abs(linearIdxOf(it.w.semanticsNode.id) - anchorIdx) },
        ).w
    }

    /**
     * 焦点节点因滚动导致 adjustedBounds=0x0 时，在同一滚动容器内寻找坐标有效的最近可聚焦替代节点。
     * 优先在同容器内按空间最近排序，找不到则回退到全树任意可见可聚焦节点。
     * 利用旧快照 [oldMap] 中该节点的上一次有效坐标进行空间距离计算。
     */
    private fun findNearestVisibleAlternativeInTree(
        newTree: Map<Int, SemanticsNodeWithAdjustedBounds>,
        lostFocusId: Int,
        oldMap: Map<Int, SemanticsNodeWithAdjustedBounds>,
    ): SemanticsNodeWithAdjustedBounds? {
        // Use last-known valid bounds from previous snapshot for distance computation
        val lostNode = oldMap[lostFocusId] ?: newTree[lostFocusId] ?: return null

        // Walk up to find the nearest scrollable container ancestor
        val scrollAncestorId = run {
            var p = lostNode.semanticsNode.parent
            while (p != null) {
                val w = newTree[p.id]
                if (w != null) {
                    val cfg = w.semanticsNode.config
                    val ucfg = w.semanticsNode.unmergedConfig
                    if (cfg.contains(SemanticsActions.ScrollBy) || ucfg.contains(SemanticsActions.ScrollBy)) {
                        return@run p.id
                    }
                }
                p = p.parent
            }
            -1
        }

        fun isInScrollContainer(node: SemanticsNode): Boolean {
            if (scrollAncestorId == -1) return true
            var p = node.parent
            while (p != null) {
                if (p.id == scrollAncestorId) return true
                p = p.parent
            }
            return false
        }

        // Primary: nodes inside same scroll container, with valid bounds, spatially nearest
        val inContainer = newTree.values.filter { w ->
            w.semanticsNode.id != lostFocusId &&
                w.semanticsNode.isFocusableForAccessibility &&
                w.adjustedBounds.width > 1f && w.adjustedBounds.height > 1f &&
                isInScrollContainer(w.semanticsNode)
        }
        val best = pickFocusRecoveryFromCandidates(inContainer.toList(), lostFocusId, lostNode, oldMap)
        if (best != null) return best

        // Fallback: any visible focusable outside the container
        val fallback = newTree.values.filter { w ->
            w.semanticsNode.id != lostFocusId &&
                w.semanticsNode.isFocusableForAccessibility &&
                w.adjustedBounds.width > 1f && w.adjustedBounds.height > 1f
        }
        return pickFocusRecoveryFromCandidates(fallback.toList(), lostFocusId, lostNode, oldMap)
    }

    private fun diffSemanticsTrees(oldMap: Map<Int, SemanticsNodeWithAdjustedBounds>, newMap: Map<Int, SemanticsNodeWithAdjustedBounds>, rootId: Int): Set<Int> {
        val added = newMap.keys - oldMap.keys
        val removed = oldMap.keys - newMap.keys
        val commonIds = newMap.keys.intersect(oldMap.keys)
        val changed = commonIds.filter {
            // P1 Fix: Detect both geometry changes and semantics content changes
            adjustedBoundsMeaningfullyChanged(newMap[it]!!.adjustedBounds, oldMap[it]!!.adjustedBounds) ||
                semanticsMeaningfullyChanged(newMap[it]!!.semanticsNode, oldMap[it]!!.semanticsNode)
        }
        val changedSet = added + removed + changed
        if (changedSet.isEmpty()) return emptySet()
        return changedSet.filter { id ->
            val parentId = newMap[id]?.semanticsNode?.parent?.id ?: oldMap[id]?.semanticsNode?.parent?.id
            parentId == null || parentId !in changedSet
        }.toSet()
    }

    private fun semanticsMeaningfullyChanged(a: SemanticsNode, b: SemanticsNode): Boolean {
        val cfgA = a.config
        val cfgB = b.config
        // Core functional properties comparison
        if (cfgA.getOrNull(SemanticsProperties.Text) != cfgB.getOrNull(SemanticsProperties.Text)) return true
        if (cfgA.getOrNull(SemanticsProperties.EditableText) != cfgB.getOrNull(SemanticsProperties.EditableText)) return true
        if (cfgA.getOrNull(SemanticsProperties.TextSelectionRange) != cfgB.getOrNull(SemanticsProperties.TextSelectionRange)) return true
        if (cfgA.getOrNull(SemanticsProperties.ToggleableState) != cfgB.getOrNull(SemanticsProperties.ToggleableState)) return true
        if (cfgA.getOrNull(SemanticsProperties.Selected) != cfgB.getOrNull(SemanticsProperties.Selected)) return true
        if (cfgA.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != cfgB.getOrNull(SemanticsProperties.ProgressBarRangeInfo)) return true
        if (cfgA.getOrNull(SemanticsProperties.ContentDescription) != cfgB.getOrNull(SemanticsProperties.ContentDescription)) return true
        if (cfgA.getOrNull(SemanticsProperties.StateDescription) != cfgB.getOrNull(SemanticsProperties.StateDescription)) return true

        // Status properties
        if (a.isEnabled != b.isEnabled) return true

        return false
    }

    /** 子像素/动画中间帧的 bounds 抖动不应触发整页无障碍刷新。 */
    private fun adjustedBoundsMeaningfullyChanged(
        a: androidx.compose.ui.geometry.Rect,
        b: androidx.compose.ui.geometry.Rect,
    ): Boolean {
        val e = 1f
        return kotlin.math.abs(a.left - b.left) > e ||
            kotlin.math.abs(a.top - b.top) > e ||
            kotlin.math.abs(a.width - b.width) > e ||
            kotlin.math.abs(a.height - b.height) > e
    }

    private var lastLayoutActivityTimeMs: Long = 0L

    internal fun onLayoutChange(nodeId: Int) {
        if (!accessibilityEnabled) {
            // Inspect-only（a11y OFF + UI Viewer）：只保持 Find* 缓存 dirty，不发事件、不跑焦点热路径。
            if (structureQueryEnabled) {
                currentSemanticsNodesInvalidated = true
                sortedNodesPool = null
            }
            return
        }
        if (MotionFrameOptimizationsConfig.ENABLE_MOTION_A11Y_LAYOUT_DEFER &&
            MotionFrameRuntime.isContinuousMotionFrameForController(hostArkUIViewControllerId)
        ) {
            return
        }
        val now = nowMs
        lastLayoutActivityTimeMs = now
        sortedNodesPool = null // CRITICAL: Invalidate navigation cache
        val root = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(nodeId, allowUnplaced = true)
            ?: return
        _allSemanticsNodes?.let { map ->
            map[root.semanticsNode.id] = root
            root.semanticsNode.hierarchicalTraversal { (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake }
                .forEach { map[it.id] = it.toSemanticsNodeWithAdjustedBounds() }
        }
        if (shouldLayoutChangeRefreshAccessibilityBounds(nodeId)) {
            if (now - lastLayoutDrivenPageContentSentAtMs >= 50) {
                lastLayoutDrivenPageContentSentAtMs = now
                val fid = accessibilityFocusedId
                if (fid > 0) {
                    val rootId = semanticsOwner.rootSemanticsNode.id
                    // 核心防护：若当前处于用户交互点击后的保焦抑制期内，绝对禁止发送 rootId 全局更新（极易触发系统自发清焦飞 Back），
                    // 必须退化为仅对当前焦点 fid 发送局部更新，以保证黄色边框位置同步的同时焦点焊死不跳。
                    val isPostClickSuppressed = now < temporarilySuppressRootPageContentUpdateUntilMs
                    if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this) && !isPostClickSuppressed) {
                        sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = fid)
                    } else {
                        sendEvent(fid, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = fid)
                    }
                }
            }
        }
    }

    fun dispose() {
        AccessibilityExportTreeBindingManager.clearMediator(this)
        val rootId = semanticsOwner.rootSemanticsNode.id
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "AccessibilityMediator.dispose id=$rootId")
        }
        
        // Final cleanup: if we had focus, tell ArkUI to clear its focus box
        if (accessibilityFocusedId != -1) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "Disposing focused mediator: clearing system focus for node $accessibilityFocusedId")
            }
            // Overlay + OPEN/CLOSE：unregister 前已发 PAGE_CLOSE，子树整页收束；再对子节点发 FOCUS_CLEARED 易让 Kit
            // 对已移除 split id 排队 CLEAR → FindAccessibilityNodeInfosByIdFromProvider -10002 → 默认 GAIN Back。
            val skipPerNodeFocusCleared =
                isOverlayMediator && COMPOSE_A11Y_OVERLAY_PAGE_OPEN_CLOSE_ENABLED
            if (!skipPerNodeFocusCleared) {
                sendEvent(accessibilityFocusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
            } else {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "dispose overlay: skip FOCUS_CLEARED on id=$accessibilityFocusedId " +
                            "(PAGE_CLOSE already emitted pre-unregister)",
                    )
                }
            }
            // Overlay：已在 unregister 前发 PAGE_CLOSE；此处不再对 overlay 根发 PAGE_STATE，减轻 Kit 对已撤子树 id 的查询失败（-10002）。
            if (!isOverlayMediator && SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE)
            }
        }

        accessibilityEnabled = false
        structureQueryEnabled = false
        _previousSemanticsNodes = null
        transientSnackBarTrackedSemanticsIds.clear()
        sortedNodesPool = null
        previousLiveRegionText.clear()
        accessibilityJob?.cancel()
        stableScanJob?.cancel()
        coordinateRefreshJob?.cancel()
        navigationProtectionJob?.cancel()
        coroutineScope.cancel()
    }

    /**
     * ArkUI 无独立 SHOW_ON_SCREEN action：在读屏将焦点落到某节点后，用 [ensureVisible] 沿最近 [SemanticsActions.ScrollBy]
     * 祖先滚入视口，便于 LazyList 持续切焦点时触发预取/加载更多。
     *
     * - 导航落地窗口 [isNavigationPending] 内跳过，避免与 [notifyNavigationFinished] 延迟对焦拉锯。
     * - [adjustedBounds] 近 0×0 时跳过（与 PAGE_CONTENT 分支对无效焦点的处理一致）。
     * - 落焦后在此分帧只做 [ensureVisible] / 安全带与 settle，**不在每档发** [ACCESSIBILITY_FOCUSED]（1.log：每档 FOCUSED+UPDATE 绿框连闪，
     *   中间帧曾对齐、末帧又因列表仍在收敛而错位）。全部档位结束后：若曾滚动则再延迟一次后 [sendAccessibilityFocusBoundsRefreshAfterScroll]，
     *   否则 [sendFocusNodeUpdateForAccessibilityBounds] 一次。
     */
    private fun maybeEnsureVisibleAfterGainAccessibilityFocus(elementId: Int) {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS) return
        if (isNavigationPending) {
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d("ComposeA11y:", "ensureVisibleOnGain skip id=$elementId reason=isNavigationPending")
            }
            return
        }
        if (!shouldRunEnsureVisibleForElement(elementId)) {
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d("ComposeA11y:", "ensureVisibleOnGain skip id=$elementId reason=no_node_or_tiny_bounds")
            }
            return
        }
        if (scrollChainIsOnlyPureHorizontalForEnsureVisible(elementId)) {
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "ensureVisibleOnGain skip multi-pass id=$elementId reason=chain_pure_horizontal_show_on_screen_off",
                )
            }
            coroutineScope.launch {
                if (!accessibilityEnabled) return@launch
                if (accessibilityFocusedId != elementId) return@launch
                if (isNavigationPending) return@launch
                sendFocusNodeUpdateForAccessibilityBounds(elementId)
            }
            return
        }
        val delaysMs =
            if (COMPOSE_A11Y_ENSURE_VISIBLE_POST_LAYOUT_RETRY) {
                longArrayOf(0L, 16L, 48L, 96L)
            } else {
                longArrayOf(0L)
            }
        coroutineScope.launch {
            var prev = 0L
            var didScrollInEnsureVisibleJob = false
            for (t in delaysMs) {
                delay(t - prev)
                prev = t
                if (!accessibilityEnabled) return@launch
                if (accessibilityFocusedId != elementId) {
                    if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                        kLog.d("ComposeA11y:", "ensureVisibleOnGain deferred cancel id=$elementId t=${t}ms reason=focus_moved")
                    }
                    return@launch
                }
                if (isNavigationPending) {
                    if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                        kLog.d("ComposeA11y:", "ensureVisibleOnGain deferred cancel id=$elementId t=${t}ms reason=isNavigationPending")
                    }
                    return@launch
                }
                if (!shouldRunEnsureVisibleForElement(elementId)) {
                    if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                        kLog.d("ComposeA11y:", "ensureVisibleOnGain deferred cancel id=$elementId t=${t}ms reason=no_node_or_tiny_bounds")
                    }
                    return@launch
                }
                val scrolled = ensureVisible(elementId)
                if (scrolled) {
                    // ScrollBy 后须等至少一帧布局，否则 comfort 与下一轮的 ensureVisible 仍读旧 adjustedBounds（1.log：同 tick 6× 相同 dy）。
                    settleLayoutAfterEnsureVisibleScroll(elementId)
                    didScrollInEnsureVisibleJob = true
                }
                val scrolledScreenComfort = ensureVisibleForRootScreenEdgeComfort(elementId)
                if (scrolledScreenComfort) {
                    settleLayoutAfterEnsureVisibleScroll(elementId)
                    didScrollInEnsureVisibleJob = true
                }
                if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "ensureVisibleOnGain deferred id=$elementId t=${t}ms scrolled=$scrolled " +
                            "screenEdgeComfort=$scrolledScreenComfort",
                    )
                }
            }
            if (!accessibilityEnabled) return@launch
            if (accessibilityFocusedId != elementId) {
                if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                    kLog.d("ComposeA11y:", "ensureVisibleOnGain postPasses cancel id=$elementId reason=focus_moved")
                }
                return@launch
            }
            if (isNavigationPending) {
                if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                    kLog.d("ComposeA11y:", "ensureVisibleOnGain postPasses cancel id=$elementId reason=isNavigationPending")
                }
                return@launch
            }
            if (didScrollInEnsureVisibleJob) {
                // 末档滚动后列表可能仍在动：再等一帧再发 FOCUSED/UPDATE，避免「最后一次」用半旧 rect 盖掉中间已对齐的框。
                delay(COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS)
                if (!accessibilityEnabled || accessibilityFocusedId != elementId || isNavigationPending) return@launch
                sendAccessibilityFocusBoundsRefreshAfterScroll(elementId)
                // Lazy 惯性/多档 ScrollBy 后 Compose 几何仍可能漂移一帧；再仅推一次 FOCUS_NODE，减轻绿框与像素级绘制差。
                
                    delay(COMPOSE_A11Y_ENSURE_VISIBLE_TRAILING_FOCUS_NODE_MS)
                    if (!accessibilityEnabled || accessibilityFocusedId != elementId || isNavigationPending) return@launch
                    sendFocusNodeUpdateForAccessibilityBounds(elementId)
                    if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                        kLog.d(
                            "ComposeA11y:",
                            "ensureVisibleOnGain trailing FOCUS_NODE id=$elementId " +
                                "afterMs=${COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS + COMPOSE_A11Y_ENSURE_VISIBLE_TRAILING_FOCUS_NODE_MS}",
                        )
                    }
            } else {
                sendFocusNodeUpdateForAccessibilityBounds(elementId)
            }
        }
    }

    /**
     * 失效语义缓存并短延迟，使 Lazy 等在 ScrollBy 之后更新 [SemanticsNodeWithAdjustedBounds.adjustedBounds]，
     * 再跑安全带补滚或发 [FOCUS_NODE_UPDATE]；否则同协程续体内多轮计算会得到相同 dy、绿框与节点错位。
     */
    private suspend fun settleLayoutAfterEnsureVisibleScroll(elementId: Int) {
        currentSemanticsNodesInvalidated = true
        sortedNodesPool = null
        delay(COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS)
        if (!accessibilityEnabled) return
        if (accessibilityFocusedId != elementId) return
        if (isNavigationPending) return
    }

    private fun shouldRunEnsureVisibleForElement(elementId: Int): Boolean {
        val wrapper = getSemanticsNode(elementId) ?: return false
        val b = wrapper.adjustedBounds
        return b.width > 1f && b.height > 1f
    }

    /**
     * 在「邻项」语义 id 已确定、但尚未 GAIN 到该项时对其 [ensureVisible]；若发生滚动则重查 bounds 并发 [FOCUS_NODE_UPDATE]，
     * 促使宿主在下一帧 GAIN 前刷新该 id 的屏幕坐标（见 [COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_REFRESH_BOUNDS_AFTER_SCROLL]）。
     * @return 是否执行了 ScrollBy
     */
    private fun tryPrefetchEnsureVisibleForLinearNeighbor(nextId: Int): Boolean {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_LINEAR_NEIGHBOR) return false
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS) return false
        if (isNavigationPending) return false
        if (nextId <= 0) return false
        if (semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(nextId, allowUnplaced = true) == null) {
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d("ComposeA11y:", "ensureVisiblePrefetch linear skip nextId=$nextId reason=not_in_tree")
            }
            return false
        }
        // Lazy 单帧 bounds 常滞后：多轮 ensureVisible 直到不再滚动或达上限（1.log 无 findNext，仅靠 CLEAR 预滚时尤需收敛）。
        var anyScrolled = false
        var pass = 0
        while (pass < COMPOSE_A11Y_PREFETCH_ENSURE_VISIBLE_MAX_PASSES) {
            pass++
            val scrolled = ensureVisible(nextId)
            if (!scrolled) break
            anyScrolled = true
            currentSemanticsNodesInvalidated = true
            sortedNodesPool = null
        }
        if (anyScrolled) {
            refreshPrefetchTargetBoundsOnHost(nextId)
        }
        if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
            kLog.d("ComposeA11y:", "ensureVisiblePrefetch linear nextId=$nextId anyScrolled=$anyScrolled passes=$pass")
        }
        return anyScrolled
    }

    /**
     * 预滚后通知宿主用最新语义几何刷新该节点（尚未 GAIN 也可发 [FOCUS_NODE_UPDATE]，避免绿框/命中仍用滚动前 rect）。
     */
    private fun refreshPrefetchTargetBoundsOnHost(elementId: Int) {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_REFRESH_BOUNDS_AFTER_SCROLL) return
        sendFocusNodeUpdateForAccessibilityBounds(elementId)
    }

    /** 重查 [findSemanticsNodeWithAdjustedBoundsById] 后发送 [FOCUS_NODE_UPDATE]，与是否已获焦无关，用于纠偏宿主缓存 rect。 */
    private fun sendFocusNodeUpdateForAccessibilityBounds(elementId: Int) {
        if (elementId <= 0) return
        currentSemanticsNodesInvalidated = true
        val w = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(elementId, allowUnplaced = true) ?: return
        if (w.adjustedBounds.width > 1f && w.adjustedBounds.height > 1f) {
            sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
        }
    }

    /**
     * 读屏绿框在 [SemanticsActions.ScrollBy] 之后与真实节点错位：与 [onOrientationChanged] 中 Rotation focus correction 相同，
     * 强刷语义图并先发 [ACCESSIBILITY_FOCUSED] 再发 [FOCUS_NODE_UPDATE]，促使 ArkUI 用 [createNodeInfo] 最新 rect 重绘聚焦框。
     *
     * 仅当 [accessibilityFocusedId] 仍为 [elementId] 时发送，避免预滚/异步滚动误刷到未持焦节点。
     */
    /** @return 是否已向宿主发出至少一条刷新事件（失败时调用方应自行补发 [ACCESSIBILITY_FOCUSED]）。 */
    private fun sendAccessibilityFocusBoundsRefreshAfterScroll(elementId: Int): Boolean {
        if (elementId <= 0) return false
        if (accessibilityFocusedId != elementId) return false
        currentSemanticsNodesInvalidated = true
        _allSemanticsNodes = null
        sortedNodesPool = null
        val w = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(elementId, allowUnplaced = true) ?: return false
        if (w.adjustedBounds.width <= 1f || w.adjustedBounds.height <= 1f) return false
        if (COMPOSE_A11Y_POST_SCROLL_RESEND_ACCESSIBILITY_FOCUSED) {
            sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
            sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
        } else {
            sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
        }
        return true
    }

    /**
     * ArkUI 在 GAIN 新焦点后可能对**其它 id**发 CLEAR（1.log：GAIN 72→CLEAR 74；GAIN 61→CLEAR 72），
     * 此时 [accessibilityFocusedId] 已是新焦点。cleared 未必是直接线性邻项（中间可有 67、70 等），
     * 故在「线性表上距离不太远」时对 cleared 预滚；表内定位失败则退回对 cleared 单次试探（无邻项约束）。
     */
    private fun maybePrefetchOnAuxiliaryClearBeforeGain(currentFocusId: Int, clearedElementId: Int) {
        if (currentFocusId <= 0 || clearedElementId <= 0 || currentFocusId == clearedElementId) return
        val nodes = linearFocusableNodesForNavigation()
        val focusIdx = indexOfLinearFocusAnchor(nodes, currentFocusId)
        val clearedIdx = indexOfLinearFocusAnchor(nodes, clearedElementId)
        if (focusIdx >= 0 && clearedIdx >= 0) {
            val dist = kotlin.math.abs(clearedIdx - focusIdx)
            if (dist > COMPOSE_A11Y_AUXILIARY_CLEAR_PREFETCH_MAX_LINEAR_DISTANCE) return
        }
        if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
            kLog.d(
                "ComposeA11y:",
                "ensureVisiblePrefetch auxiliaryClear focus=$currentFocusId cleared=$clearedElementId focusIdx=$focusIdx clearedIdx=$clearedIdx",
            )
        }
        tryPrefetchEnsureVisibleForLinearNeighbor(clearedElementId)
    }

    /**
     * 与 [ensureVisible] 首层滚动同源：估算若对该 id 预滚，首段 ScrollBy 的 |dx|+|dy|（不真正滚动），用于 CLEAR 时在前/后邻项间二选一。
     */
    private fun visibilityPrefetchScrollMagnitude(elementId: Int): Float {
        val node = getSemanticsNode(elementId) ?: return 0f
        val elementBounds = node.adjustedBounds
        val epsilon = 0.5f
        for (parentId in collectScrollableAncestorsInnermostFirst(node.semanticsNode)) {
            val parentWrapper = getSemanticsNode(parentId) ?: continue
            val viewportBounds = parentWrapper.adjustedBounds
            val bottomComfortPx = clampedBottomComfortInsetPx(viewportBounds)
            if (!elementNeedsVisibilityScroll(elementBounds, viewportBounds, epsilon, bottomComfortPx)) continue
            val config = parentWrapper.semanticsNode.config
            if (config.getOrNull(SemanticsActions.ScrollBy) == null) continue
            var (scrollDx, scrollDy) = visibilityScrollDelta(elementBounds, viewportBounds, bottomComfortPx)
            val capped = capEnsureVisibleScrollDelta(scrollDx, scrollDy, viewportBounds)
            scrollDx = capped.first
            scrollDy = capped.second
            when {
                config.contains(SemanticsProperties.VerticalScrollAxisRange) &&
                    !config.contains(SemanticsProperties.HorizontalScrollAxisRange) -> scrollDx = 0f
                config.contains(SemanticsProperties.HorizontalScrollAxisRange) &&
                    !config.contains(SemanticsProperties.VerticalScrollAxisRange) -> scrollDy = 0f
            }
            if (abs(scrollDx) < 1.0f && abs(scrollDy) < 1.0f) continue
            return abs(scrollDx) + abs(scrollDy)
        }
        return 0f
    }

    /** CLEAR 当前焦点时：对线性前/后邻项比较预滚需求，优先滚更需要的一侧；两侧都不需要时再先后轻试探（第二次常 no-op）。 */
    private fun prefetchLinearNeighborsBidirectionalOnClear(clearedElementId: Int) {
        val nodes = linearFocusableNodesForNavigation()
        val idx = indexOfLinearFocusAnchor(nodes, clearedElementId)
        if (idx < 0) return
        val forwardId = nodes.getOrNull(idx + 1)?.semanticsNode?.id?.takeIf { it > 0 }
        val backwardId = nodes.getOrNull(idx - 1)?.semanticsNode?.id?.takeIf { it > 0 }
        val magFwd = forwardId?.let(::visibilityPrefetchScrollMagnitude) ?: 0f
        val magBack = backwardId?.let(::visibilityPrefetchScrollMagnitude) ?: 0f
        when {
            magFwd > 0f && magBack > 0f -> {
                if (magFwd >= magBack) {
                    forwardId?.let { tryPrefetchEnsureVisibleForLinearNeighbor(it) }
                } else {
                    backwardId?.let { tryPrefetchEnsureVisibleForLinearNeighbor(it) }
                }
            }
            magFwd > 0f -> forwardId?.let { tryPrefetchEnsureVisibleForLinearNeighbor(it) }
            magBack > 0f -> backwardId?.let { tryPrefetchEnsureVisibleForLinearNeighbor(it) }
            else -> {
                val sFwd = forwardId?.let { tryPrefetchEnsureVisibleForLinearNeighbor(it) } == true
                if (!sFwd) {
                    backwardId?.let { tryPrefetchEnsureVisibleForLinearNeighbor(it) }
                }
            }
        }
    }

    /**
     * Show On Screen: scroll the focused node into view using the innermost [SemanticsActions.ScrollBy]
     * ancestor whose viewport ([adjustedBounds]) still clips the node (including a bottom comfort inset:
     * viewport fraction + dp cap, see [COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_FRACTION_OF_VIEWPORT]). Deltas are computed against that viewport
     * (not the scene root), and axis-only scrollables ignore the orthogonal delta.
     */
    /**
     * 不猜测「下一焦点」方向：用**当前焦点**相对可滚动视口的上下安全带做落焦后补滚。
     *
     * 与 [ensureVisible] 的区别：
     * - [ensureVisible] 只在「被裁剪/越界」时滚动；
     * - 此函数在仍可见但贴近视口上/下边缘时也会滚动到安全带内。
     *
     * 关键点：安全带以「滚动祖先视口」为准，而不是语义根。这样当 item 在 LazyList 底部贴边时，
     * 即便距语义根底部仍远，也能触发补滚（对应 1.log 中 screenEdgeComfort=false 的漏判场景）。
     *
     * @return 是否实际触发了 ScrollBy
     */
    private fun capEnsureVisibleScrollDeltaScreenEdgeComfort(
        scrollDx: Float,
        scrollDy: Float,
        viewportBounds: androidx.compose.ui.geometry.Rect,
    ): Pair<Float, Float> {
        val frac = COMPOSE_A11Y_SCREEN_EDGE_COMFORT_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT
        if (frac <= 0f) return scrollDx to scrollDy
        val capX = viewportBounds.width * frac
        val capY = viewportBounds.height * frac
        return scrollDx.coerceIn(-capX, capX) to scrollDy.coerceIn(-capY, capY)
    }

    /** 与 [COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL] 配套：LazyRow 等纯横向轴不参与 show-on-screen。 */
    private fun SemanticsConfiguration.isPureHorizontalScrollAxisForEnsureVisibleSkip(): Boolean {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL) return false
        val hasHorz = contains(SemanticsProperties.HorizontalScrollAxisRange)
        val hasVert = contains(SemanticsProperties.VerticalScrollAxisRange)
        return hasHorz && !hasVert
    }

    /** 自底向上所有 ScrollBy 祖先均为纯横向轴时，获焦后无需多档 ensureVisible 重试。 */
    private fun scrollChainIsOnlyPureHorizontalForEnsureVisible(elementId: Int): Boolean {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL) return false
        val wrapper = getSemanticsNode(elementId) ?: return false
        val chain = collectScrollableAncestorsInnermostFirst(wrapper.semanticsNode)
        if (chain.isEmpty()) return false
        for (pid in chain) {
            val p = getSemanticsNode(pid) ?: return false
            if (!p.semanticsNode.config.isPureHorizontalScrollAxisForEnsureVisibleSkip()) return false
        }
        return true
    }

    private fun scrollChainHasHorizontal(elementId: Int): Boolean {
        val wrapper = getSemanticsNode(elementId) ?: return false
        val chain = collectScrollableAncestorsInnermostFirst(wrapper.semanticsNode)
        val isTarget = wrapper.semanticsNode.allContentText?.contains("项 4") == true
        if (isTarget && COMPOSE_A11Y_HOTPATH_TRACE) {
            kLog.d("ComposeA11y:", "SCROLL_CHAIN_TRACE id=$elementId chain=$chain")
        }
        for (pid in chain) {
            val p = getSemanticsNode(pid) ?: continue
            if (p.semanticsNode.config.contains(SemanticsProperties.HorizontalScrollAxisRange)) {
                if (isTarget && COMPOSE_A11Y_HOTPATH_TRACE) {
                    kLog.d("ComposeA11y:", "SCROLL_CHAIN_TRACE found horizontal at $pid")
                }
                return true
            }
        }
        return false
    }

    private fun ensureVisibleForRootScreenEdgeComfort(elementId: Int): Boolean {
        if (!COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN) return false
        if (!COMPOSE_A11Y_SCREEN_EDGE_COMFORT_AFTER_GAIN) return false
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS) return false
        if (isNavigationPending) return false
        val density = semanticsOwner.rootSemanticsNode.layoutInfo.density
        // 仅单轮 ScrollBy：多轮在同协程续体内 layout 未更新时会重复相同 dy（见 1.log pass=1..6 均为 168）。
        // 多帧收敛由 [maybeEnsureVisibleAfterGainAccessibilityFocus] 的 delaysMs 承担。
        currentSemanticsNodesInvalidated = true
        sortedNodesPool = null
        val node = getSemanticsNode(elementId) ?: return false
        val elementBounds = node.adjustedBounds
        if (elementBounds.width <= 1f || elementBounds.height <= 1f) return false
        val scrollAncestors = collectScrollableAncestorsInnermostFirst(node.semanticsNode)

        for (parentId in scrollAncestors) {
            val parentWrapper = getSemanticsNode(parentId) ?: continue
            val viewportBounds = parentWrapper.adjustedBounds
            if (viewportBounds.width <= 2f || viewportBounds.height <= 2f) continue
            if (parentWrapper.semanticsNode.config.isPureHorizontalScrollAxisForEnsureVisibleSkip()) {
                if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "ensureVisibleForRootScreenEdgeComfort skip id=$elementId parentId=$parentId reason=pure_horizontal_axis",
                    )
                }
                continue
            }

            val safePx = with(density) {
                val fromDp = COMPOSE_A11Y_SCREEN_EDGE_COMFORT_AFTER_GAIN_DP.dp.toPx()
                val fromFocus = elementBounds.height * COMPOSE_A11Y_SCREEN_EDGE_COMFORT_FRACTION_OF_ELEMENT_HEIGHT
                max(fromDp, fromFocus).coerceAtMost(
                    viewportBounds.height * COMPOSE_A11Y_SCREEN_EDGE_COMFORT_MAX_INSET_FRACTION_OF_VIEWPORT,
                )
            }
            if (safePx < 1f) continue

            val virtualViewport = androidx.compose.ui.geometry.Rect(
                viewportBounds.left,
                viewportBounds.top + safePx,
                viewportBounds.right,
                viewportBounds.bottom - safePx,
            )
            if (virtualViewport.top >= virtualViewport.bottom) continue

            val epsilon = 0.5f
            if (!elementNeedsVisibilityScroll(elementBounds, virtualViewport, epsilon, bottomComfortPx = 0f)) {
                continue
            }

            var (scrollDx, scrollDy) = visibilityScrollDelta(elementBounds, virtualViewport, bottomComfortPx = 0f)
            val config = parentWrapper.semanticsNode.config
            val scrollBy = config.getOrNull(SemanticsActions.ScrollBy) ?: continue
            val hasVert = config.contains(SemanticsProperties.VerticalScrollAxisRange)
            val hasHorz = config.contains(SemanticsProperties.HorizontalScrollAxisRange)
            val isRtl = parentWrapper.semanticsNode.layoutNode.layoutDirection == LayoutDirection.Rtl
            when {
                hasVert && !hasHorz -> scrollDx = 0f
                hasHorz && !hasVert -> {
                    scrollDy = 0f
                    if (isRtl) scrollDx = -scrollDx
                }
                hasHorz && hasVert -> {
                    if (isRtl) scrollDx = -scrollDx
                }
            }
            if (abs(scrollDx) < 0.01f && abs(scrollDy) < 0.01f) continue
            val capped = capEnsureVisibleScrollDeltaScreenEdgeComfort(scrollDx, scrollDy, viewportBounds)
            scrollDx = capped.first
            scrollDy = capped.second
            if (abs(scrollDx) < 1.0f && abs(scrollDy) < 1.0f) continue
            scrollBy.action?.invoke(scrollDx, scrollDy)
            if (shouldEmitScrolledForNestedEnsureVisibleScroll(scrollAncestors, parentId)) {
                sendEvent(parentId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SCROLLED)
            } else if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "ensureVisibleForRootScreenEdgeComfort nestedScroll suppress SCROLLED parentId=$parentId " +
                        "innermost=${scrollAncestors.first()}",
                )
            }
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "ensureVisibleForRootScreenEdgeComfort id=$elementId parentId=$parentId pass=1/1 " +
                        "dx=$scrollDx dy=$scrollDy safePx=$safePx elH=${elementBounds.height}",
                )
            }
            return true
        }
        return false
    }

    /**
     * 嵌套滚动策略：仅对内层滚动容器向宿主发 [SCROLLED]，避免外层整页 List 抢上下文（见 companion 开关说明）。
     */
    private fun shouldEmitScrolledForNestedEnsureVisibleScroll(
        scrollAncestorsInnermostFirst: List<Int>,
        scrolledContainerId: Int,
    ): Boolean {
        if (!COMPOSE_A11Y_NESTED_SCROLL_SUPPRESS_OUTER_SCROLLED_EVENT) return true
        if (scrollAncestorsInnermostFirst.size < 2) return true
        return scrolledContainerId == scrollAncestorsInnermostFirst.first()
    }

    /**
     * @return 是否对任一祖先执行了 [SemanticsActions.ScrollBy]（嵌套滚动时外层可能不发 [SCROLLED]，见
     * [shouldEmitScrolledForNestedEnsureVisibleScroll]）。
     */
    private fun ensureVisible(elementId: Int): Boolean {
        if (!COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN) return false
        val node = getSemanticsNode(elementId) ?: return false
        val elementBounds = node.adjustedBounds
        val epsilon = 0.5f
        val scrollAncestors = collectScrollableAncestorsInnermostFirst(node.semanticsNode)
        for (parentId in scrollAncestors) {
            val parentWrapper = getSemanticsNode(parentId) ?: continue
            val viewportBounds = parentWrapper.adjustedBounds
            val bottomComfortPx = clampedBottomComfortInsetPx(viewportBounds)
            if (!elementNeedsVisibilityScroll(elementBounds, viewportBounds, epsilon, bottomComfortPx)) continue

            val config = parentWrapper.semanticsNode.config
            if (config.isPureHorizontalScrollAxisForEnsureVisibleSkip()) {
                if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "ensureVisible skip id=$elementId parentId=$parentId reason=pure_horizontal_axis",
                    )
                }
                continue
            }
            val scrollBy = config.getOrNull(SemanticsActions.ScrollBy) ?: continue
            var (scrollDx, scrollDy) = visibilityScrollDelta(elementBounds, viewportBounds, bottomComfortPx)
            val capped = capEnsureVisibleScrollDelta(scrollDx, scrollDy, viewportBounds)
            scrollDx = capped.first
            scrollDy = capped.second

            val hasVert = config.contains(SemanticsProperties.VerticalScrollAxisRange)
            val hasHorz = config.contains(SemanticsProperties.HorizontalScrollAxisRange)
            val isRtl = parentWrapper.semanticsNode.layoutNode.layoutDirection == LayoutDirection.Rtl
            when {
                hasVert && !hasHorz -> scrollDx = 0f
                hasHorz && !hasVert -> {
                    scrollDy = 0f
                    if (isRtl) scrollDx = -scrollDx
                }
                hasHorz && hasVert -> {
                    if (isRtl) scrollDx = -scrollDx
                }
            }

            if (abs(scrollDx) < 1.0f && abs(scrollDy) < 1.0f) continue

            scrollBy.action?.invoke(scrollDx, scrollDy)
            if (shouldEmitScrolledForNestedEnsureVisibleScroll(scrollAncestors, parentId)) {
                sendEvent(parentId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SCROLLED)
            } else if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "ensureVisible nestedScroll suppress SCROLLED parentId=$parentId innermost=${scrollAncestors.first()}",
                )
            }
            if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "ensureVisible applied id=$elementId parentId=$parentId dx=$scrollDx dy=$scrollDy",
                )
            }
            return true
        }
        if (COMPOSE_A11Y_ENSURE_VISIBLE_DIAG) {
            kLog.d(
                "ComposeA11y:",
                "ensureVisible no-op id=$elementId (no clipping scroll ancestor or zero delta)",
            )
        }
        return false
    }

    private fun elementNeedsVisibilityScroll(
        elementBounds: androidx.compose.ui.geometry.Rect,
        viewportBounds: androidx.compose.ui.geometry.Rect,
        epsilon: Float,
        bottomComfortPx: Float,
    ): Boolean {
        val targetBottom = viewportBounds.bottom - bottomComfortPx
        return elementBounds.left < viewportBounds.left - epsilon ||
            elementBounds.right > viewportBounds.right + epsilon ||
            elementBounds.top < viewportBounds.top - epsilon ||
            elementBounds.bottom > targetBottom + epsilon
    }

    /**
     * 底边留白：按**当前滚动视口**高度比例计算（嵌套小列表不会套用整屏 160dp），
     * 再与 [COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP] 取较小值，最后不超过视口高度约一半，避免 targetBottom 越界。
     */
    private fun clampedBottomComfortInsetPx(viewportBounds: androidx.compose.ui.geometry.Rect): Float {
        val h = viewportBounds.height
        if (h <= 2f) return 0f
        val fraction = COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_FRACTION_OF_VIEWPORT
        if (fraction <= 0f) return 0f
        val fromViewport = h * fraction
        val maxFromDp =
            if (COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP <= 0f) {
                Float.POSITIVE_INFINITY
            } else {
                with(semanticsOwner.rootSemanticsNode.layoutInfo.density) {
                    COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP.dp.toPx()
                }
            }
        return min(fromViewport, maxFromDp).coerceAtMost(h * 0.5f)
    }

    /**
     * 限制单次 ScrollBy 幅度，使 Lazy 布局在后续帧继续收敛，减轻「一次跳很大 + 绿框仍用旧 rect」。
     */
    private fun capEnsureVisibleScrollDelta(
        scrollDx: Float,
        scrollDy: Float,
        viewportBounds: androidx.compose.ui.geometry.Rect,
    ): Pair<Float, Float> {
        val frac = COMPOSE_A11Y_ENSURE_VISIBLE_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT
        if (frac <= 0f) return scrollDx to scrollDy
        val capX = viewportBounds.width * frac
        val capY = viewportBounds.height * frac
        return scrollDx.coerceIn(-capX, capX) to scrollDy.coerceIn(-capY, capY)
    }

    private fun visibilityScrollDelta(
        elementBounds: androidx.compose.ui.geometry.Rect,
        viewportBounds: androidx.compose.ui.geometry.Rect,
        bottomComfortPx: Float,
    ): Pair<Float, Float> {
        val targetBottom = viewportBounds.bottom - bottomComfortPx
        var scrollDx = 0f
        var scrollDy = 0f
        when {
            elementBounds.left < viewportBounds.left -> scrollDx = elementBounds.left - viewportBounds.left
            elementBounds.right > viewportBounds.right -> scrollDx = elementBounds.right - viewportBounds.right
        }
        when {
            elementBounds.top < viewportBounds.top -> scrollDy = elementBounds.top - viewportBounds.top
            elementBounds.bottom > targetBottom -> scrollDy = elementBounds.bottom - targetBottom
        }
        return scrollDx to scrollDy
    }

    /** Immediate parent first (innermost scrollable), then outward; root last when it exposes [SemanticsActions.ScrollBy]. */
    private fun collectScrollableAncestorsInnermostFirst(from: SemanticsNode): List<Int> {
        val result = mutableListOf<Int>()
        val rootNode = semanticsOwner.rootSemanticsNode
        var p = from.parent
        while (p != null && p.id != rootNode.id) {
            val w = getSemanticsNode(p.id)
            if (w != null && w.semanticsNode.config.getOrNull(SemanticsActions.ScrollBy) != null) {
                result.add(p.id)
            }
            p = p.parent
        }
        if (rootNode.config.getOrNull(SemanticsActions.ScrollBy) != null) {
            result.add(rootNode.id)
        }
        return result
    }

    /**
     * Called when page becomes visible (e.g., after screen unlock or page navigation)
     * Clears stale focus state and triggers ArkUI to rebuild its cache.
     *
     * **原生栈路由/多实例**：ArkUI 侧 `page` 等仍会发自己的 2048/焦点链；CMP 仅能在本 [AccessibilityMediator] 内去重。
     * 全局 `refreshPageShowFocusGlobally` 会遍历各实例：非 [shouldEmitPageNavigationAccessibilitySignalsToHost] 的主场景不发根 32/2048，
     * 但宿主对「当前前台」的 GAIN/CLEAR 风暴仍由 **赢家** 这一份 provider 处理；叠读若一次像 Page、一次像 Skia title，多为**两层容器各报一遍**，非两套去重变量互相覆盖。
     */
    internal fun onPageShow() {
        if (!accessibilityEnabled) return
        val now = nowMs
        val isLikelyLayoutTransient = now - lastLayoutActivityTimeMs < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS
        
        // 与 [checkForSemanticsChanges] 中整页导航信号一致：[refreshPageShowFocusGlobally] 会遍历所有 Mediator；
        // 非 owner 主场景若仍 requestIdentityRefresh，会与启发式 owner 并发发 PAGE_STATE / FOCUSED，宿主出现双焦点
        if (!isOverlayMediator &&
            !SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)
        ) {
            if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                kLog.d(
                    "ComposeA11y:",
                    "onPageShow: skip identity refresh for non-emitting main mediator " +
                        "(hostArkUIViewControllerId=$hostArkUIViewControllerId, authorized=false)",
                )
            }
            clearStaleLocalAccessibilityFocusForInactiveEmbed("onPageShow_non_emitting_main_mediator")
            return
        }

        // P0 FIX: During active typing or IME animation (transient layout churn), 
        // DO NOT reset identity or clear focus globally. This prevents the "Selection Menu Dismiss -> onPageShow -> Focus Reset" jump.
        if (isLikelyLayoutTransient && accessibilityFocusedId > 0) {
            if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                kLog.d("ComposeA11y:", "onPageShow: suppress focus reset during layout transient id=$accessibilityFocusedId")
            }
            return
        }
        val currentFocusId = accessibilityFocusedId
        val currentFocusStable =
            currentFocusId > 0 &&
                shouldSkipArkTsPageNotifyForStableNavigationTarget(currentFocusId)
        val preservedFocusId =
            when {
                currentFocusStable -> currentFocusId
                isUsableOverlayRestoreAnchorId(lastOverlayDismissRestoredFocusId) -> lastOverlayDismissRestoredFocusId
                else -> -1
            }
        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
            kLog.d(
                "ComposeA11y:",
                "onPageShow: identity refresh currentFocusId=$currentFocusId " +
                    "preservedFocusId=$preservedFocusId currentFocusStable=$currentFocusStable",
            )
        }
        if (preservedFocusId > 0) {
            pendingPageShowGainGuardAnchorId = preservedFocusId
            pendingPageShowGainGuardAtMs = nowMs
            pendingPageShowAutoFocusedIdForClearSuppress = -1
            pendingPageShowAwaitingAutoFocusSeed = false
        } else {
            pendingPageShowGainGuardAnchorId = -1
            pendingPageShowGainGuardAtMs = 0L
            pendingPageShowAutoFocusedIdForClearSuppress = -1
            pendingPageShowAwaitingAutoFocusSeed = true
        }
        // 当前焦点已稳定有效时，不做 identity refresh，避免多实例返回后重复播报/重复圈住 title。
        if (currentFocusStable && COMPOSE_A11Y_SKIP_IDENTITY_REFRESH_WHEN_FOCUS_STABLE_ON_PAGE_SHOW) {
            if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                kLog.d(
                    "ComposeA11y:",
                    "onPageShow: skip identity refresh because focus is stable id=$currentFocusId",
                )
            }
            return
        }
        requestIdentityRefresh(requestFocusId = preservedFocusId)
    }

    /**
     * 主场景发 [PAGE_STATE_UPDATE]；Overlay 在开关开启时发 [PAGE_OPEN] 以 Replace STATE（默认）。
     */
    private fun emitMajorPageStructuralSignal(rootId: Int) {
        if (isOverlayMediator && COMPOSE_A11Y_OVERLAY_PAGE_OPEN_CLOSE_ENABLED) {
            val isMajorOverlay = semanticsOwner.rootSemanticsNode.config.contains(SemanticsProperties.IsDialog) ||
                                 semanticsOwner.rootSemanticsNode.config.contains(SemanticsProperties.PaneTitle)
            if (isMajorOverlay) {
                sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_OPEN)
                if (COMPOSE_A11Y_OVERLAY_PAGE_EVENT_STACK) {
                    sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE)
                }
            }
        } else {
            if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE)
            }
        }
        lastRootPageContentUpdateSentAtMs = nowMs
    }

    /**
     * Material3 [SnackbarHost]：同节点 PaneTitle + LiveRegion 且非 Dialog，按短时宣告面处理。
     */
    private fun isTransientAnnouncementSurface(node: SemanticsNode): Boolean {
        val u = node.unmergedConfig
        if (!u.contains(SemanticsProperties.PaneTitle)) return false
        if (u.getOrNull(SemanticsProperties.LiveRegion) == null) return false
        if (u.contains(SemanticsProperties.IsDialog)) return false
        return true
    }

    /**
     * SnackbarHost 一次插入：transient 根（PaneTitle+LiveRegion）+ 若干子语义节点；子节点可无 paneTitle。
     */
    private fun isAddedSubtreeUnderTransientSnackBarHosts(
        newTree: Map<Int, SemanticsNodeWithAdjustedBounds>,
        addedIds: Set<Int>,
    ): Boolean {
        val transientRootIds =
            addedIds.filter { id ->
                newTree[id]?.semanticsNode?.let { isTransientAnnouncementSurface(it) } == true
            }.toSet()
        if (transientRootIds.isEmpty()) return false
        fun underTransientRoot(n: SemanticsNode): Boolean {
            if (n.id in transientRootIds) return true
            var p = n.parent
            while (p != null) {
                if (p.id in transientRootIds) return true
                p = p.parent
            }
            return false
        }
        return addedIds.all { id ->
            val n = newTree[id]?.semanticsNode ?: return@all false
            underTransientRoot(n)
        }
    }

    /**
     * Snackbar 退场时宿主节点可能短暂带上 [SemanticsProperties.IsDialog]（ArkUI 侧常为 Dialog），
     * 导致 [isTransientAnnouncementSurface] 变为 false；仅用 PaneTitle+LiveRegion 做「是否 Snackbar 子树」判定。
     */
    private fun isSnackBarPaneHostForRemovalNavSuppression(node: SemanticsNode): Boolean {
        val u = node.unmergedConfig
        if (!u.contains(SemanticsProperties.PaneTitle)) return false
        if (u.getOrNull(SemanticsProperties.LiveRegion) == null) return false
        return true
    }

    /**
     * 上一快照中被移除的节点是否属于 Snackbar transient 子树（宿主或其在退场帧仍链上的祖先）。
     * 子节点可先被移除（removedIds 不含宿主）或宿主在退场时不再满足 [isTransientAnnouncementSurface]。
     */
    private fun removedSubtreeContainedTransientSnackBarHost(
        removedIds: Set<Int>,
        previousSemanticsSnapshot: Map<Int, SemanticsNodeWithAdjustedBounds>,
    ): Boolean {
        if (removedIds.isEmpty()) return false
        return removedIds.any { id ->
            val n = previousSemanticsSnapshot[id]?.semanticsNode ?: return@any false
            var cur: SemanticsNode? = n
            var depth = 0
            while (cur != null && depth++ < 48) {
                if (isSnackBarPaneHostForRemovalNavSuppression(cur)) return@any true
                cur = cur.parent
            }
            false
        }
    }

    private fun collectSubtreeTextForAnnounce(root: SemanticsNode): String {
        val sb = StringBuilder()
        fun walk(n: SemanticsNode, depth: Int) {
            if (depth > 24) return
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { ann ->
                val t = ann.text.trim()
                if (t.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(t)
                }
            }
            val cd = n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.trim()
            if (!cd.isNullOrEmpty()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(cd)
            }
            for (c in n.children) walk(c, depth + 1)
        }
        walk(root, 0)
        return sb.toString().trim()
    }

    private fun sendFullPageRefreshEvents(requestFocusId: Int = -1, isMajorPageStateChange: Boolean = true) {
        val rootId = semanticsOwner.rootSemanticsNode.id
        if (isMajorPageStateChange) {
            emitMajorPageStructuralSignal(rootId)
        }
        
        if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
            sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = requestFocusId)
        } else if (requestFocusId != -1) {
            sendEvent(requestFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = requestFocusId)
        }

        if (requestFocusId != -1) {
            sendEvent(requestFocusId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
        }
    }

    /**
     * Core refresh logic: clear focus, invalidate cache, trigger ArkUI prefetch.
     * Extracted for reuse by onPageShow() and page navigation detection.
     */
    private fun requestIdentityRefresh(
        requestFocusId: Int = -1,
        emitPageStateUpdate: Boolean = true,
    ) {
        val currentTime = nowMs
        if (currentTime - lastIdentityRefreshTime < A11Y_TIME_SHORT_MS && requestFocusId == -1) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "requestIdentityRefresh skipped (too frequent)")
            }
            return
        }
        lastIdentityRefreshTime = currentTime
        if (COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY) {
            accessibilityFocusedBroadcastCoalesceKey++
            pendingAllowOneFocusedAfterHostClearVirtualId = -1
        }
        
        // 既然已统一时间档位，节流保护始终生效，移除 > 0L 的冗余判断
        throttledAccessibilityFocusedEmit.clear()
        globalSameVirtualIdFocusedCooldown.clear()

        if (COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED) {
            hostStaleRegainSuppressedIdsThisRefresh.clear()
        }
        staleRegainReplayGuard.clear()
        hostExecutedGainBroadcastDedup.clear()

        // Step 1: Clear the cached focus ID to force re-evaluation
        if (accessibilityFocusedId != -1 && accessibilityFocusedId != requestFocusId) {
            val oldId = accessibilityFocusedId
            accessibilityFocusedId = -1
            sendEvent(oldId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUS_CLEARED)
        }
        
        // Step 2: Invalidate semantics cache to force rebuild
        currentSemanticsNodesInvalidated = true
        _allSemanticsNodes = null
        _previousSemanticsNodes = null
        transientSnackBarTrackedSemanticsIds.clear()
        
        // Step 3: Mark that we need initial focus on next semantics update
        needsInitialFocus = true
        
        // Step 4: Notify ArkUI that page content has changed
        sendFullPageRefreshEvents(requestFocusId = requestFocusId, isMajorPageStateChange = emitPageStateUpdate)
        
        if (requestFocusId != -1) {
            markInternalAccessibilityFocusAssigned()
            accessibilityFocusedId = requestFocusId
            needsInitialFocus = false
        }
        
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d(
                "ComposeA11y:",
                "requestIdentityRefresh scheduled (needsInitialFocus=$needsInitialFocus, focusId=$requestFocusId)",
            )
        }
    }

    /**
     * Called when system configuration changes (font size, theme, orientation, etc.)
     * Invalidates layout caches and schedules incremental update check
     */
    internal fun onConfigurationUpdate() {
        if (!accessibilityEnabled) return
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "onConfigurationUpdate: invalidating layout caches")
        }
        currentSemanticsNodesInvalidated = true
        _allSemanticsNodes = null
        _previousSemanticsNodes = null
        transientSnackBarTrackedSemanticsIds.clear()
        sortedNodesPool = null
        
        // 旋转布局比普通增量重，最多等 150ms 再做模快照；
        // 社历 onSemanticsChange 可能取消此 job，那样也没有关系（onSemanticsChange 的 48ms job 会接管）。
        accessibilityJob?.cancel()
        accessibilityJob = coroutineScope.launch {
            delay(A11Y_TIME_SHORT_MS) // 给旋转布局更多时间稳定（更换屏向）
            checkForSemanticsChanges()
        }
        
        // 坐标刷新脏然：旋转后 ArkUI 缓存了旧界面坐标，读屏焦点环位置偶 s 内居旧位置。
        // 不作为 accessibilityJob 的一部分，避免被 onSemanticsChange 干撤。
        val savedFocusId = accessibilityFocusedId
        if (savedFocusId > 0) {
            coordinateRefreshJob?.cancel()
            coordinateRefreshJob = coroutineScope.launch {
                // 500ms 后：旋转动画 + 布局均应已完成，用新坐标重发 FOCUSED 修正熹朵游标偏移。
                delay(A11Y_TIME_MEDIUM_MS)
                val fid = accessibilityFocusedId
                if (fid > 0 && fid == savedFocusId) {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "onConfigurationUpdate: coordinate refresh pulse for focusId=$fid")
                    }
                    currentSemanticsNodesInvalidated = true
                    _allSemanticsNodes = null
                    val rootId = semanticsOwner.rootSemanticsNode.id
                    sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = fid)
                    sendEvent(fid, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                }
            }
        }
    }

    /**
     * Handler for screen rotation.
     * Invalidates caches and triggers re-scan to refresh focus coordinates after rotation.
     * Preserves the current focus ID so ArkUI can re-query its new bounds.
     */
    internal fun onOrientationChanged(orientation: androidx.compose.ui.platform.InterfaceOrientation) {
        if (!accessibilityEnabled) return
        
        // 1. 根源级去重拦截：如果横竖屏的物理属性与上一次完全一致，说明这只是一次冗余的系统确认通知，直接拦截！
        if (lastPhysicalOrientation != null && lastPhysicalOrientation == orientation) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "onOrientationChanged (DEDUPLICATED): Suppressed redundant orientation notification. " +
                        "Orientation remains $orientation."
                )
            }
            return
        }
        
        // 2. 记录并更新物理状态，放行第一次真实切屏
        lastPhysicalOrientation = orientation
        isCurrentlyLandscape = orientation == androidx.compose.ui.platform.InterfaceOrientation.LandscapeLeft ||
            orientation == androidx.compose.ui.platform.InterfaceOrientation.LandscapeRight
        
        lastLayoutActivityTimeMs = nowMs // P0 FIX: Update layout timestamp so checkForSemanticsChanges knows it's a massive layout transient
        val savedFocusId = if (accessibilityFocusedId > 0) accessibilityFocusedId else lastKnownValidAccessibilityFocusedId
        
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "onOrientationChanged: detected ${if (isCurrentlyLandscape) "LANDSCAPE" else "PORTRAIT"} mode ($orientation)")
            kLog.d(
                "ComposeA11y:",
                "onOrientationChanged: invalidating caches for rotation (accessibilityFocusedId=$accessibilityFocusedId, " +
                    "lastKnownValid=$lastKnownValidAccessibilityFocusedId -> savedFocusId=$savedFocusId)"
            )
        }
        
        // Clear sticky bounds cache to force re-query of new coordinates
        if (stickyFocusBoundsId > 0) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "onOrientationChanged: clearing sticky bounds cache for focusId=$stickyFocusBoundsId")
            }
            stickyFocusBounds = null
            stickyFocusBoundsId = -1
            stickyFocusBoundsCachedAtMs = 0L
        }
        
        // Cancel any pending coordinate refresh and rotation focus job
        coordinateRefreshJob?.cancel()
        rotationFocusJob?.cancel()

        // Snapshot focus ID now, before the coroutine runs, so rapid rotations always use the latest target.
        val rotationSavedFocusId = savedFocusId
        
        // 设置焦点锁：在旋转期间双向守卫目标节点（CLEAR 假成功 + GAIN 阻断），到期后由 Pulse 刷新坐标并重播报。
        // 窗口长度 = 旋转动画(~300ms) + 无障碍重扫(~200ms) + 安全余量(~500ms) ≈ A11Y_TIME_LONG_MS。
        // 时间窗口到期自动失效，无需手动清除。
        if (rotationSavedFocusId > 0) {
            focusLockTargetId = rotationSavedFocusId
            focusLockUntilMs = nowMs + A11Y_TIME_LONG_MS
        }
        
        // After rotation, invalidate all caches but preserve focus ID.
        rotationFocusJob = coroutineScope.launch {
            // 延迟 300ms：系统旋转布局基本稳定后立刻触发，抢在读屏准备 fallback 朗读 Title 之前把焦点重新锚定并朗读正确节点！
            delay(A11Y_TIME_SHORT_MS)

            val focusId = rotationSavedFocusId
            if (focusId > 0) {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "Rotation focus correction (Pulse): re-anchoring focus for id=$focusId")
                }
                currentSemanticsNodesInvalidated = true
                _allSemanticsNodes = null

                // 物理焦点恢复：执行完整的 5 步信号组合拳，瞬间将焦点焊死在目标上并开口朗读
                forceRestoreAccessibilityFocusSignals(focusId)
            }
        }
    }
    
    /**
     * 通知 ArkUI 语义树自 [elementId] 到根的路径上内容已变。历史上对每个祖先各发一条 [PAGE_CONTENT_UPDATE]，
     * 会导致同一帧内几十条 NDK 与「路径上每个 id 各刷一次」的读屏行为，表现为焦点在 TopBar 与列表项之间乱跳。
     * 改为只发**一条**根级 [PAGE_CONTENT_UPDATE]，由系统按需 findNodeById 拉平树。
     */
    private fun sendPathUpdate(elementId: Int) {
        val rootId = semanticsOwner.rootSemanticsNode.id
        val node =
            getSemanticsNode(elementId) ?: run {
                logFocusTargetResolution("sendPathUpdate_aborted_no_node", elementId)
                if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                    sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE)
                }
                return
            }
        val effectiveParentId = if (node.semanticsNode.id == rootId) {
            HOST_VIEW_PARENT_ID
        } else {
            getEffectiveParentId(node.semanticsNode)
        }

        if (effectiveParentId != HOST_VIEW_PARENT_ID && effectiveParentId != -1) {
            sendPathUpdate(effectiveParentId)
        }
        // 原先在此对 [elementId] 发送 PAGE_CONTENT；现合并为根级单发，见函数注释。
        if (elementId == rootId) {
            if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE)
            }
        }
    }

    companion object {
        // ---------------------------------------------------------------------------
        // 日志开关（仅影响 kLog/HiLog；默认均 false 以便 release 整块字符串被 DCE）
        // ---------------------------------------------------------------------------
        /** 本地排查二级页焦点解析：缓存 / unplaced / 遍历缺失等上下文。 */
        private const val COMPOSE_A11Y_FOCUS_LOOKUP_DIAG = false
        /**
         * 为 true：在 [createNodeInfo] 中通过 [logAccessibilityBoundsDiagnostics] 打印 setScreenRect 与 boundsInWindow 等对比，
         * 并检测 RECT_CHANGED_AFTER_PREV。与 [COMPOSE_A11Y_BOUNDS_ATTRS_DIAG] 独立。
         * 默认 false；Lazy 跨行回切排查时临时打开。
         */
        private const val COMPOSE_A11Y_BOUNDS_DIAG = false
        /** 为 true：在 [populateArkUIAccessibilityElementInfo] 对每个节点打印一行 A11Y_ATTRS（量极大）。 */
        private const val COMPOSE_A11Y_BOUNDS_ATTRS_DIAG = false
        /** overlay / pageShow 回焦纠偏相关日志。默认 false。 */
        private const val COMPOSE_A11Y_TRACE_FOCUS_RESTORE = false
        /** Find / Execute / sendEvent 等 NDK 热路径 debug。 */
        private const val COMPOSE_A11Y_HOTPATH_TRACE = false
        /** 语义扫描、导航 stableScan、旋转、dispose、边界 handoff 等非热路径 debug。 */
        private const val COMPOSE_A11Y_INTERNAL_DIAG = false
        /**
         * 为 true：打印 [maybeEnsureVisibleAfterGainAccessibilityFocus] / [ensureVisible] 跳过原因、是否滚动、二次 pass 等。
         * 与 [COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS] 独立，仅影响日志。默认 false。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_DIAG = false
        /**
         * 为 true：打印 `PAGE_CONTENT_DIAG`（added/removed/changedRoots 与各 emit 分支）。
         * Toast/Snackbar 与 [PAGE_CONTENT_UPDATE] 判定排查用。默认 false。
         */
        private const val COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG = false

        // ---------------------------------------------------------------------------
        // 无障碍标准时间档位 (A11y Time Tiers)
        // ---------------------------------------------------------------------------
        /** 精准防抖窗口 (48ms)：对应约 3 帧的时间，用于语义树刷新的最小防抖。 */
        private const val A11Y_TIME_DEBOUNCE_MS = 48L
        /** 极短窗口 (150ms)：用于极瞬时的状态缓存或宽限期。 */
        private const val A11Y_TIME_TINY_MS = 150L
        /** 快速窗口 (300ms)：用于高频信号过滤或快速重锚定。 */
        private const val A11Y_TIME_SHORT_MS = 300L
        /** 标准窗口 (500ms)：主力业务窗口，用于布局变动抑制、焦点清除冷却等。 */
        private const val A11Y_TIME_MEDIUM_MS = 500L
        /** 稳定窗口 (1000ms)：用于对话框恢复、页面加载后的长期稳定保护。 */
        private const val A11Y_TIME_LONG_MS = 1000L
        /** 长期窗口 (2000ms)：用于连续性导航保护或最大异常等待窗。 */
        private const val A11Y_TIME_EXTENDED_MS = 2000L

        // ---------------------------------------------------------------------------
        // 核心布局与信号控制（原 top-level 迁移）
        // ---------------------------------------------------------------------------
        /** 布局变动剧烈期窗口：在此窗口内（如键盘弹出、旋转、列表插入），抑制某些容易导致焦点跳变的“自动校准”逻辑。*/
        private const val COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS = A11Y_TIME_MEDIUM_MS
        /** 焦点清除冷却期：ArkUI 在快速导航时可能连发 CLEAR，在此窗口内对同 ID 的 CLEAR 进行静默处理。 */
        private const val COMPOSE_A11Y_FOCUS_CLEAR_COOLDOWN_MS = A11Y_TIME_MEDIUM_MS
        /** 根节点内容更新冷却期：防止在短时间内连发全页刷新导致的朗读重叠。 */
        private const val COMPOSE_A11Y_ROOT_PAGE_CONTENT_COOLDOWN_MS = A11Y_TIME_MEDIUM_MS

        // ---------------------------------------------------------------------------
        // Overlay / pageShow：焦点护栏（行为，非日志）
        // ---------------------------------------------------------------------------
        /** overlay 关闭后短窗口内，若宿主试图把焦点回退到 Back，则维持在刚恢复的父页锚点。 */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_ENABLED = true
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_WINDOW_MS = A11Y_TIME_LONG_MS
        /** 基础窗口后，若宿主仍以小间隔持续误发 GAIN，则续期；静默超过该值则退出 guard。 */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_EXTEND_IDLE_MS = A11Y_TIME_SHORT_MS
        /** overlay restore guard 绝对上限，防止在异常设备上无限续期。 */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_MAX_WINDOW_MS = A11Y_TIME_EXTENDED_MS
        /**
         * 为 true：overlay 恢复后短窗内，若内部焦点已在锚点而宿主仍对其它 id 发 GAIN（纠偏后 effective==当前焦），
         * 不再补发 2048/32768/FOCUS_NODE/ANNOUNCE，避免 1.log 式「Minimal dialog…」连读（依赖 [COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_HOST_REANCHOR_MS]）。
         */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_REDUNDANT_HOST_REANCHOR = true
        /** 相对 [lastOverlayDismissRestoredAtMs]：仅在此 ms 内抑制上述补发；超时后仍补发以对齐滞后的宿主。 */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_HOST_REANCHOR_MS = A11Y_TIME_SHORT_MS
        /** requested!=effective 时 **2048(requestFocus)** 的最小间隔；FOCUSED/32768 不受此限。 */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_REANCHOR_MIN_INTERVAL_MS = A11Y_TIME_SHORT_MS
        private const val COMPOSE_A11Y_PAGE_SHOW_GAIN_GUARD_ENABLED = true
        private const val COMPOSE_A11Y_PAGE_SHOW_GAIN_GUARD_WINDOW_MS = A11Y_TIME_MEDIUM_MS
        /** 宿主 CLEAR 后若立刻回灌同 id GAIN，按一次性令牌直接吞掉。 */
        private const val COMPOSE_A11Y_SUPPRESS_STALE_REGAIN_AFTER_HOST_CLEAR = true
        /**
         * 在「曾真清当前焦」的 [suppressStaleRegainAfterClear]（锚点仅当吞前
         * [lastClearedFocusedIdForSequentialTraversal]==elementId 时记录）之后的毫秒数内，若宿主在已清掉 CLEAR 令牌后又对**同一**
         * virtualId 发 GAIN（内部焦为 -1 **或** 仍为同 id：CLEAR 与 GAIN 乱序时 1.log 09:12:24.930→25.004），继续吞并 return true，避免第二遍 XComponent 65536。
         * 0 关闭。新 CLEAR 会为同 id 置 [lastHostClearActionElementId]，本逻辑要求 `lastHostClearActionElementId != elementId` 以免挡合法首跳。
         */
        private const val COMPOSE_A11Y_SUPPRESS_HOST_GAIN_REPLAY_MS_AFTER_STALE_SUPPRESS = A11Y_TIME_SHORT_MS
        /**
         * 宿主 [GAIN_ACCESSIBILITY_FOCUS] 已走全路径并对**同一请求 id** 发出 [ACCESSIBILITY_FOCUSED] 后，在 **本毫秒数** 内若
         * [accessibilityFocusedId] 为 -1 **或** 仍为该 id（第二拍 GAIN 早于对应 CLEAR 落库）、且 [lastHostClearActionElementId] 未再置为同 id，再收到同 id GAIN 则直接吞。
         * 补 [replay storm]：不依赖 stale 锚是否立住。0 关闭。
         */
        private const val COMPOSE_A11Y_SUPPRESS_HOST_DUPLICATE_GAIN_SAME_REQUESTED_ID_MS = A11Y_TIME_MEDIUM_MS
        /** pageShow：仅当已用 GAIN 路径写入 seed 时，吞掉紧随其后的同 id 被动 CLEAR（见 [pendingPageShowAutoFocusedIdForClearSuppress]）。 */
        private const val COMPOSE_A11Y_SUPPRESS_PASSIVE_CLEAR_AFTER_PAGE_SHOW_AUTO_FOCUS = true
        /** pageShow 时若当前焦点仍稳定有效，则不做 identity refresh，避免重复播报 title。 */
        private const val COMPOSE_A11Y_SKIP_IDENTITY_REFRESH_WHEN_FOCUS_STABLE_ON_PAGE_SHOW = true
        /** 全局：同节点连续 ACCESSIBILITY_FOCUSED 去重，避免返回页/重锚链导致重复朗读 title。 */
        private const val COMPOSE_A11Y_DEBOUNCE_DUPLICATE_FOCUSED_EVENT = true
        /**
         * 1.log：宿主对 title 连发 CLEAR/GAIN 时 [lastSentAccessibilityFocusedEventId] 会在 CLEAR 路径被清空，
         * debounce 无法跨风暴去重。本开关在「同一广播键」下对同 virtualId 的 FOCUSED 只放行第一次；
         * 键仅在 [requestIdentityRefresh] 成功体中递增（不在「换 id」时递增，避免 diff 补发其它节点 FOCUSED 顶掉 key）。
         */
        private const val COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY = true
        /**
         * 非「宿主 CLEAR 置 pending 后的重同步」路径：成功发出 [ACCESSIBILITY_FOCUSED] 后，同一 virtualId 在 **本毫秒数** 内不再发送下一包。
         * pending 重同步由 [pendingHostClearResyncThisSend] 快照区分，以免误挡 CLEAR 后该放行的一包。
         * 设为 0 关闭。
         */
        private const val COMPOSE_A11Y_THROTTLE_REPEAT_FOCUSED_SAME_ID_MS = A11Y_TIME_TINY_MS
        /**
         * 任意路径成功发出 [ACCESSIBILITY_FOCUSED] 后，同一 virtualId 在 **本毫秒数** 内不再发送下一包（含 pending 重同步与 GAIN 直达），
         * 挡 1.log 多波宿主 GAIN 间隔大于旧 MIN_GAP 仍各读 title。[requestIdentityRefresh] 会重置锚点。0 关闭。
         */
        private const val COMPOSE_A11Y_SAME_VIRTUAL_ID_FOCUSED_GLOBAL_COOLDOWN_MS = A11Y_TIME_MEDIUM_MS
        /**
         * 首帧 [checkForSemanticsChanges]（_previousSemanticsNodes==null）时，若宿主 GAIN 已把 [accessibilityFocusedId]
         * 写到与 [findInitialFocusCandidate] 相同 id，则不再发 [sendFullPageRefreshEvents]（避免与宿主叠读 title）。
         * [forceInitialFocus] 为 true（stableScan 赢家）时仍强制走完整落焦链。
         */
        private const val COMPOSE_A11Y_SKIP_REDUNDANT_INITIAL_FOCUS_WHEN_ALREADY_FOCUSED = true
        /**
         * [requestIdentityRefresh]/[sendFullPageRefreshEvents] 已发语义根 2048 后，首帧 [checkForSemanticsChanges]（previous=null）
         * 若再发 32+2048 会与宿主叠读/重对焦（1.log 约 692ms 间隔）。本窗口内跳过 null 分支的 [emitMajorPageStructuralSignal]+根 2048。
         * 设为 0 关闭。
         */
        private const val COMPOSE_A11Y_SUPPRESS_REDUNDANT_NULL_BRANCH_PAGE_REFRESH_MS = A11Y_TIME_LONG_MS
        /**
         * 为 true：首帧 null 分支因 [COMPOSE_A11Y_SUPPRESS_REDUNDANT_NULL_BRANCH_PAGE_REFRESH_MS] 跳过根 32+2048 时，
         * Initial 落焦不再发第二包根 [PAGE_CONTENT_UPDATE]，仅 [sendPathUpdate]+[ACCESSIBILITY_FOCUSED]。
         */
        private const val COMPOSE_A11Y_INITIAL_FOCUS_LIGHTWEIGHT_AFTER_REDUNDANT_NULL_SUPPRESS = true
        /**
         * 为 true：本页 [requestIdentityRefresh] 之后记入 [hostStaleRegainSuppressedIdsThisRefresh] 的 id，
         * 若首帧 Initial 候选与之相同则轻量路径不再补发 [ACCESSIBILITY_FOCUSED]（多轮 stale 用集合避免只记最后一次 id）。
         */
        private const val COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED = true
        /**
         * 为 true：轻量 Initial 下只要 [hostStaleRegainSuppressedIdsThisRefresh] 非空（本页曾吞过任意 stale GAIN），
         * 即跳过补发 [ACCESSIBILITY_FOCUSED]，不要求候选 id 与集合元素一致。
         * 1.log：宿主反复试探 title(10) 而 [findInitialFocusCandidate] 常为 List 等其它 id，仅「候选∈集合」挡不住叠焦感。
         * false：仅当 candidate.id ∈ 集合时跳过。
         */
        private const val COMPOSE_A11Y_LIGHTWEIGHT_INITIAL_SKIP_FOCUSED_WHEN_ANY_STALE_REGAIN = true

        // ---------------------------------------------------------------------------
        // ensureVisible：视口留白、单次 ScrollBy 上限、获焦后是否滚入视口
        // ---------------------------------------------------------------------------
        /**
         * 总开关：是否允许 CMP 在无障碍焦点切换时手动调用 ScrollBy 确保元素可见。
         * 目前为 Workaround 方案，默认关闭，等待 OHOS 提供原生的 ScrollToNode API。
         */
        private const val COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN = false

        /**
         * [ensureVisible] 底边留白 = min(视口高度 × 本系数, [COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP])。
         * 嵌套小列表（如高约 100px）留白随视口缩小；全屏列表再由 max dp 封顶。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_FRACTION_OF_VIEWPORT = 0.08f // Reduced from 0.18f

        /** 底边留白上限（dp），与视口比例取 min，避免超大滚动区域留白过大。设为 0 表示仅用比例、不按 dp 封顶。 */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP = 40f // Reduced from 200f

        /**
         * 单次 [SemanticsActions.ScrollBy] 相对滚动视口宽/高的最大比例（0.5≈半屏），与分帧 [maybeEnsureVisibleAfterGainAccessibilityFocus] 配合。
         * 设为 0 表示不限制（恢复单次滚满差值）。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT = 0.5f

        /**
         * 为 true：无障碍焦点落到节点后尝试 [ensureVisible]（等价 Android ACTION_SHOW_ON_SCREEN），
         * 利于列表内连续切焦点时列表随动并触发 Lazy 预取。若与导航落地冲突可改 false。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS = COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN

        /**
         * 为 true：对**仅声明横向**滚动轴的祖先（`HorizontalScrollAxisRange`且无`VerticalScrollAxisRange`，如 LazyRow）
         * 不执行 [ensureVisible] / [ensureVisibleForRootScreenEdgeComfort] 的 ScrollBy，避免 RTL/Lazy 与宿主几何叠加以致丢焦；
         * 嵌套「外层竖滚 + 内层横滚」时仍会对竖滚祖先滚入视口。设为 false 则恢复横向 show-on-screen。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL = true

        // ---------------------------------------------------------------------------
        // CLEAR → GAIN：同滚动容器纠偏、显式点击旁路、ANNOUNCE
        // ---------------------------------------------------------------------------
        /**
         * 为 true：当宿主在 CLEAR 当前焦点后短窗口内把 GAIN 回退到顶部外层节点时，
         * 将目标纠偏到与被 CLEAR 节点同滚动容器内的邻项（优先 +1，再 -1）。
         * 仅在“requested 索引靠前 + cleared 索引靠后”时生效，避免干扰正常导航。
         */
        private const val COMPOSE_A11Y_GAIN_FOCUS_KEEP_WITHIN_SCROLL_CONTAINER_AFTER_CLEAR = false

        /** 与 [COMPOSE_A11Y_GAIN_FOCUS_KEEP_WITHIN_SCROLL_CONTAINER_AFTER_CLEAR] 配套：CLEAR→GAIN 纠偏时间窗（ms）。 */
        private const val COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_AFTER_CLEAR_WINDOW_MS = A11Y_TIME_MEDIUM_MS

        /** CLEAR 节点两侧在线性序扫描候选邻项的最大步数（同容器优先）。 */
        private const val COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_NEARBY_SCAN_SPAN = 8

        /** 为 true：当 GAIN 目标被 override 到内部节点后，补发 ANNOUNCE 纠正语音播报内容。 */
        private const val COMPOSE_A11Y_ANNOUNCE_ON_GAIN_OVERRIDE = true

        /** 显式用户动作（点击/长按）后，本窗口内若 requested 命中同 id，则不做“防外跳”override。 */
        private const val COMPOSE_A11Y_GAIN_FOCUS_EXPLICIT_ACTION_BYPASS_WINDOW_MS = A11Y_TIME_MEDIUM_MS
        /** 连续 override 的内部落点连续性有效期（ms）。 */
        private const val COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_CONTINUITY_WINDOW_MS = A11Y_TIME_EXTENDED_MS
        /** 外部 requested 误跳回流时，短窗口内优先复用当前内部焦点，避免拉回后再跳项。 */
        private const val COMPOSE_A11Y_GAIN_FOCUS_REUSE_CURRENT_FOCUS_WINDOW_MS = A11Y_TIME_LONG_MS

        // ---------------------------------------------------------------------------
        // 读屏手指离开 XComponent：HOVER_EXIT 护栏
        // ---------------------------------------------------------------------------
        /**
         * HOVER_EXIT 护栏：内部滚动容器内连续切焦点时，忽略短暂边界退出导致的清焦点，
         * 避免宿主把后续顺序导航锚点续到外部节点链。
         */
        private const val COMPOSE_A11Y_HOVER_EXIT_CLEAR_GUARD_ENABLED = true
        private const val COMPOSE_A11Y_HOVER_EXIT_NATIVE_HANDOFF_FRESH_WINDOW_MS = A11Y_TIME_MEDIUM_MS

        // ---------------------------------------------------------------------------
        // 嵌套滚动：向外层发 SCROLLED 的策略
        // ---------------------------------------------------------------------------
        /**
         * 典型：外层 `Column.verticalScroll` + 内层 `LazyColumn`（≥2 个 ScrollBy 祖先）。
         * [ensureVisible] / [ensureVisibleForRootScreenEdgeComfort] 仍会对各层调用 ScrollBy 把焦点滚入视口，
         * 但对**外层**容器发 [ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SCROLLED] 时，ArkUI 易把无障碍上下文绑到整页大 List，
         * 读屏体感「焦点被外层抢走」（1.log：`eventType=4096` → `componentType:List` 外层）。
         * 为 true：仅当本次 ScrollBy 的容器为**最内层**滚动祖先时才发 SCROLLED；外层只滚不发事件。
         */
        private const val COMPOSE_A11Y_NESTED_SCROLL_SUPPRESS_OUTER_SCROLLED_EVENT = true

        // ---------------------------------------------------------------------------
        // 线性顺序：下一项预滚、辅助 CLEAR 预滚距离
        // ---------------------------------------------------------------------------
        /**
         * 为 true：在已知线性「下一项」语义 id 时先 [ensureVisible]（早于下一项 GAIN）：
         * - [findNextFocusAccessibilityNode] 命中下一项时；
         * - [CLEAR_ACCESSIBILITY_FOCUS] 时 [prefetchLinearNeighborsBidirectionalOnClear]（前/后邻项双向试探）。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_LINEAR_NEIGHBOR = false

        /**
         * 辅助 CLEAR（cleared ≠ 当前无障碍焦点）时：仅当 cleared 与当前焦点在 [linearFocusableNodesForNavigation] 上的
         * 索引距离 ≤ 本值才预滚 cleared，避免宿主清掉远处 id 时误滚整页。大于本值则跳过（1.log：61 与 72 常隔 2～4 项）。
         */
        private const val COMPOSE_A11Y_AUXILIARY_CLEAR_PREFETCH_MAX_LINEAR_DISTANCE = 8

        // ---------------------------------------------------------------------------
        // 落焦后视口「安全带」补滚（screen edge comfort）
        // ---------------------------------------------------------------------------
        /**
         * 为 true：在 [maybeEnsureVisibleAfterGainAccessibilityFocus] 分帧中，在 [ensureVisible] 之后若当前焦点矩形相对
         * 最近滚动视口距上/下边小于安全带，再沿滚动祖先 ScrollBy（不依赖下一焦点、不猜上/下滑）。
         */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_AFTER_GAIN = COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN

        /** 与视口上边/下边保留的最小距离（dp）。 */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_AFTER_GAIN_DP = 72f

        /** 安全带与 `max(dp, 焦点高度×本比例)` 取 max；使「贴底」判定与当前焦点框尺寸相关，而非固定视口比例。 */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_FRACTION_OF_ELEMENT_HEIGHT = 0.22f

        /** 单侧安全带相对视口高度的上限，避免 1.log 中 `0.18×视口` 误作 inset 导致 safePx≈半屏、反复同一 dy。 */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_MAX_INSET_FRACTION_OF_VIEWPORT = 0.20f

        /** 落焦后补滚单次 ScrollBy 相对视口宽/高的上限（可高于 [COMPOSE_A11Y_ENSURE_VISIBLE_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT]）。 */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT = 0.92f

        // ---------------------------------------------------------------------------
        // 滚后布局稳定、FOCUS_NODE 收尾、是否补发 ACCESSIBILITY_FOCUSED
        // ---------------------------------------------------------------------------
        /**
         * ScrollBy 后延迟再读 bounds / 再通知宿主（毫秒）。Lazy 滚动后一帧内 adjustedBounds 常仍滞后，16ms 偏紧；
         * 与 [sendAccessibilityFocusBoundsRefreshAfterScroll] 配合略拉长以提高绿框与节点一致概率（1.log：32ms 末帧仍偏）。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS = A11Y_TIME_DEBOUNCE_MS

        /**
         * 在 [maybeEnsureVisibleAfterGainAccessibilityFocus] 内若发生过 ScrollBy，于
         * [sendAccessibilityFocusBoundsRefreshAfterScroll] 之后再延迟本毫秒数并仅发一条 [FOCUS_NODE_UPDATE]；
         * 0 表示关闭。用于 Lazy 多档补滚后几何再收敛一拍的收尾。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_TRAILING_FOCUS_NODE_MS = 56L

        /**
         * 为 true：[ensureVisible] / 安全带滚完后发 [ACCESSIBILITY_FOCUSED] 再发 [FOCUS_NODE_UPDATE]（见 [onOrientationChanged] 注释）。
         * 为 false：仅 FOCUS_NODE_UPDATE，若读屏对同一控件重复「聚焦」播报可改 false。
         */
        private const val COMPOSE_A11Y_POST_SCROLL_RESEND_ACCESSIBILITY_FOCUSED = true

        // ---------------------------------------------------------------------------
        // 线性预滚：多轮 ensureVisible、滚后重查 bounds
        // ---------------------------------------------------------------------------
        /** [tryPrefetchEnsureVisibleForLinearNeighbor] 内对同一 id 连续 [ensureVisible] 的最大轮数（Lazy 多帧收敛）。 */
        private const val COMPOSE_A11Y_PREFETCH_ENSURE_VISIBLE_MAX_PASSES = 4

        /**
         * 为 true：线性预滚 [ensureVisible] 若实际 ScrollBy 后，对该 id 重查 bounds 并发送 [FOCUS_NODE_UPDATE]，减少下一帧 GAIN 仍用旧坐标。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_REFRESH_BOUNDS_AFTER_SCROLL = true

        // ---------------------------------------------------------------------------
        // 上报 ArkUI 的矩形：GAIN 后刷新
        // ---------------------------------------------------------------------------
        /**
         * 为 true：[GAIN_ACCESSIBILITY_FOCUS] 在发送 [ACCESSIBILITY_FOCUSED] 后再发一次 [FOCUS_NODE_UPDATE]，促使宿主用布局后 rect。
         */
        private const val COMPOSE_A11Y_GAIN_FOCUSED_BOUNDS_REFRESH = true

        // ---------------------------------------------------------------------------
        // ensureVisible 二次布局重试；STICKY 路径是否要求 isPlaced
        // ---------------------------------------------------------------------------
        /**
         * 为 true：首帧 [ensureVisible] 后再延迟一帧重试一次（Lazy 组合后 bounds/裁剪可能变化）。
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_POST_LAYOUT_RETRY = true

        /**
         * 为 true 时：[findFocusedAccessibilityNode] 的 STICKY 路径在窗口外要求 [LayoutNode.isPlaced] 与有效几何同时成立，
         * 减轻未 placement Lazy 项当 STICKY 时宿主 -10002 / 绿框错位。导航落地 / pending / 新焦 500ms 内仍放宽（与空 rect 宽容一致）。
         * 若与 Lazy 首帧抢焦冲突可改 false。
         */
        private const val COMPOSE_A11Y_STICKY_REQUIRES_PLACED = true

        // ---------------------------------------------------------------------------
        // Overlay 页面事件：PAGE_OPEN / PAGE_STATE（Replace / Stack）
        // ---------------------------------------------------------------------------
        /**
         * 为 true 时：Overlay（Dialog/Popup）场景下用 [PAGE_OPEN] 替代 [PAGE_STATE_UPDATE]（Replace）。
         * [COMPOSE_A11Y_OVERLAY_PAGE_EVENT_STACK] 为 true 时在 OPEN 后再发 STATE（Stack）。
         */
        private const val COMPOSE_A11Y_OVERLAY_PAGE_OPEN_CLOSE_ENABLED = true

        /** 为 true 时：在 Replace 基础上再发一次 PAGE_STATE（仅用于对照读屏行为）。 */
        private const val COMPOSE_A11Y_OVERLAY_PAGE_EVENT_STACK = false

        // ---------------------------------------------------------------------------
        // 瞬时面（Snackbar）与根级 PAGE_CONTENT 抑制策略
        // ---------------------------------------------------------------------------
        /**
         * 为 true 时：PaneTitle + LiveRegion 且非 Dialog 的表面（如 SnackbarHost）只走 ANNOUNCE，
         * 并抑制「仅 Snackbar 增加」时的根级 PAGE_CONTENT 搅动。
         */
        private const val COMPOSE_A11Y_TRANSIENT_PANE_ANNOUNCE_ONLY = true

        /**
         * 实验：本帧移除的语义节点**全部**属于 [transientSnackBarTrackedSemanticsIds] 登记的 Snackbar 子树时，
         * 不向 root 广播 [PAGE_CONTENT_UPDATE]，只对 [keepFocusId] 发子树级 2048（与 transient add / pure_geometry 同类），
         * 减轻 ArkUI 在读屏焦点上先 CLEAR 再 DFS 落到 TopBar Back 的倾向。稳定后改为 false 或收敛为产品策略。
         */
        private const val COMPOSE_A11Y_TRANSIENT_SNACKBAR_DISMISS_SUPPRESS_ROOT_PAGE_CONTENT = true

        // ---------------------------------------------------------------------------
        // 大增量子树：抑制根级 requestFocus（churn / changedRoots 阈值）
        // ---------------------------------------------------------------------------
        /**
         * LazyList/LazyGrid 持续滚动时单帧常出现大量 added+removed（池化复用），或 **added+removed 很少但 changedRoots 很多**
         * （单格池化 + 多子项几何/合并边界抖动，1.log：churn=1、changedRoots=14 仍走 normal_root → Back）。
         * 对 root 发整页 [PAGE_CONTENT_UPDATE]（无论 requestFocus 是否为当前项）易诱发宿主 CLEAR 当前再 DFS 落到 TopBar title。
         * 为 true 且（churn ≥ [COMPOSE_A11Y_LARGE_INCREMENTAL_CHURN_THRESHOLD] **或**
         * changedRoots ≥ [COMPOSE_A11Y_CHANGED_ROOTS_SUBTREE_ONLY_THRESHOLD]）、非 [pageNavigationDetected]、焦点矩形仍有效时：
         * **仅**对 keepFocusId 发一条子树级 2048(requestFocusId=keepFocusId)，不发 root、不补 ACCESSIBILITY_FOCUSED（与 snackbar dismiss / pure_geometry 一致）。
         */
        private const val COMPOSE_A11Y_LARGE_INCREMENTAL_SUPPRESS_ROOT_REQUEST_FOCUS = true

        /** 与 [COMPOSE_A11Y_LARGE_INCREMENTAL_SUPPRESS_ROOT_REQUEST_FOCUS] 配合：`addedIds.size + removedIds.size` 下限。 */
        private const val COMPOSE_A11Y_LARGE_INCREMENTAL_CHURN_THRESHOLD = 10

        /**
         * 与 [COMPOSE_A11Y_LARGE_INCREMENTAL_SUPPRESS_ROOT_REQUEST_FOCUS] 配合：本帧 [diffSemanticsTrees] 返回的 `changedRoots` 数量下限。
         * Lazy 滚动单帧往往 only +1/-1 个语义 id，但列表内多行同时变几何，churn 远小于 [COMPOSE_A11Y_LARGE_INCREMENTAL_CHURN_THRESHOLD]，
         * 仍应走子树-only，避免根级 2048。
         */
        private const val COMPOSE_A11Y_CHANGED_ROOTS_SUBTREE_ONLY_THRESHOLD = 8

        // ---------------------------------------------------------------------------
        // 虚拟根、语义树规模与增量 PAGE_CONTENT
        // ---------------------------------------------------------------------------
        private const val HOST_VIEW_PARENT_ID = -2100000
        private const val TREE_SIZE_CAP_FOR_INCREMENTAL = 32768
        private const val MAX_RECURSIVE_PREFETCH_NODES = 256
        private const val MAX_TEXT_SEARCH_RESULTS = 48
        private const val ENABLE_INCREMENTAL_PAGE_CONTENT_UPDATE = true

        // ---------------------------------------------------------------------------
        // Lazy / 焦点空间恢复：首项索引推算、等距带宽、STICKY 0×0 宽限窗
        // ---------------------------------------------------------------------------
        /**
         * 与 [androidx.compose.foundation.lazy.layout.estimatedLazyScrollOffset] 一致：
         * `firstVisibleItemIndex * 500 + firstVisibleItemScrollOffset`，用于从 [ScrollAxisRange.value] 反推首项索引。
         */
        private const val COMPOSE_LAZY_ACCESSIBILITY_SCROLL_INDEX_QUANTUM = 500f

        /**
         * 与 [COMPOSE_A11Y_SCROLL_RECOVERY_TIE_EXTRA_DIST_SQ] 一起构成「等距」判定带宽：minDist + minDist×fraction + extra。
         * fraction 宜小，避免把整列表都当并列（会再触发读屏序纠偏覆盖几何最优）。
         */
        private const val COMPOSE_A11Y_SCROLL_RECOVERY_TIE_SLACK_FRACTION_OF_MIN = 0.06f

        /** 附加距离平方（约 sqrt(extra) 像素），用于多行 Lazy 几乎等距时的读屏槽位纠偏。 */
        private const val COMPOSE_A11Y_SCROLL_RECOVERY_TIE_EXTRA_DIST_SQ = 28_000f

        /**
         * LazyList/LazyGrid 滚动后焦点节点 bounds 变 0x0 时，[createNodeInfo] 返回旧有效坐标的最长时间（ms）。
         * 窗口内 ArkUI 会复用缓存坐标不触发内置恢复；窗口结束后 [findNearestVisibleAlternativeInTree] 接管。
         * 设为 150ms：足够覆盖 48ms debounce + checkForSemanticsChanges 执行时间。
         */
        private const val STICKY_FOCUS_BOUNDS_GRACE_MS = A11Y_TIME_TINY_MS

        // ---------------------------------------------------------------------------
        // 其他固定参数（与无障碍策略弱耦合）
        // ---------------------------------------------------------------------------
        private const val SCROLL_AMOUNT_DP = 50f
        /** SDK API 24+：Slider rangeInfo 与 text 分离路径门槛（与 ELEMENT_INFO_CHANGE 枚举共存，但 CMP 不发该事件）。 */
        private const val COMPOSE_A11Y_SLIDER_RANGE_INFO_PATH_MIN_API = 24
        /** SDK API 23+：HideFromAccessibility 保持历史 focusable-only；更低版本另设 level/hitTest。 */
        private const val COMPOSE_A11Y_HIDE_FROM_A11Y_EXPLORATION_SUPPRESS_MIN_API = 23
        private const val ACCESSIBILITY_SLIDER_STEPS_COUNT = 20
        private const val SINGLE_SELECTION_MODE = 0
        private const val MULTIPLE_SELECTION_MODE = 1
    }
}

internal val SemanticsNode.isFocusableForAccessibility: Boolean get() {
    val config = config
    if (config.contains(SemanticsProperties.Disabled)) return false
    if (config.contains(SemanticsProperties.InvisibleToUser) || config.contains(SemanticsProperties.HideFromAccessibility)) return false

    return config.contains(SemanticsProperties.Focused) ||

        config.contains(SemanticsActions.OnClick) ||
        config.contains(SemanticsActions.SetText) ||
        config.contains(SemanticsProperties.ContentDescription) ||
        config.contains(SemanticsProperties.Text) ||
        config.contains(SemanticsProperties.Role) ||
        config.contains(SemanticsProperties.PaneTitle) ||
        config.contains(SemanticsProperties.ProgressBarRangeInfo) ||
        config.getOrNull(SemanticsProperties.Selected) != null ||
        config.contains(SemanticsProperties.Heading) ||
        config.contains(SemanticsProperties.CollectionItemInfo) ||
        unmergedConfig.contains(SemanticsProperties.CollectionItemInfo)
}


