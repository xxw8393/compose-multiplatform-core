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
import kotlinx.coroutines.yield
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
 * Same rule as 0abbe66: if [AccessibilityMediator.createNodeInfo] fails during a transition,
 * still send the placeholder element. Otherwise [OH_ArkUI_SendAccessibilityAsyncEvent] is skipped.
 */
private fun isStructuralAccessibilityBroadcast(eventType: platform.arkui.ArkUI_AccessibilityEventType): Boolean {
    return eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_OPEN ||
        eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CLOSE ||
        eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE ||
        eventType == ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE
}

/**
 * A placeholder [ArkUIAccessibilityElementInfo] passed to [sendEvent] without
 * [AccessibilityMediator.createNodeInfo] still needs CAPI [setAccessibilityLevel] and
 * [setHitTestBehavior], matching [SemanticsNode.populateArkUIAccessibilityElementInfo].
 * Real nodes and placeholders use the same hit-test penetration,
 * so a placeholder is not an accessibility hit by default.
 */
private fun ArkUIAccessibilityElementInfo.applySyntheticA11yHitAttrs(
    accessibilityLevel: String = "no",
    hitTestBehavior: String = "Transparent",
) {
    setAccessibilityLevel(accessibilityLevel)
    setHitTestBehavior(hitTestBehavior)
}

/**
 * Sentinel used on the accessibility bridge: a semantics virtual id plus a millisecond timestamp.
 * Inactive when the id is [UNSET] or atMs == 0.
 * [AccessibilityMediator.requestIdentityRefresh] and [clearStaleLocalAccessibilityFocusForInactiveEmbed]
 * share [clear], so the `… = -1` / `0L` pairs are not assigned in several places.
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

    /** True once the timestamp is written. Used before a dt comparison. Matches the historical check. */
    fun hasTimestampAnchor(): Boolean = atMs > 0L

    companion object {
        const val UNSET: Int = -1
    }
}

/**
 * OHOS XComponent accessibility bridge.
 */
internal class AccessibilityMediator(
    internal val semanticsOwner: SemanticsOwner,
    private var provider: ArkUIAccessibilityProvider,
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
     * API 24+ Slider: rangeInfo stays separate from accessibilityText.
     * Overrides stay in sync, and the node is exported together.
     * A value change is announced with TEXT_UPDATE (16) plus setRangeInfo, not ELEMENT_INFO_CHANGE.
     * API 23 and below keep the previous behavior.
     */
    private val useApi24SliderRangeInfoPath: Boolean
        get() = harmonyApiVersion >= COMPOSE_A11Y_SLIDER_RANGE_INFO_PATH_MIN_API

    /**
     * API 22 and below: focusable=false is not enough while the node is hidden.
     * Exploration can still hit level=yes / hitTest=Block.
     * API 23+ keeps focusable-only, so it does not fight the mixed-layout and hit-test choices from that version.
     */
    private val suppressHideFromAccessibilityExplorationHit: Boolean
        get() = harmonyApiVersion < COMPOSE_A11Y_HIDE_FROM_A11Y_EXPLORATION_SUPPRESS_MIN_API

    private val coroutineScope = CoroutineScope(Dispatchers.Main)
    private var accessibilityJob: Job? = null
    private var currentSemanticsNodesInvalidated = true
    /** Bumped on structure/content invalidate; pairs with [overCapExportSyncedEpoch] sticky. */
    private var semanticsStructureEpoch: Int = 0
    /**
     * Structure epoch for which over-cap warm already ran ExportTree full sync without caching
     * the full map. Same epoch + not dirty → skip recount/rebuild on later layout warms.
     */
    private var overCapExportSyncedEpoch: Int = -1
    /**
     * Soft-invalidate FindById: id → [semanticsStructureEpoch] after a live refresh + store.
     * Cleared on each content invalidate so a later play→pause still live-walks once; repeat
     * queries for the same id while still dirty reuse the entry (no root walk).
     */
    private val semanticsIdContentRefreshEpoch = mutableMapOf<Int, Int>()
    /**
     * Per-id live results when [_allSemanticsNodes] is unset (UI Viewer / over-cap). Must not
     * invent a sparse durable map — warm treats map presence as a full table. Cleared with
     * [semanticsIdContentRefreshEpoch] and on full-map adopt.
     */
    private val semanticsIdSparseLiveCache =
        mutableMapOf<Int, SemanticsNodeWithAdjustedBounds>()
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
     * Opened by default via [accessibilityInspectLatchUnattended]. If ArkTS soft-off happens before the
     * Mediator exists and the system sends no Find* while accessibility is off, the latch never opens
     * and UI Viewer cannot read the tree.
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
    /** Deadline after page_show / identity soft-refresh that limits PREFETCH size (ms). */
    private var lightPrefetchUntilMs: Long = 0
    private var lastFocusedIdBeforeNavigation: Int = -1
    
    // Cache for navigation sequences (keyed by rootId — subtree search must not poison root pool).
    private var sortedNodesPool: List<SemanticsNodeWithAdjustedBounds>? = null
    private var sortedNodesPoolRootId: Int = Int.MIN_VALUE
    /**
     * Same source and invalidation contract as [sortedNodesPool], but bound ExportTree placeholders stay
     * (a non-focusable slot still counts). [shouldHandoffForBoundExportTree] uses that to see whether a
     * native subtree sits between two focusable nodes that are adjacent on screen.
     * Drop this cache when the main sequence is rebuilt or cleared
     * (`sortedNodesPool = null`). See [getNodesInVisualOrder].
     */
    private var sortedNodesPoolWithBoundSlots: List<SemanticsNodeWithAdjustedBounds>? = null
    private var sortedNodesPoolWithBoundSlotsRootId: Int = Int.MIN_VALUE
    /** DFS reading order pool (also keyed by rootId). */
    private var sortedDfsPool: List<SemanticsNodeWithAdjustedBounds>? = null
    private var sortedDfsPoolRootId: Int = Int.MIN_VALUE
    /**
     * Structure-change asked to drop navigation order while [isStableScanning]; applied in
     * [flushPendingNavigationOrderInvalidate] after the scan so landing does not rebuild 5×.
     */
    private var pendingNavigationOrderInvalidate: Boolean = false
    /**
     * >0 while building visual/DFS order (or early-stop initial focus). Suppresses per-id live
     * tree walks in [getSemanticsNode]; bulk paths warm once / use an ephemeral snapshot instead.
     */
    private var bulkSemanticsTraversalDepth: Int = 0
    /** Ephemeral id→node map for one bulk pass when [_allSemanticsNodes] is unset (over-cap). */
    private var bulkSemanticsLookupMap: Map<Int, SemanticsNodeWithAdjustedBounds>? = null
    private var navigationProtectionJob: kotlinx.coroutines.Job? = null
    private var stableScanJob: kotlinx.coroutines.Job? = null
    /** Coordinate refresh task after rotation: independent of accessibilityJob, not canceled by onSemanticsChange.*/
    private var coordinateRefreshJob: kotlinx.coroutines.Job? = null
    /** Focus recovery task after rotation (including double pulse), cancel and restart for each rotation to prevent the old Pulse 2 from overwriting the new focus during multiple rapid rotations. */
    private var rotationFocusJob: kotlinx.coroutines.Job? = null
    /**
     * Focus lock: until [focusLockUntilMs], a GAIN for any node other than [focusLockTargetId] is rejected.
     * Set on rotation for the whole double-pulse recovery window (~1500ms). It expires on its own.
     */
    private var focusLockTargetId: Int = -1
    private var focusLockUntilMs: Long = 0L

    /**
     * Window offset (screen coordinates) for this mediator's scene root.
     * Updated via [updateWindowOffset] when the XComponent area changes.
     */
    private var windowOffset: IntOffset = IntOffset.Zero

    /**
     * Sticky bounds: cache the last valid (>1px) adjustedBounds of the focused node.
     * A two-finger LazyGrid scroll can race: bounds are valid when FOCUSED is sent,
     * then 0x0 when ArkUI reads them about 8ms later.
     * Inside [STICKY_FOCUS_BOUNDS_GRACE_MS], return the cached rect so ArkUI does not DFS-restore focus to the title.
     * After that window, [findNearestVisibleAlternativeInTree] takes over on the next checkForSemanticsChanges frame.
     */
    private var stickyFocusBounds: androidx.compose.ui.geometry.Rect? = null
    private var stickyFocusBoundsId: Int = -1
    private var stickyFocusBoundsCachedAtMs: Long = 0L
    /** Id and time of the last CLEAR of the current focus.
     * Detects ArkUI sending the next focus back to the top title. */
    private var lastClearedFocusedIdForSequentialTraversal: Int = -1
    private var lastClearedFocusedAtMs: Long = 0L
    /** Id and time of the last CLEAR that was not the current focus.
     * The host may clear a neighbor before the next GAIN. */
    private var lastAuxiliaryClearedIdForSequentialTraversal: Int = -1
    private var lastAuxiliaryClearedAtMs: Long = 0L
    /** Last explicit user-action target (click or long-press).
     * Separates an intentional move from a bad sequential jump. */
    private var lastExplicitUserActionTargetId: Int = -1
    private var lastExplicitUserActionAtMs: Long = 0L
    /** The timestamp of the last override that occurred. */
    private var lastGainOverrideAtMs: Long = 0L
    /** Effective id from the last override. Later overrides step one item in that order instead of skipping. */
    private var lastGainOverrideEffectiveId: Int = -1
    /**
     * Time of the latest semantics-root [PAGE_CONTENT_UPDATE] sent to the host for any [requestFocusId].
     * The null branch of [checkForSemanticsChanges] drops the duplicate 32+2048
     * that follows [requestIdentityRefresh] (1.log ~692ms).
     */
    private var lastRootPageContentUpdateSentAtMs: Long = 0L
    /** If the host replays GAIN for the same id right after CLEAR, drop that one event
     * so the blue box and the green box are not both shown. */
    private var lastHostClearActionElementId: Int = -1
    /**
     * GAIN virtual ids swallowed by [suppressStaleRegainAfterClear] after [requestIdentityRefresh]
     * and before this frame's Initial pass.
     * The host may already have spoken or focused some of them, including the title.
     * Sending [ACCESSIBILITY_FOCUSED] again
     * for that same candidate on the lightweight Initial path speaks it twice.
     * A set is required: later CLEAR/GAIN rounds overwrite a single id, so the candidate would no longer match.
     */
    private val hostStaleRegainSuppressedIdsThisRefresh: MutableSet<Int> = linkedSetOf()
    /**
     * [COMPOSE_A11Y_SUPPRESS_HOST_GAIN_REPLAY_MS_AFTER_STALE_SUPPRESS]:
     * [suppressStaleRegainAfterClear] sets this anchor
     * only when the current focus was really cleared. After the host drops the CLEAR token it may still send the same
     * id as GAIN within a few hundred milliseconds (second title pass in 1.log).
     * Swallow those while this window is open and no new CLEAR token exists.
     */
    private val staleRegainReplayGuard = A11yVirtualIdMillisAnchor()
    /**
     * [COMPOSE_A11Y_SUPPRESS_HOST_DUPLICATE_GAIN_SAME_REQUESTED_ID_MS]:
     * after a host GAIN has sent FOCUSED on the full path,
     * this anchors a later dispatch of the same requested id. It does not require [staleRegainReplayGuard] to be set.
     */
    private val hostExecutedGainBroadcastDedup = A11yVirtualIdMillisAnchor()
    /** Focus id just restored on the parent page after an overlay closed.
     * For a short window, reject a host fallback to Back. */
    private var lastOverlayDismissRestoredFocusId: Int = -1
    private var lastOverlayDismissRestoredAtMs: Long = 0L
    /** Time of the last GAIN correction from the overlay restore guard.
     * A continuing burst can renew the window; once quiet, leave it. */
    private var lastOverlayDismissGuardOverrideAtMs: Long = 0L
    /** Time of the last 2048 (requestFocus) resent to the host. Kept apart from FOCUSED and 32768
     * so a throttle does not leave the host on Back while the click is moved to the anchor. */
    private var lastOverlayDismissPageContentReanchorSentAtMs: Long = 0L
    /** One-shot click guard issued by the overlay restore guard after it corrects a GAIN. */
    private var pendingOverlayDismissGuardClickRequestedId: Int = -1
    private var pendingOverlayDismissGuardClickAnchorId: Int = -1
    /** One-shot GAIN guard after page-show recovery. Stops the host falling back to Back on the first pass. */
    private var pendingPageShowGainGuardAnchorId: Int = -1
    private var pendingPageShowGainGuardAtMs: Long = 0L
    /** When page show has no focus to restore, record the id that was focused automatically.
     * A later passive CLEAR of that id is ignored. */
    private var pendingPageShowAutoFocusedIdForClearSuppress: Int = -1
    private var pendingPageShowAwaitingAutoFocusSeed: Boolean = false
    /** Last ACCESSIBILITY_FOCUSED node successfully sent to the host.
     * Used to drop a repeated announcement of that same node. */
    private var lastSentAccessibilityFocusedEventId: Int = -1
    /** Wall-clock time in ms of the last ACCESSIBILITY_FOCUSED announcement sent to the host.
     * Repeats of that announcement inside 2500 ms are dropped. */
    private var lastSentAccessibilityFocusedEventTimeMs: Long = 0L
    /** Portrait or landscape after the last physical orientation change.
     * [onOrientationChanged] drops a duplicate system confirmation of the same value. */
    private var lastPhysicalOrientation: androidx.compose.ui.platform.InterfaceOrientation? = null

    /**
     * Paired with [lastCoalescedAccessibilityFocusedVirtualId].
     * Incremented only when [requestIdentityRefresh] succeeds.
     * [lastCoalesced*] updates when FOCUSED is sent. A host CLEAR sets [pendingAllowOneFocusedAfterHostClearVirtualId].
     * [shouldSuppressCoalescedRepeatFocused] drops a FOCUSED whose id matches
     * the last one under the same broadcast key.
     * If that id equals the pending id (the host just CLEARed the current node), consume pending and allow one event,
     * so the next CLEAR then GAIN can still sync the host.
     */
    private var accessibilityFocusedBroadcastCoalesceKey: Int = 0
    private var lastCoalescedAccessibilityFocusedVirtualId: Int = -1
    private var lastCoalescedAccessibilityFocusedBroadcastKey: Int = -1
    /** After the host [CLEAR_ACCESSIBILITY_FOCUS] clears the current focus, allow the next
     * [FOCUSED] for that same id through the coalesce filter, so the host and local state stay aligned. */
    private var pendingAllowOneFocusedAfterHostClearVirtualId: Int = -1
    /**
     * Short throttle anchor for a repeat [ACCESSIBILITY_FOCUSED] of the same virtual id after a successful send.
     * After CLEAR, [accessibilityFocusedId] is often -1, so [COMPOSE_A11Y_DEBOUNCE_DUPLICATE_FOCUSED_EVENT] alone
     * does not stop the storm (1.log).
     */
    /** Anchor for [COMPOSE_A11Y_THROTTLE_REPEAT_FOCUSED_SAME_ID_MS], the short same-id FOCUSED throttle. */
    private val throttledAccessibilityFocusedEmit = A11yVirtualIdMillisAnchor()
    /** Anchor for [COMPOSE_A11Y_SAME_VIRTUAL_ID_FOCUSED_GLOBAL_COOLDOWN_MS], the global same-id FOCUSED cooldown. */
    private val globalSameVirtualIdFocusedCooldown = A11yVirtualIdMillisAnchor()

    private var tempChildIds = LongArray(16)

    private var _allSemanticsNodes: MutableMap<Int, SemanticsNodeWithAdjustedBounds>? = null
    private var _previousSemanticsNodes: Map<Int, SemanticsNodeWithAdjustedBounds>? = null

    /**
     * Semantics ids from the last frame that inserted a transient-only Snackbar. Same ids as [addedIds].
     * On dismiss, [_previousSemanticsNodes] still holds the live [SemanticsNode],
     * but unmergedConfig may already be cleared.
     * [removedSubtreeContainedTransientSnackBarHost] is not enough. Intersect [removedIds] with this set.
     */
    private val transientSnackBarTrackedSemanticsIds = mutableSetOf<Int>()

    /** With [COMPOSE_A11Y_BOUNDS_DIAG]: compare setScreenRect across findNodeById / createNodeInfo.
     * A change is logged as RECT_CHANGED_AFTER_PREV. */
    private var lastBoundsDiagFocusId: Int = -1
    private var lastBoundsDiagSetScreenRect: androidx.compose.ui.unit.IntRect? = null
    
    /** Whether the last rotation was to landscape mode */
    @Volatile
    private var isCurrentlyLandscape: Boolean = false

    /** Throttle for layout-driven PAGE_CONTENT so scroll/animation does not flood NDK each frame. */
    private var lastLayoutDrivenPageContentSentAtMs: Long = 0L

    /**
     * When focus is absent from the a11y map, coalesce one bounds catch-up (optional warm /
     * single-id live) so we avoid per-layout live walks yet still let the focus rect recover
     * after the dirty window.
     */
    private var layoutFocusBoundsRefreshJob: Job? = null

    /** Suppress full-page ContentUpdate from local animation after Click (anti focus-steal). */
    private var temporarilySuppressRootPageContentUpdateUntilMs: Long = 0L

    /** click temporarily stores CLICKED events sent after waiting for redrawing to prevent the system from immediately grabbing the old tree and reading the reverse state */
    private val pendingClickedElementIds = mutableSetOf<Int>()

    /** [notifyNavigationFinished]/[restoreAccessibilityFocusAfterOverlayDismiss]/GAIN Just wait to write [accessibilityFocusedId] The moment is used for STICKY to tolerate the first frame 0×0, avoiding the fight between CLEAR and navigation landing immediately. */
    private var lastInternalFocusAssignmentTimeMs: Long = 0L

    /**
     * Called when the accessibility finger / focus exited the XComponent boundary.
     * Triggers a focus handoff to ArkUI siblings.
     */
    fun onAccessibilityBoundaryExit() {
        if (!accessibilityEnabled || providerUnregistered) return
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
        if (!accessibilityEnabled || providerUnregistered) return
        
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
     * Whether the accessibility tree exports this node, from geometry and layer only.
     * [SemanticsProperties.HideFromAccessibility] is not part of this check.
     * Hide only affects the service side, such as the reader and focus.
     * Treating Hide as visible=false would collide with [SemanticsProperties.InvisibleToUser].
     * DevEco Layout Inspector could not select the node, and [fillChildList] would drop its children.
     * Screen-reader handling of Hide is in [SemanticsNode.isFocusableForAccessibility] and
     * [populateArkUIAccessibilityElementInfo]: focusable is false while hidden.
     * API 22 and below also set level=no and hitTest=None.
     * See [suppressHideFromAccessibilityExplorationHit].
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
            val mapPresent = _allSemanticsNodes != null
            val early = decideSemanticsWarmCap(
                mapPresent = mapPresent,
                contentInvalidated = currentSemanticsNodesInvalidated,
                nodeCount = 0,
                cap = TREE_SIZE_CAP_FOR_INCREMENTAL,
                structureEpoch = semanticsStructureEpoch,
                overCapSyncedEpoch = overCapExportSyncedEpoch,
            )
            when (early) {
                SemanticsWarmCapDecision.UseCachedMap -> return _allSemanticsNodes!!
                SemanticsWarmCapDecision.SkipOverCapAlreadySynced -> {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d(
                            "ComposeA11y:",
                            "allSemanticsNodes skipFullMapSticky epoch=$semanticsStructureEpoch",
                        )
                    }
                    // Over-cap: no cached full map; callers must live-find by id.
                    return emptyMap()
                }
                SemanticsWarmCapDecision.RebuildUnderCap,
                SemanticsWarmCapDecision.SyncExportOnlyOverCap -> Unit
            }
            // Single snapshot: size drives under/over-cap (no prior count walk).
            val snapshot = semanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap()
            when (
                decideSemanticsWarmCap(
                    mapPresent = mapPresent,
                    contentInvalidated = currentSemanticsNodesInvalidated,
                    nodeCount = snapshot.size,
                    cap = TREE_SIZE_CAP_FOR_INCREMENTAL,
                    structureEpoch = semanticsStructureEpoch,
                    overCapSyncedEpoch = overCapExportSyncedEpoch,
                )
            ) {
                SemanticsWarmCapDecision.SyncExportOnlyOverCap -> {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d(
                            "ComposeA11y:",
                            "allSemanticsNodes skipFullMap cap=$TREE_SIZE_CAP_FOR_INCREMENTAL " +
                                "actual=${snapshot.size} epoch=$semanticsStructureEpoch",
                        )
                    }
                    // Drop stale under-cap table so the next early probe cannot UseCachedMap.
                    _allSemanticsNodes = null
                    syncExportTreePlaceholders(snapshot)
                    overCapExportSyncedEpoch = semanticsStructureEpoch
                    currentSemanticsNodesInvalidated = false
                    return snapshot
                }
                SemanticsWarmCapDecision.RebuildUnderCap -> {
                    adoptSemanticsNodesSnapshot(snapshot)
                    currentSemanticsNodesInvalidated = false
                }
                SemanticsWarmCapDecision.UseCachedMap,
                SemanticsWarmCapDecision.SkipOverCapAlreadySynced -> {
                    // Unreachable after snapshot; keep compiler exhaustive.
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
        overCapExportSyncedEpoch = -1
        clearSemanticsIdQueryCaches()
        syncExportTreePlaceholders(map)
    }

    /** Drop per-id FindById refresh marks + sparse live cache (epoch-scoped). */
    private fun clearSemanticsIdQueryCaches() {
        semanticsIdContentRefreshEpoch.clear()
        semanticsIdSparseLiveCache.clear()
    }

    private fun cachedSemanticsNodeForIdQuery(id: Int): SemanticsNodeWithAdjustedBounds? =
        reusedSemanticsNodeAfterIdRefresh(
            durableMapEntry = _allSemanticsNodes?.get(id),
            sparseLiveEntry = semanticsIdSparseLiveCache[id],
        )

    private fun storeSemanticsNodeForIdQuery(id: Int, node: SemanticsNodeWithAdjustedBounds) {
        when (semanticsIdQueryStoreTarget(durableMapPresent = _allSemanticsNodes != null)) {
            SemanticsIdQueryStoreTarget.DurableMap -> _allSemanticsNodes?.put(id, node)
            SemanticsIdQueryStoreTarget.SparseLiveCache -> semanticsIdSparseLiveCache[id] = node
        }
        semanticsIdContentRefreshEpoch[id] = semanticsStructureEpoch
    }

    /**
     * Structure/content dirty. Epoch bumps only on clean→dirty so over-cap sticky cannot
     * skip the next ExportTree sync; repeated marks while already dirty do not churn epoch.
     * Always clears per-id FindById refresh marks so a second content change while dirty
     * still live-resolves once (epoch may be unchanged).
     */
    private fun markSemanticsContentInvalidated() {
        if (!currentSemanticsNodesInvalidated) {
            semanticsStructureEpoch++
        }
        currentSemanticsNodesInvalidated = true
        clearSemanticsIdQueryCaches()
    }

    private fun clearNavigationOrderCaches() {
        sortedNodesPool = null
        sortedNodesPoolRootId = Int.MIN_VALUE
        sortedNodesPoolWithBoundSlots = null
        sortedNodesPoolWithBoundSlotsRootId = Int.MIN_VALUE
        sortedDfsPool = null
        sortedDfsPoolRootId = Int.MIN_VALUE
        pendingNavigationOrderInvalidate = false
    }

    private fun hasNavigationOrderCache(): Boolean =
        sortedNodesPool != null ||
            sortedNodesPoolWithBoundSlots != null ||
            sortedDfsPool != null

    /** Bounds of [nodeId] when the visual/DFS pool was last built (sort-time baseline). */
    private fun navigationOrderSortTimeBounds(nodeId: Int): androidx.compose.ui.geometry.Rect? {
        sortedNodesPool?.firstOrNull { it.semanticsNode.id == nodeId }?.adjustedBounds?.let {
            return it
        }
        sortedNodesPoolWithBoundSlots
            ?.firstOrNull { it.semanticsNode.id == nodeId }
            ?.adjustedBounds
            ?.let { return it }
        sortedDfsPool?.firstOrNull { it.semanticsNode.id == nodeId }?.adjustedBounds?.let {
            return it
        }
        return null
    }

    /**
     * Drop visual/DFS order caches. During [isStableScanning], defer until scan ends so retries
     * can reuse [sortedNodesPool] / early-stop results.
     */
    private fun invalidateNavigationOrderCaches() {
        if (isStableScanning) {
            pendingNavigationOrderInvalidate = true
            return
        }
        clearNavigationOrderCaches()
    }

    private fun flushPendingNavigationOrderInvalidate() {
        if (pendingNavigationOrderInvalidate) {
            clearNavigationOrderCaches()
        }
    }

    /**
     * After defer / soft-invalidate, if map is empty or only dirty: controlled rebuild on non-motion paths
     * to avoid long reliance on O(N) findSemanticsNode… (Hover/FindById can stall the main thread).
     * Full map adopt must go through [adoptSemanticsNodesSnapshot] so ExportTree Bind placeholders stay in sync.
     * Over-cap skips full map: sticky by [semanticsStructureEpoch]; layout callbacks no longer repeatedly count+build temp maps.
     *
     * @return lookup map for an in-flight bulk pass: durable under-cap cache, or the ephemeral
     * over-cap [snapshot] just synced (so FindByText sees nodes added as the tree crossed the
     * cap). Null when over-cap sticky skip left no table — caller may build an ephemeral map.
     */
    private fun warmSemanticsMapIfNeeded(reason: String): Map<Int, SemanticsNodeWithAdjustedBounds>? {
        val mapPresent = _allSemanticsNodes != null
        val early = decideSemanticsWarmCap(
            mapPresent = mapPresent,
            contentInvalidated = currentSemanticsNodesInvalidated,
            nodeCount = 0,
            cap = TREE_SIZE_CAP_FOR_INCREMENTAL,
            structureEpoch = semanticsStructureEpoch,
            overCapSyncedEpoch = overCapExportSyncedEpoch,
        )
        when (early) {
            SemanticsWarmCapDecision.UseCachedMap -> return _allSemanticsNodes
            SemanticsWarmCapDecision.SkipOverCapAlreadySynced -> {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "warmSemanticsMap skipFullMapSticky reason=$reason " +
                            "epoch=$semanticsStructureEpoch",
                    )
                }
                return null
            }
            SemanticsWarmCapDecision.RebuildUnderCap,
            SemanticsWarmCapDecision.SyncExportOnlyOverCap -> Unit
        }
        // Single snapshot: size drives under/over-cap (no prior count walk).
        val snapshot = semanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap()
        when (
            decideSemanticsWarmCap(
                mapPresent = mapPresent,
                contentInvalidated = currentSemanticsNodesInvalidated,
                nodeCount = snapshot.size,
                cap = TREE_SIZE_CAP_FOR_INCREMENTAL,
                structureEpoch = semanticsStructureEpoch,
                overCapSyncedEpoch = overCapExportSyncedEpoch,
            )
        ) {
            SemanticsWarmCapDecision.SyncExportOnlyOverCap -> {
                // Huge trees do not force a full map; keep on-demand find; full-sync ExportTree once per epoch.
                // Must drop any prior under-cap table — otherwise the next early probe
                // UseCachedMap's stale map and FindByText misses nodes only in [snapshot].
                _allSemanticsNodes = null
                syncExportTreePlaceholders(snapshot)
                overCapExportSyncedEpoch = semanticsStructureEpoch
                currentSemanticsNodesInvalidated = false
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "warmSemanticsMap skipFullMap reason=$reason " +
                            "cap=$TREE_SIZE_CAP_FOR_INCREMENTAL actual=${snapshot.size} " +
                            "epoch=$semanticsStructureEpoch",
                    )
                }
                return snapshot
            }
            SemanticsWarmCapDecision.RebuildUnderCap -> {
                adoptSemanticsNodesSnapshot(snapshot)
                currentSemanticsNodesInvalidated = false
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d(
                        "ComposeA11y:",
                        "warmSemanticsMap rebuilt reason=$reason size=${_allSemanticsNodes?.size}",
                    )
                }
                return _allSemanticsNodes
            }
            SemanticsWarmCapDecision.UseCachedMap,
            SemanticsWarmCapDecision.SkipOverCapAlreadySynced -> Unit
        }
        return _allSemanticsNodes
    }

    private fun syncExportTreePlaceholders(map: Map<Int, SemanticsNodeWithAdjustedBounds>) {
        if (!AccessibilityExportTreeBindingManager.affectsSemanticsTree()) return
        val composeId = hostArkUIViewControllerId
        if (composeId.isEmpty()) return
        map.values.forEach { wrapper ->
            syncExportTreePlaceholderForNode(wrapper, composeId, retryPending = false)
        }
        AccessibilityExportTreeBindingManager.retryPendingBinds(composeId)
    }

    /** Single-node ExportTree bind sync (layout path); does not walk the full semantics map. */
    private fun syncExportTreePlaceholderForNode(
        wrapper: SemanticsNodeWithAdjustedBounds,
        composeId: String = hostArkUIViewControllerId,
        retryPending: Boolean = true,
    ) {
        if (!AccessibilityExportTreeBindingManager.affectsSemanticsTree()) return
        if (composeId.isEmpty()) return
        val token = wrapper.semanticsNode.exportTreeTokenOrNull() ?: return
        AccessibilityExportTreeBindingManager.syncPlaceholderFromSemantics(
            composeId = composeId,
            interopInstanceId = token.interopInstanceId,
            bindId = wrapper.semanticsNode.id,
            mediator = this,
        )
        if (retryPending) {
            AccessibilityExportTreeBindingManager.retryPendingBinds(composeId)
        }
    }

    internal fun onAccessibilityExportTreeBindingChanged(bindId: Int, bound: Boolean) {
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "ExportTree bindingChanged bindId=$bindId bound=$bound")
        }
        invalidateNavigationOrderCaches()
        markSemanticsContentInvalidated()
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
        // The criterion must fall on a sequence that is "homologous to the navigation candidate and contains a bound placeholder":
        // _allSemanticsNodes is the BFS sequence of the hierarchicalTraversal, independent of visual contiguity
        // A placeholder can leave the queue before an adjacent pair when the walk crosses
        // a Compose subtree, so the match is missed or wrong.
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
        // Bulk visual/DFS builders: O(1) snapshot only — never N× resolveLive… (appfreeze).
        bulkSemanticsLookupMap?.get(id)?.let { return it }

        // Inspect soft-invalidate marks dirty but keeps the old map: same-id content change (play→pause) if only bounds refresh
        // would keep reading the old description. Content dirty → live-find that id only and put back (partial update, not full-map warm).
        // Same id already live-refreshed in this invalidate round → O(1) reuse; avoid UI Viewer tail queries rescanning from root.
        // Geometry-only (!invalidated) still O(1) hit + bounds refresh.
        // Live walk is for single-id FindById only; bulk paths set [bulkSemanticsTraversalDepth].
        val idRefreshedThisInvalidate = isSemanticsIdRefreshedAtStructureEpoch(
            refreshedAtEpoch = semanticsIdContentRefreshEpoch[id],
            structureEpoch = semanticsStructureEpoch,
        )
        if (shouldLiveResolveSemanticsId(
                contentInvalidated = currentSemanticsNodesInvalidated,
                inBulkTraversal = bulkSemanticsTraversalDepth > 0,
                idAlreadyRefreshedSinceInvalidate = idRefreshedThisInvalidate,
            )
        ) {
            val cached = cachedSemanticsNodeForIdQuery(id)
            val live = resolveLiveSemanticsNodeById(id)
            val chosen = selectSemanticsNodeForIdQuery(
                contentInvalidated = true,
                cached = cached,
                live = live,
            )
            if (chosen != null) {
                // Durable map put when present; else sparse live cache (do not invent a full map).
                storeSemanticsNodeForIdQuery(id, chosen)
                return chosen
            }
            // Live missing: drop the stale entry; prefer miss over returning old "Play".
            _allSemanticsNodes?.remove(id)
            semanticsIdSparseLiveCache.remove(id)
            semanticsIdContentRefreshEpoch.remove(id)
            return null
        }
        if (idRefreshedThisInvalidate) {
            // Content still soft-dirty, but this id was already live-refreshed — reuse entry
            // (durable map or sparse live cache when UI Viewer has no table yet).
            cachedSemanticsNodeForIdQuery(id)?.let { cached ->
                val fresh = cached.semanticsNode.toSemanticsNodeWithAdjustedBounds()
                if (fresh.adjustedBounds != cached.adjustedBounds) {
                    storeSemanticsNodeForIdQuery(id, fresh)
                }
                return fresh
            }
            // Refresh mark without reusable entry (cache cleared underfoot) — live once.
            semanticsIdContentRefreshEpoch.remove(id)
            resolveLiveSemanticsNodeById(id)?.let { live ->
                storeSemanticsNodeForIdQuery(id, live)
                return live
            }
            return null
        }
        // On map hit always recompute the clipped rect for that node (adjustedBounds may be stale after scroll/layout partial updates).
        _allSemanticsNodes?.get(id)?.let { cached ->
            val fresh = cached.semanticsNode.toSemanticsNodeWithAdjustedBounds()
            if (fresh.adjustedBounds != cached.adjustedBounds) {
                _allSemanticsNodes?.put(id, fresh)
            }
            return fresh
        }
        // Bulk + still no map entry: miss (caller warmed / supplied ephemeral). Avoid live scan.
        if (bulkSemanticsTraversalDepth > 0) return null
        return resolveLiveSemanticsNodeById(id)
    }

    /**
     * One warm (or ephemeral snapshot) for visual/DFS / early-stop focus scans so [getSemanticsNode]
     * stays O(1) under soft-invalidate.
     */
    private inline fun <T> withBulkSemanticsTraversal(reason: String, block: () -> T): T {
        val outermost = bulkSemanticsTraversalDepth == 0
        if (outermost) {
            // Prefer the map/snapshot returned by warm (over-cap sync hands back the fresh
            // snapshot). Do not fall back to a stale _allSemanticsNodes — warm clears it.
            bulkSemanticsLookupMap =
                warmSemanticsMapIfNeeded(reason)
                    ?: semanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap()
        }
        bulkSemanticsTraversalDepth++
        try {
            return block()
        } finally {
            bulkSemanticsTraversalDepth--
            if (outermost) {
                bulkSemanticsLookupMap = null
            }
        }
    }

    /** Live-tree lookup by id (placed first, then unplaced soft). */
    private fun resolveLiveSemanticsNodeById(id: Int): SemanticsNodeWithAdjustedBounds? {
        semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(id, allowUnplaced = false)?.let {
            return it
        }
        return semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(id, allowUnplaced = true)
    }

    /**
     * Diagnose second-level page Back etc. focus failures: cache miss vs unplaced vs absent from traversal tree.
     * Flag [COMPOSE_A11Y_FOCUS_LOOKUP_DIAG]; set false in release for DCE.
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
        stopWhen: ((SemanticsNodeWithAdjustedBounds) -> Boolean)? = null,
    ): List<SemanticsNodeWithAdjustedBounds> {
        val cacheable = stopWhen == null
        if (cacheable) {
            if (boundSlots.isEmpty()) {
                if (navigationOrderCacheHit(sortedNodesPoolRootId, sortedNodesPool != null, rootId)) {
                    return sortedNodesPool!!
                }
            } else if (navigationOrderCacheHit(
                    sortedNodesPoolWithBoundSlotsRootId,
                    sortedNodesPoolWithBoundSlots != null,
                    rootId,
                )
            ) {
                return sortedNodesPoolWithBoundSlots!!
            }
        }
        return withBulkSemanticsTraversal("getNodesInVisualOrder") {
            val root = getSemanticsNode(rootId) ?: return@withBulkSemanticsTraversal emptyList()
            val result = mutableListOf<SemanticsNodeWithAdjustedBounds>()

            fun traverse(node: SemanticsNodeWithAdjustedBounds): Boolean {
                result.add(node)
                if (stopWhen?.invoke(node) == true) return true

                // Collect children, but flatten non-semantic containers to bring interactive nodes closer to the root
                val rawChildren = node.semanticsNode.replacedChildren
                val resultIds = mutableListOf<Int>()

                fun collectEffectiveChildren(n: SemanticsNode) {
                    if (!n.isVisible) return
                    val wrapper = getSemanticsNode(n.id) ?: return
                    if (boundSlots.isNotEmpty() && n.id in boundSlots) {
                        // Bound ExportTree placeholder: not focusable itself, but must stay in the criterion sequence by visual position,
                        // otherwise flatten drops it with the native subtree (as today),
                        // and [shouldHandoffForBoundExportTree] cannot see "crossing a native subtree" on the sequence.
                        resultIds.add(n.id)
                        return
                    }
                    if (wrapper.semanticsNode.isFocusableForAccessibility ||
                        wrapper.semanticsNode.config.contains(SemanticsProperties.Text) ||
                        wrapper.semanticsNode.config.contains(SemanticsProperties.ContentDescription)
                    ) {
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
                    val rectA = a.adjustedBounds
                    val rectB = b.adjustedBounds
                    compareVisualReadingOrder(
                        aLeft = rectA.left,
                        aTop = rectA.top,
                        aRight = rectA.right,
                        bLeft = rectB.left,
                        bTop = rectB.top,
                        bRight = rectB.right,
                        traversalIndexA = indexA,
                        traversalIndexB = indexB,
                        rtl = node.semanticsNode.layoutNode.layoutDirection ==
                            androidx.compose.ui.unit.LayoutDirection.Rtl,
                    )
                }

                for (child in sortedChildren) {
                    if (traverse(child)) return true
                }
                return false
            }

            val stoppedEarly = traverse(root)
            result.also {
                // Incomplete early-stop lists must not be pooled. A full walk (stopWhen never hit)
                // is safe to cache even when the caller requested early-stop.
                if (!stoppedEarly) {
                    if (boundSlots.isEmpty()) {
                        sortedNodesPool = it
                        sortedNodesPoolRootId = rootId
                        // Main sequence rebuild == semantics tree changed; placeholder order is necessarily stale.
                        sortedNodesPoolWithBoundSlots = null
                        sortedNodesPoolWithBoundSlotsRootId = Int.MIN_VALUE
                    } else if (cacheable) {
                        sortedNodesPoolWithBoundSlots = it
                        sortedNodesPoolWithBoundSlotsRootId = rootId
                    }
                }
            }
        }
    }

    private fun getNodesInDfsOrder(
        rootId: Int,
        boundSlots: Set<Int> = emptySet(),
        stopWhen: ((SemanticsNodeWithAdjustedBounds) -> Boolean)? = null,
    ): List<SemanticsNodeWithAdjustedBounds> {
        val cacheable = stopWhen == null && boundSlots.isEmpty()
        if (cacheable &&
            navigationOrderCacheHit(sortedDfsPoolRootId, sortedDfsPool != null, rootId)
        ) {
            return sortedDfsPool!!
        }
        return withBulkSemanticsTraversal("getNodesInDfsOrder") {
            val root = getSemanticsNode(rootId) ?: return@withBulkSemanticsTraversal emptyList()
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
                                w.semanticsNode.config.contains(SemanticsProperties.ContentDescription))
                        ) {
                            list.add(child)
                        } else {
                            collect(child)
                        }
                    }
                }
                collect(n)
                return if (list.isEmpty() && n.replacedChildren.isNotEmpty()) n.replacedChildren else list
            }

            fun dfs(node: SemanticsNodeWithAdjustedBounds): Boolean {
                result.add(node)
                if (stopWhen?.invoke(node) == true) return true
                val children = getEffectiveChildren(node.semanticsNode)
                for (child in children) {
                    val wrapper = getSemanticsNode(child.id) ?: continue
                    if (dfs(wrapper)) return true
                }
                return false
            }
            val stoppedEarly = dfs(root)
            result.also {
                // Incomplete early-stop lists must not be pooled; full walks may be.
                if (!stoppedEarly && boundSlots.isEmpty()) {
                    sortedDfsPool = it
                    sortedDfsPoolRootId = rootId
                }
            }
        }
    }

    operator fun contains(elementId: Int): Boolean = getSemanticsNode(elementId) != null

    /**
     * When the user or the system moves accessibility focus through [executeAccessibilityAction],
     * cancel the navigation-landing correction.
     * Otherwise [navigationProtectionJob] still holds [pendingInitialFocusId] and pulls focus
     * back from the new position within about 1s.
     * The log then shows two virtual ids alternating in [findNodeById].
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
     * Extra instances and embedded layers that do not send navigation to the host.
     * If [accessibilityFocusedId] stays set on the early return,
     * [populateArkUIAccessibilityElementInfo] still marks that old id
     * `hasAccessibilityFocus=true` (green box), next to the host focus (blue box).
     * This clears local state only. It does not send CLEAR or FOCUSED to the host.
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
     * Rect used to decide whether sticky focus still has geometry.
     * When [adjustedBounds] is 0x0, fall back to the clipped rect in the current root.
     * That matches [effectiveArkUiScreenRect].
     * If both are empty, do not report this node to ArkUI as the current focus.
     * The green box would sit on an empty rect and drift from ArkTS [flushPageUpdateEvent]
     * and requestFocus, so focus jumps.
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
     * Lets [SemanticsOwnerListenerImpl] record and restore accessibility focus
     * before an overlay closes, when more than one [SemanticsOwner] is active.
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
     * [restoreAccessibilityFocusAfterOverlayDismiss] already sent 2048, 32768, and FOCUS_NODE.
     * After the popup is removed, the host may still GAIN nodes earlier in DFS order, such as Back.
     * [maybeOverrideGainFocusTargetAfterOverlayDismiss] corrects requested to the anchor, effective.
     * If [accessibilityFocusedId] is already that anchor, a later "align with host" send speaks twice
     * when the host's requested id equals effective. Skip it inside the short window.
     *
     * When requested != effective (GAIN still targets Back, effective is the button from before the popup),
     * throttle only 2048 (requestFocus) for a short interval.
     * Still send FOCUSED, 32768, and the announcement, so the box and speech do not stay on Back
     * while a double-click acts on the anchor.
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
            // Focus has left the anchor. Treat that as a real user move and consume the old token.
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
     * Delayed [COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED] after navigation settles.
     * If screen-reader focus is already on [targetVirtualId], and that node can take focus
     * and has a real rect, skip ArkTS [flushPageUpdateEvent].
     * That avoids sending [accessibilityFocusClear] first and letting the host fill the gap with the FAB.
     */
    internal fun shouldSkipArkTsPageNotifyForStableNavigationTarget(targetVirtualId: Int): Boolean {
        if (targetVirtualId <= 0) return false
        if (accessibilityFocusedId != targetVirtualId) return false
        val w = getSemanticsNode(targetVirtualId) ?: return false
        if (!w.semanticsNode.isFocusableForAccessibility) return false
        return isValidGeometryForStickyAccessibilityFocus(w)
    }

    /**
     * After a Dialog or Popup overlay is removed, if [virtualId] is still in this semantics tree,
     * write it back to [accessibilityFocusedId] and notify the host.
     * If the main scene subtree did not change, the diff path does not place focus,
     * and the screen reader lands on an early DFS node such as the TopBar Back control.
     */
    internal fun restoreAccessibilityFocusAfterOverlayDismiss(virtualId: Int) {
        if (!accessibilityEnabled || providerUnregistered) return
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
        // Match the 2048 already sent by restore. If the host GAINs Back again inside the short window,
        // skip another 2048. FOCUSED and the screen-reader update can still be sent.
        lastOverlayDismissPageContentReanchorSentAtMs = lastOverlayDismissRestoredAtMs
        forceRestoreAccessibilityFocusSignals(focusedId = virtualId, pageUpdateNodeId = semanticsOwner.rootSemanticsNode.id)
    }

    /**
     * Five signals that pin accessibility focus on [focusedId] and speak it.
     * Used when rotation recovery or overlay dismiss must take focus back.
     *
     * @param focusedId virtual id of the target node.
     * @param pageUpdateNodeId node that receives PAGE_CONTENT_UPDATE.
     *   Overlay dismiss passes the root id, because the whole page structure changed.
     *   Rotation recovery passes [focusedId], so a full rescan does not land on the first DFS item.
     */
    private fun forceRestoreAccessibilityFocusSignals(
        focusedId: Int,
        pageUpdateNodeId: Int = focusedId,
    ) {
        // 1. Mark as an active element, implying to ArkUI that this node is the new focus target.
        sendEvent(focusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SELECTED)
        // 2. HOVER_ENTER/FOCUSED_INPUT (0x80): reset the ArkUI traversal cursor.
        @Suppress("UNCHECKED_CAST")
        sendEvent(focusedId, 0x00000080u as platform.arkui.ArkUI_AccessibilityEventType)
        // 3. PAGE_CONTENT_UPDATE plus requestFocusId: ask the system to reset focus.
        sendEvent(pageUpdateNodeId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = focusedId)
        // 4. ACCESSIBILITY_FOCUSED: speak now, so the screen reader reads this node.
        sendEvent(focusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
        // 5. FOCUS_NODE_UPDATE: send the new physical rect so the highlight sits on the new position.
        sendEvent(focusedId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
    }

    /**
     * Call this before removing an overlay [SemanticsOwner] from the list.
     * Send [PAGE_CLOSE] to pair the overlay root's [PAGE_OPEN].
     * A PAGE_STATE during dispose makes the host look up an id after the subtree is gone and get -10002.
     */
    internal fun emitOverlayPageCloseBeforeUnregister() {
        if (!accessibilityEnabled || providerUnregistered) return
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

    /** Consumed once by host paths such as notifyPageChanged. Several Mediators can merge into this later. */
    internal fun consumePendingStaleA11yVirtualIdForHostKitSync(): Int {
        val v = pendingStaleA11yVirtualIdForHostKitSync
        pendingStaleA11yVirtualIdForHostKitSync = -1
        return v
    }

    /** When an overlay Owner is destroyed, record its virtual id as pending so the ArkTS stale chain stays aligned. */
    internal fun markVirtualIdStaleForHostKitSync(virtualId: Int) {
        if (virtualId > 0) noteAccessibilityVirtualIdBecameStale(virtualId)
    }

    fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
        if (!accessibilityEnabled || providerUnregistered) return
        needsInitialFocus = true
        markSemanticsContentInvalidated()
        checkForSemanticsChanges()
    }

    private fun findInitialFocusCandidate(node: SemanticsNode): SemanticsNode? {
        val rootId = node.id
        // Reuse rootId-keyed pools when valid. Do not clear here — that forced a full order rebuild
        // on every stable-scan / forceInitialFocus call.
        if (useVisualSpatialOrder) {
            if (navigationOrderCacheHit(sortedNodesPoolRootId, sortedNodesPool != null, rootId)) {
                return pickInitialFocusFromOrdered(sortedNodesPool!!)
            }
            // Early-stop: first focusable is enough for landing; incomplete lists are not pooled.
            val early = getNodesInVisualOrder(
                rootId,
                stopWhen = { it.semanticsNode.isFocusableForAccessibility },
            )
            return pickInitialFocusFromOrdered(early)
        }
        if (navigationOrderCacheHit(sortedDfsPoolRootId, sortedDfsPool != null, rootId)) {
            return pickInitialFocusFromOrdered(sortedDfsPool!!)
        }
        val early = getNodesInDfsOrder(
            rootId,
            stopWhen = { it.semanticsNode.isFocusableForAccessibility },
        )
        return pickInitialFocusFromOrdered(early)
    }

    private fun pickInitialFocusFromOrdered(
        nodes: List<SemanticsNodeWithAdjustedBounds>,
    ): SemanticsNode? {
        // 1. Structural Priority: First focusable item in the consistent reading order.
        nodes.find { it.semanticsNode.isFocusableForAccessibility }?.let { return it.semanticsNode }

        // 2. Semantic Fallback: PaneTitle (Standard for page titles if no interaction found)
        nodes.find {
            it.semanticsNode.config.getOrNull(SemanticsProperties.PaneTitle)?.isNotEmpty() == true
        }?.let { return it.semanticsNode }

        // 3. Semantic Fallback: Heading
        nodes.find { it.semanticsNode.config.contains(SemanticsProperties.Heading) }?.let {
            return it.semanticsNode
        }

        return null
    }

    /**
     * Id chosen when the route-stable scan lands.
     * [findInitialFocusCandidate] supplies [dfsCandidateId], often the first focusable content in visual order.
     * If a GAIN already put [accessibilityFocusedId] on a node that is still in the tree,
     * can take focus, and has a real rect (for example the TopBar title), keep that id.
     * Otherwise the delayed pulse in [notifyNavigationFinished] pulls focus from 10 back to 103.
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
     * System accessibility is off, but the structural-query latch is open.
     * Provider Find* can read the tree. The event and focus path stays off.
     * Registration uses this to show the tree in UI Viewer,
     * and to tell "latch not open" from "the query never reached the Provider".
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
            markSemanticsContentInvalidated()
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
        // Copy the lower-level state into LocalAccessibilityManager.current.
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
            markSemanticsContentInvalidated()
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
        _allSemanticsNodes = null
        semanticsIdSparseLiveCache.clear()
        bulkSemanticsLookupMap = null
            transientSnackBarTrackedSemanticsIds.clear()
            markSemanticsContentInvalidated()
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
                // After page_show / identity soft-refresh, limit PREFETCH to cut foreground Hover storm cost
                val prefetchCap =
                    if (nowMs < lightPrefetchUntilMs) {
                        MAX_RECURSIVE_PREFETCH_NODES_LIGHT
                    } else {
                        MAX_RECURSIVE_PREFETCH_NODES
                    }
                var attached = 0
                for (node in getSemanticsNodesSubtree(rootId)) {
                    if (attached >= prefetchCap) break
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
        if (!accessibilityEnabled || providerUnregistered) return false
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

        // Sticky focus stays only while the node is still in the tree and its rect is non-zero.
        // Otherwise clear the in-memory focus, so a 0x0 rect does not stay sticky against host requestFocus.
        // An unplaced Lazy child (isPlaced=false) can still report a non-zero rect,
        // but the host FindNodeById then often returns -10002. See BOUNDS_DIAG.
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
     * Diagnostics only. Records the next GAIN jumping to the top after CLEAR of the current focus.
     * Does not change the focus target.
     * Forcing a new target had side effects, so the ArkUI target stays as it is.
     * The log keeps enough context to reproduce the jump.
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
     * If the host sends GAIN to a different scroll container after CLEAR of the current item,
     * often from an inner Lazy list to text at the top of the outer scroller,
     * move the target to the neighbor in the same container as the cleared item.
     * That keeps screen-reader focus from leaving that container.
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
        // A direct tap on an interactive control outside the sequence is allowed.
        // Do not apply the sequential-navigation correction.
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
        // If requested is still in the same inner container, this is a normal focus move. Do not change it.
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
     * When GAIN is rewritten from the outer requested id to the inner effective id, send an announcement.
     * Otherwise the focus box is on the inner node while speech still reads the outer text.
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
            invalidateNavigationOrderCaches()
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
                return false
            }
            // Before the screen reader GAINs the next item, ScrollBy using that item's geometry.
            // This reduces unplaced Lazy nodes and a lagging green box. The host must findNext before execute.
            if (COMPOSE_A11Y_HOTPATH_TRACE) {
                kLog.d("ComposeA11y:", "findNext: triggering prefetch for nextId=$nextId before returning")
            }
            tryPrefetchEnsureVisibleForLinearNeighbor(nextId)
            // Do not use the [_allSemanticsNodes] snapshot from before the scroll.
            // Look up geometry by id for createNodeInfo.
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
        if (!accessibilityEnabled || providerUnregistered) return -1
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
        if (!accessibilityEnabled || providerUnregistered) return false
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
                        // Switch and Checkbox recompute semantics and send a root PAGE_CONTENT.
                        // Without requestFocusId, ArkUI often moves focus to the TopBar
                        // Back control, early in DFS order.
                        val role = config.getOrNull(SemanticsProperties.Role) ?: unmergedConfig.getOrNull(SemanticsProperties.Role)
                        val isToggleLike =
                            config.contains(SemanticsProperties.ToggleableState) ||
                                unmergedConfig.contains(SemanticsProperties.ToggleableState) ||
                                config.contains(SemanticsProperties.Selected) ||
                                unmergedConfig.contains(SemanticsProperties.Selected) ||
                                role == Role.Checkbox || role == Role.Switch || role == Role.RadioButton

                        if (isToggleLike) {
                            // Delay CLICKED until the semantics tree has updated.
                            // Otherwise ArkUI queries with mode=8 as soon as CLICKED arrives and speaks the old state.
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
                    // Reject a node that is not visible. Use the live clipped rect.
                    // The cached adjusted rect can still be non-empty while the window rect is already 0x0.
                    // Example: CLEAR a visible Tab, then GAIN an off-screen Lazy item.
                    // Speech and the green box land in the wrong place.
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

                    // Universal Focus Lock: Blocks GAIN requests from the system to non-target nodes within the rotation recovery window.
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
                    // One-shot CLEAR token: block only the first immediate replay of the
                    // same id. There is no time window.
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
                        // Record the anchor only when this CLEAR cleared the current focus.
                        // A stale clear with no real focus (1.log ~366) must not block the first real GAIN (~607).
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
                        // Send FOCUSED first, then the follow-up scroll in
                        // maybeEnsureVisibleAfterGainAccessibilityFocus.
                        // A prefetch during the next focus setup would place the focus box on the old coordinates.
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
                            // Still send this when 2048 is throttled, so speech does not
                            // stay on the requested Back control while the click uses
                            // the corrected anchor.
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

                    // Two-way focus lock: inside the rotation-recovery window, a CLEAR
                    // of the locked target reports success and does not clear focus.
                    // Together with blocking GAIN of other nodes, focus stays on the target until the window expires.
                    val nowClearLock = clearNowMs
                    if (focusLockTargetId > 0 &&
                        nowClearLock < focusLockUntilMs &&
                        elementId == focusLockTargetId
                    ) {
                        if (COMPOSE_A11Y_TRACE_FOCUS_RESTORE) {
                            kLog.w("ComposeA11y:", "executeAction CLEAR_FOCUS suppressed by focusLock: " +
                                "elementId=$elementId == lockTarget=$focusLockTargetId remainMs=${focusLockUntilMs - nowClearLock}")
                        }
                        return true // Pretend CLEAR succeeded without clearing accessibilityFocusedId
                    }

                    lastHostClearActionElementId = elementId
                    lastAuxiliaryClearedIdForSequentialTraversal = elementId
                    lastAuxiliaryClearedAtMs = clearNowMs

                    val isLikelyLayoutTransient = clearNowMs - lastLayoutActivityTimeMs < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS
                    
                    if (isLikelyLayoutTransient && accessibilityFocusedId == elementId) {
                        return true // Pretend we did it, but keep the focus
                    }

                    // In 1.log, GAIN of a new id is often followed by CLEAR of a neighbor,
                    // not of accessibilityFocusedId. Prefetch-scroll then too.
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
                        // Do not clear the post-clear latch here. If each repeated CLEAR
                        // of the title clears it, every following GAIN sends FOCUSED again.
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
                        // There is no current focus inside, for example a stale GAIN was
                        // swallowed, but the host still clears the same split.
                        // Set pending so [shouldSuppressCoalescedRepeatFocused] and the
                        // throttle bypass do not treat the next FOCUSED as new.
                        pendingAllowOneFocusedAfterHostClearVirtualId = elementId
                    }
                    true
                }
                ARKUI_ACCESSIBILITY_NATIVE_ACTION_TYPE_SCROLL_FORWARD -> {
                    // Slider: ArkUI has no SET_PROGRESS, only SCROLL_*. Keep setScrollable and
                    // range in populate, or the reader can only change the value with one vertical swipe.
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

    /** ArkUI docs use several spellings for the action argument key.
     * Parse them the same way the system reader does. */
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
     * FindPrev often sends SCROLL_BACKWARD to the scrolling ancestor first when the move crosses a line.
     * If that fails, the whole focus move is aborted (1.log: id=17 action=512).
     * The warning separates three cases: no ScrollBy, already at the top of the range, or the call returned false.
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
     * Guard: after an explicit accessibility action (click, long-press, scroll, or value change),
     * Not only do we suppress root-level PAGE_CONTENT, but we also explicitly record an "internal focus assignment" that activates the STICKY_FOCUS_BOUNDS protection.
     * thus, even if that bound of the component is instantly changed to 0x0 due to animation/redrawing aft the operation, the findNodeById can still return the cached coordinates to the host, bounds
     * Prevents the host from returning the focus to the top "back" because the coordinates cannot be read.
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
     * A reader swipe up or down often maps to SCROLL_FORWARD or SCROLL_BACKWARD.
     * TextField has no ScrollBy, so SetSelection moves the cursor by character.
     * Match the traversal used for a text field on mobile.
     */
    private fun tryMoveEditableCursorOnVerticalScroll(elementId: Int, forward: Boolean): Boolean {
        if (!accessibilityEnabled || providerUnregistered) return false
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
        if (!accessibilityEnabled || providerUnregistered) return false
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
        if (!accessibilityEnabled || providerUnregistered) return false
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
     * SetProgress If successful, the node sends the event synchronously: API 24+ sends TEXT_UPDATE (aligned to native) by overriding rangeInfo with the target value Slider
     * With no accessibilityText, only event 16 and rangeInfo are sent, and the reader says "N percent".
     * API 23 and below still sync TEXT_UPDATE as before.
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
        if (!accessibilityEnabled || providerUnregistered) return false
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

            // Try to get progress value from arguments (If the system directly to the target value)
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
     * same [accessibilityFocusedBroadcastCoalesceKey] Duplicate with virtualId under [ACCESSIBILITY_FOCUSED] Suppress.
     * Returns true when the id matches the last FOCUSED that was sent ([lastCoalesced*])
     * and [accessibilityFocusedBroadcastCoalesceKey] is the same.
     * If [pendingAllowOneFocusedAfterHostClearVirtualId] equals this id, the host just
     * CLEARed the current focus: consume pending and return false.
     * Do not drop the first FOCUSED that still has to be sent after that CLEAR just because
     * the id matches the last one. A repeat GAIN with no pending is still suppressed.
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
     * No side effect, and does not consume [pendingAllowOneFocusedAfterHostClearVirtualId].
     * Same as [shouldSuppressCoalescedRepeatFocused] when the coalesce key and id match and
     * there is no pending release. Used when sending [PAGE_CONTENT_UPDATE] with
     * [requestFocusId] set to -1, so 2048 does not make the host focus or speak the title again.
     * In 1.log, after a skipped restore, FOCUSED is omitted and the root still sends 2048 with keepFocusId.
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
        if (!accessibilityEnabled || providerUnregistered || disposed) return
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
        // Snapshot [shouldSuppressCoalescedRepeatFocused] first. This call consumes
        // [pendingAllowOneFocusedAfterHostClearVirtualId]. Otherwise pending is always false,
        // and the packet released after host CLEAR is blocked by the short throttle.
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
            // Enhanced dead-node focus clear:Complete the basic attributes to ensure that the engine accepts this event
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
            // Same as 0abbe66: a placeholder is still sent. carrierId uses the original id when it is
            // >= 0, otherwise the semantics root, so a transition does not skip the whole range.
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
            // Nothing was handed to [provider.sendEvent] on this path, so the two native infos
            // created above are still owned here. Without this they leak one element + one event
            // per failed dispatch (dead/resolved node, a11y off in the same frame).
            destroyAccessibilityEventInfo(eventInfo)
            destroyAccessibilityElementInfo(elementInfo)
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
                    // If you don't change id, bump key: diff/subtree 2048 will issue FOCUSED to other virtualIDs, and will top the key.
                    // A repeat of FOCUSED on 10 in the Storm will not match the previous round. title CLEAR GAIN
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
        if (!accessibilityEnabled || providerUnregistered) return false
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
        if (!accessibilityEnabled || providerUnregistered) return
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

        // Sticky Bounds: Maintain last valid bounds for focal nodes to avoid LazyGrid/LazyList races resulting in
        // After FOCUSED, ArkUI reads 0x0 coordinates and runs its built-in focus restore, which defaults to the title.
        // Restore 1.9.2 (74a10a190e8) endpoint live recompute: cached adjustedBounds goes stale under animation motion-defer /
        // pure translate layout (semantics unchanged) (probe -12: after fullscreen 66/78 nodes reported old split-pane coords).
        // createNodeInfo is the common exit for all query paths (recursive prefetch/FindByText/point/FindNext/sendEvent);
        // always use live clipped coordinates here; when merging upstream do not fall back to cache (upstream ca51ef7809a was cache style).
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
     * Compare the rect reported to ArkUI through [setScreenRect] (touch or root semantics rect)
     * with [SemanticsNode.boundsInWindow]. This tells a coordinate-system offset of the focus
     * box from layout lag. findNodeById shows RECT_CHANGED after several transitions.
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
     * [layoutSemanticsId] from [RootNodeOwner] is the [androidx.compose.ui.node.LayoutNode.semanticsId]
     * that just laid out. If it is an ancestor of the current focus on the semantics tree, or a
     * node under the focused subtree, emit [PAGE_CONTENT_UPDATE] once to refresh the focus rect.
     *
     * **Hot-path contract:** [SemanticsOwner.get] LayoutNode parentInfo O(depth) + optional
     * changedNode fallback — never [getSemanticsNode] / FindById live walk.
     */
    private fun shouldLayoutChangeRefreshAccessibilityBounds(
        layoutSemanticsId: Int,
        changedNode: SemanticsNodeWithAdjustedBounds,
    ): Boolean {
        val fid = accessibilityFocusedId
        if (fid == -1) return false
        if (layoutSemanticsId == fid) return true
        // Owner LayoutNode map is O(1) per id; parent walk is O(depth) — independent of a11y snapshot.
        val layoutIsAncestorOfFocused = isSemanticsIdOnAncestorChain(
            ancestorId = layoutSemanticsId,
            startId = fid,
            parentOf = ::parentSemanticsIdFromOwner,
        )
        var focusedIsAncestorOfLayout = isSemanticsIdOnAncestorChain(
            ancestorId = fid,
            startId = layoutSemanticsId,
            parentOf = ::parentSemanticsIdFromOwner,
        )
        if (!focusedIsAncestorOfLayout) {
            var q: SemanticsNode? = changedNode.semanticsNode
            while (q != null) {
                if (q.id == fid) {
                    focusedIsAncestorOfLayout = true
                    break
                }
                q = q.parent
            }
        }
        return shouldRefreshAccessibilityBoundsOnLayoutChange(
            focusedId = fid,
            layoutSemanticsId = layoutSemanticsId,
            layoutIsAncestorOfFocused = layoutIsAncestorOfFocused,
            focusedIsAncestorOfLayout = focusedIsAncestorOfLayout,
        )
    }

    /** O(1) Owner lookup + parentInfo.semanticsId; null when the id is not in the Owner table. */
    private fun parentSemanticsIdFromOwner(id: Int): Int? =
        semanticsOwner[id]?.parentInfo?.semanticsId

    /** O(1): refresh the focused map entry's clipped rect before PAGE_CONTENT so host re-queries see fresh geometry. */
    private fun refreshFocusedNodeBoundsInMapLocally(fid: Int) {
        val cached = cachedSemanticsNodeForIdQuery(fid) ?: return
        val fresh = cached.semanticsNode.toSemanticsNodeWithAdjustedBounds()
        if (fresh.adjustedBounds != cached.adjustedBounds) {
            storeSemanticsNodeForIdQuery(fid, fresh)
        }
    }

    /**
     * Sync emit and coalesce share [lastLayoutDrivenPageContentSentAtMs] /
     * [LAYOUT_FOCUS_BOUNDS_COALESCE_MS] so warm and PAGE_CONTENT do not each consume a window.
     */
    /** Last focus id/rect we actually sent via layout-driven PAGE_CONTENT (skip unchanged). */
    private var lastEmittedLayoutFocusBoundsId: Int = -1
    private var lastEmittedLayoutFocusBounds: androidx.compose.ui.geometry.Rect? = null

    private fun emitLayoutDrivenFocusBoundsPageContent(now: Long, fid: Int) {
        if (fid <= 0) return
        if (now - lastLayoutDrivenPageContentSentAtMs < LAYOUT_FOCUS_BOUNDS_COALESCE_MS) return
        refreshFocusedNodeBoundsInMapLocally(fid)
        val nextBounds = cachedSemanticsNodeForIdQuery(fid)?.adjustedBounds
        if (
            !shouldEmitFocusBoundsPageContent(
                previousBounds =
                    lastEmittedLayoutFocusBounds.takeIf { lastEmittedLayoutFocusBoundsId == fid },
                nextBounds = nextBounds,
            )
        ) {
            return
        }
        lastLayoutDrivenPageContentSentAtMs = now
        lastEmittedLayoutFocusBoundsId = fid
        lastEmittedLayoutFocusBounds = nextBounds
        val rootId = semanticsOwner.rootSemanticsNode.id
        val isPostClickSuppressed = now < temporarilySuppressRootPageContentUpdateUntilMs
        if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this) &&
            !isPostClickSuppressed
        ) {
            sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = fid)
        } else {
            sendEvent(fid, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = fid)
        }
    }

    /**
     * Map-absent layout path: Owner parentInfo only (O(depth)). Unrelated nodes must not
     * schedule coalesce / PAGE_CONTENT under over-cap sticky.
     */
    private fun shouldLayoutChangeAffectFocusBoundsWithoutMap(layoutSemanticsId: Int): Boolean {
        val fid = accessibilityFocusedId
        if (fid <= 0) return false
        if (layoutSemanticsId == fid) return true
        val layoutIsAncestorOfFocused =
            isSemanticsIdOnAncestorChain(
                ancestorId = layoutSemanticsId,
                startId = fid,
                parentOf = ::parentSemanticsIdFromOwner,
            )
        val focusedIsAncestorOfLayout =
            isSemanticsIdOnAncestorChain(
                ancestorId = fid,
                startId = layoutSemanticsId,
                parentOf = ::parentSemanticsIdFromOwner,
            )
        return shouldRefreshFocusBoundsOnLayoutMapMiss(
            focusedId = fid,
            layoutSemanticsId = layoutSemanticsId,
            layoutIsAncestorOfFocused = layoutIsAncestorOfFocused,
            focusedIsAncestorOfLayout = focusedIsAncestorOfLayout,
        )
    }

    /**
     * Focus absent from the a11y map: coalesce one catch-up window. Prefer single-id live;
     * warm only when an under-cap table can actually be rebuilt. Never live-walk on the
     * synchronous [onLayoutChange] path.
     */
    private fun scheduleCoalescedFocusBoundsRefreshFromLayout() {
        val fidProbe = accessibilityFocusedId
        if (!shouldScheduleCoalescedFocusBoundsRefresh(
                focusedId = fidProbe,
                focusedPresentInMap = cachedSemanticsNodeForIdQuery(fidProbe) != null,
            )
        ) {
            return
        }
        if (layoutFocusBoundsRefreshJob?.isActive == true) return
        layoutFocusBoundsRefreshJob = coroutineScope.launch {
            delay(LAYOUT_FOCUS_BOUNDS_COALESCE_MS)
            if (!accessibilityEnabled || providerUnregistered) return@launch
            val fid = accessibilityFocusedId
            if (fid <= 0) return@launch
            val overCapSticky =
                overCapExportSyncedEpoch == semanticsStructureEpoch
            if (shouldWarmBeforeCoalescedFocusLiveResolve(
                    mapPresent = _allSemanticsNodes != null,
                    contentInvalidated = currentSemanticsNodesInvalidated,
                    overCapAlreadySyncedThisEpoch = overCapSticky,
                )
            ) {
                warmSemanticsMapIfNeeded("layout_focus_bounds_coalesce")
            }
            var focused = cachedSemanticsNodeForIdQuery(fid)
            if (focused == null) {
                // At most one live resolve per coalesce window (not per layout).
                focused = resolveLiveSemanticsNodeById(fid)
                if (focused != null) {
                    storeSemanticsNodeForIdQuery(fid, focused)
                }
            } else {
                refreshFocusedNodeBoundsInMapLocally(fid)
            }
            if (focused == null) return@launch
            // Same token as sync emit: may no-op PAGE_CONTENT if already sent this window.
            emitLayoutDrivenFocusBoundsPageContent(nowMs, fid)
        }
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
        if (!accessibilityEnabled || providerUnregistered) return
        
        // P0 FIX: If we are already handling a navigation, CANCEL IT and start fresh (A-B-C fix).
        // Do not use DEBOUNCE return here.
        navigationProtectionJob?.cancel()

        // Multiple instances: onNavigationStable of each XComponent will be adjusted to this instance;
        // The current instance is now dynamically declared by setActiveNavigationMediator as "Authorized Emitter"
        // Avoid broadcast conflicts caused by simultaneous signaling of multiple main scenes.
        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.setActiveNavigationMediator(this)
        
        val rootId = semanticsOwner.rootSemanticsNode.id
        if (targetId != -1) {
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "notifyNavigationFinished [START]: targetId=$targetId")
            }
            logFocusTargetResolution("notifyNavigationFinished_at_start", targetId)

            // Do not set accessibilityFocusedId = targetId here. The first frame is often a Lazy or
            // Transition node at 0x0, so the reader lands on the TopBar (id 10). findFocused STICKY
            // then clears that focus because the rect is 0x0, and focus jumps between 10 and 103.
            // Keep the current focus until landing, and sync only after the delay.
            isNavigationPending = true
            requestId++
            
            navigationProtectionJob = coroutineScope.launch {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "navigation stabilizer window OPEN (targetId=$targetId)")
                }
                
                // A single root level refresh will cause ArkUI to revisit the tree; do not send a PAGE_CONTENT for each id along the sendPathUpdate pair chain (this will trigger a continuous scan and focus seesaw).
                sendPathUpdate(targetId)
                
                // Wait for tree to stabilize and animations (alpha transitions) to reveal content
                delay(600)
                
                // Final Landing Sequence Phase 2: Force coordinate refresh right before focus signal
                markSemanticsContentInvalidated()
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
        // PageUp/PageDown ScrollAxisRange is not required: Pagination components often only declare pageUp/pageDown without providing
        // Range follows the upstream rule for a pager without an explicit role.
        // Only ScrollBy needs a range to find direction and bounds. With no range, paging actions
        // can still move. Otherwise SCROLL_* pageUp and pageDown stay enabled while export hides them.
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
            
            // Clickable + Text stays in the HarmonyOS Text class.
            // OnClick alone must not turn it into a Button. An explicit Role.Button is already Tier 2.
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
        // HideFromAccessibility: on API 22 and below, focusable=false is not enough. Also set
        // level=no and hitTest=None, or the node can still take focus. API 23+ keeps focusable only.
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
        // Material3 Surface Non-interactive containers such as IsTraversalGroup use isContainer (IsTraversalGroup's new API is not yet fully covered).
        val isTraversalGroup =
            unmergedConfig.getOrNull(SemanticsProperties.IsTraversalGroup) == true ||
                config.getOrNull(SemanticsProperties.IsTraversalGroup) == true
        val isContainerSemantics =
            unmergedConfig.getOrNull(SemanticsProperties.IsContainer) == true ||
                config.getOrNull(SemanticsProperties.IsContainer) == true

        val isAdjustableProgressNode = isAdjustableProgressSemantics(config, unmergedConfig)
        // API 24+ Slider: the label goes to accessibilityText and the value to rangeInfo.
        // Do not merge allContentText into a stale StateDescription when mergeDescendants is set.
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
        // Material3 Slider progressSemantics(mergeDescendants) is labeled as a group,
        // so the reader speaks the group label and skips rangeInfo.
        val exportAsAtomicSlider = isAdjustableProgressNode && useSliderRangeTextSplit
        val exportChildIds = if (exportAsAtomicSlider) LongArray(0) else childIds
        info.setAccessibilityGroup(if (exportAsAtomicSlider) false else isA11yGroup)
        info.setAccessibilityFocused(isA11yFocused)
        info.setChildNodeIds(exportChildIds.size, exportChildIds)

        val finalAccessibilityText = when {
            // A native Slider sets no accessibilityText. The reader says "N percent" from componentType
            // and rangeInfo. accessibilityText wins, so a label overrides rangeInfo.
            exportAsAtomicSlider -> null
            useSliderRangeTextSplit -> sliderLabelOnly ?: combinedDescription
            else -> textVal ?: combinedDescription
        }
        
        info.setAccessibilityText(finalAccessibilityText)
        // API 24+ Slider: the value is rangeInfo, the content is blank, and the label is accessibilityDescription.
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
        // Consistent with native adjustable progress bar: scroll axis is labeled scrollable (1.9 isomorphism).
        // Do not press canScroll* to narrow down: the instantaneous edge of range after two-finger scrolling will cause setScrollable to flip, and the host will lose focus/cannot continue to cut.
        // At the top, only the title is sent, plus "do not export SCROLL_BACKWARD". scrollable stays on.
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
            // Progress and Slider: set the description so ArkUI can speak rangeInfo, especially with mergeDescendants.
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
        // HideFromAccessibility still exports the full tree (visible and childIds) for Inspector.
        // The reader uses focusable=false. API 22 and below also set level and hitTest.
        // API 23+ keeps the historical focusable-only behavior.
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
        // A Material Slider usually has SetProgress and range, not ScrollBy. Still declare
        // SCROLL_* so a vertical swipe maps to the same value change as execute.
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
        markSemanticsContentInvalidated()
        invalidateNavigationOrderCaches()
        if (!accessibilityEnabled || providerUnregistered) return
        
        lastLayoutActivityTimeMs = nowMs
        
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

            // isStableScanning=true Indicates that you are in the middle iteration round of stableScanJob (winner not yet determined).
            // At this point only snapshots are synchronized and no FOCUSED/PAGE_CONTENT_UPDATE events are ever issued,
            // Otherwise an ArkUI GAIN, which may come from another instance's title, writes
            // accessibilityFocusedId again and focus oscillates across instances.
            // isStableScanning is reset to false for that moment.
            if (isStableScanning) {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "checkForSemanticsChanges [null branch, isStableScanning=true]: snapshot synced, skipping focus events")
                }
                return
            }

            // If it is not a focus drop winner, only silence the sync snapshot and never send PAGE_CONTENT_UPDATE / FOCUSED events.
            // Otherwise, when multi-instance pages are loaded, multiple instances send 2048 events in turn, which will cause the focus of the screen to jump frequently.
            // P0: An overlay Dialog or Popup must still clear focus on its first frame,
            // even when this mediator is not the global structural winner.
            // P1: After rotation or another cache invalidation, a focused node must still
            // run the coordinate-correction clear.
            // P2: A jump inside one instance must still run while navigation is suspended.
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
                    // P0: Clear accessibilityFocusedId for this createNodeInfo so the action is 64.
                    // If it stays keepFocusId, PAGE_CONTENT_UPDATE reports hasAccessibilityFocus
                    // and action 128. The reader then forces a reset when the rotation update arrives.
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
                // If the host already cleared focus in a GAIN storm, another FOCUSED makes the
                // first-frame null branch read the title again (1.log ~607).
                // P0: After a large rotation relayout, pull focus back.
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
                // The old focus has expired (not a layout upheaval, and indeed not in the new snapshot):
                // Clear old IDs that are no longer valid, trigger initial candidate searches, and avoid loss of connections where focus is lost.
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
                        // If the null branch already sent PAGE_STATE, or a root 2048 just went out
                        // inside the suppress window, do not send PAGE_STATE (32) again.
                        // requestIdentityRefresh already sent that root 2048. Another root 2048
                        // with requestFocus makes the reader speak the title.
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
        // Must be registered ** before ** PaneTitle determination: if PaneTitle/route returns in advance, tracked is still reserved for miss frame intersection. dismiss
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
        /** Whether every semantics id removed in this frame belongs to a Snackbar subtree
         * registered earlier. Used when trying to suppress a root-level 2048. */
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
            // Snackbar Remove the transient subtree when it disappears, and other nodes with PaneTitle on the tree (such as localized Reminder) will be associated with
            // A false change in [previousPaneTitle] starts a navigation stable scan, and focus
            // falls on TopBar Back.
            //
            // Exit can take two frames. PaneTitle or merged semantics jitter first while
            // removedIds is still empty (prev and new have the same key count) and tracked is
            // not empty. Comparing removedIds with tracked is not enough to skip. This is the
            // unchanged else branch of the route. While a registered Snackbar subtree remains
            // and no keys were added or removed, skip the PaneTitle fallback.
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
                    // SnackbarHost Etc.: PaneTitle + LiveRegion and not Dialog, must not trigger a Full Page Route predicate.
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

        // After PaneTitle /routing decision prune again, avoid the same round or next to the two check first removeAll lead to dismiss frame tracked is empty.
        if (removedIds.isNotEmpty()) {
            transientSnackBarTrackedSemanticsIds.removeAll(removedIds)
        }
        
        // If page navigation detected, trigger full refresh
        if (pageNavigationDetected) {
            val oldFocusId = accessibilityFocusedId
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d("ComposeA11y:", "Navigation detected, currentFocusId=$oldFocusId, isNavigationPending=$isNavigationPending")
            }

            // Only seize if oldRouteSigs is not null (i.e. not cold start/first load route) to prevent multiple instances from seizing focus by taking turns on initial load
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

            // Page jump judgment: only sent once PAGE_STATE_UPDATE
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

                            // Flush deferred order invalidation BEFORE selecting/sending landing id.
                            // During scan, same-count A→B replacements only set pendingInvalidate;
                            // stale pools would still yield removed A and onNavigationStable would
                            // push it to the host (flush used to run only after the send).
                            isStableScanning = false
                            flushPendingNavigationOrderInvalidate()
                            val landingCandidate =
                                findInitialFocusCandidate(semanticsOwner.rootSemanticsNode)
                            val dfsCandidateId = landingCandidate?.id ?: -1
                            val resolvedFocusId =
                                if (dfsCandidateId > 0) {
                                    resolveStableLandingFocusIdPreferCurrent(dfsCandidateId)
                                } else {
                                    -1
                                }
                            val stillInTree =
                                resolvedFocusId > 0 &&
                                    semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(
                                        resolvedFocusId,
                                    ) != null
                            val targetFocusId = confirmStableLandingFocusIdForHost(
                                resolvedLandingId = resolvedFocusId,
                                presentInCurrentTree = stillInTree,
                            )
                            if (targetFocusId != -1) {
                                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                                    kLog.d(
                                        "ComposeA11y:",
                                        "STABLE LANDING trigger for id=$targetFocusId (dfsCandidate=$dfsCandidateId)",
                                    )
                                }
                                onNavigationStable.invoke(targetFocusId)
                            } else if (COMPOSE_A11Y_INTERNAL_DIAG && resolvedFocusId > 0) {
                                kLog.d(
                                    "ComposeA11y:",
                                    "STABLE LANDING skip removed id=$resolvedFocusId (not in current tree)",
                                )
                            }
                            
                            // Final push: only when this mediator is authorized as the navigation emitter, run forceInitialFocus.
                            // In multi-instance, inactive mediators only sync snapshots and do not send FOCUSED,
                            // eliminating N-instance focus thrashing.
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
                                // Sync snapshots only, no trigger defocusing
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
                    flushPendingNavigationOrderInvalidate()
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
        // Incremental changes: send one root PAGE_CONTENT, not one per changedRoot.
        // Otherwise the host and the reader get dozens of the same update in a short window
        // (the same id repeats in the log).
        // Pass the current reader focus as requestFocusId. A whole-page content update
        // would otherwise move focus to the first DFS node, TopBar Back.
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
                // changedRoots from a local redraw can clear page focus right after a click,
                // for example a double-click on Switch, and land on TopBar Back.
                // During the protection window, drop the ancestor broadcast and send the update
                // only to the current focus.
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
                // Pure boundary fine-tuning, no distribution to elders at all PAGE_CONTENT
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
                                    "PAGE_CONTENT id=$nearId requestFocusId=$nearId + FOCUSED (no root 2048; 1.log root+requestFocus then async host CLEAR 1373 conflict → GAIN title)",
                            )
                        }
                        accessibilityFocusedId = nearId
                        sendEvent(nearId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE, requestFocusId = nearId)
                        sendEvent(nearId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_ACCESSIBILITY_FOCUSED)
                        markInternalAccessibilityFocusAssigned()
                        // Consistent with GAIN_ACCESSIBILITY_FOCUS: layout/clip still converges after Lazy big slide, and host rect is easy to lag only when FOCUSED (green box is misaligned with node).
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
                    // LazyGrid two-finger swipe: this frame's reader id may already be in removedIds
                    // because the pool recycled it, and it is absent from newTree.
                    // normal_root_incremental would send that deleted id as requestFocusId
                    // (1.log: 1060). The host CLEAR then fails and DFS lands on the title.
                    // Sync the cache only. Do not send incremental 2048. The focus_lost
                    // recovery below handles it.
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
                        // 1.log: root 2048 with -1, then subtree 2048 and FOCUSED, then CLEAR(103) to GAIN(10).
                        // A root refresh plus another FOCUSED makes the host recompute focus.
                        // Only the subtree 2048 matches a transient tracked snackbar dismiss.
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
                                    "requestFocusId=$keepFocusId (changedRoots-driven: subtree content/geometry/merged-bounds change)",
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
                    "PAGE_CONTENT_DIAG skip_incremental changedRoots empty (no diffSemanticsTrees root change, no root-level 2048); sync cache state",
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

            // Lazy Pooling: When the old focus id is in removedIds and is not a full-page route, the original _allSemanticsNodes=null again sendPathUpdate/
            // sendFullPageRefreshEvents can fail getSemanticsNode(candidate). sendPathUpdate
            // then sends a root 2048 with no request id. While layout is unstable the host
            // looks up that id, gets -10002, and GAINs the title (1.log 11:46:20).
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
                // The five signals: 128 clear, FOCUSED -1, structural PAGE_CONTENT,
                // FOCUSED id, then FocusNodeUpdate for the bounds.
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

            markSemanticsContentInvalidated()
            _allSemanticsNodes = null
            _previousSemanticsNodes = null
        _allSemanticsNodes = null
        semanticsIdSparseLiveCache.clear()
        bulkSemanticsLookupMap = null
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
     * After the drop down/pop-up layer nodes are removed, follow the parent chain of the old tree to find the most recent focusable ancestor (such as Dropdown anchor point) that still exists in the new tree.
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

    /** in [linearFocusableNodesForNavigation] Look for and in the queue [anchorCenter] The nearest geometrically valid subscript (used when the old id is recycled or 0×0 is not in queue). */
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
     * The pure Euclidean minimum distance is often multi-term almost equidistant in Lazy; previously minDist×ratio+120,000 square pixel bandwidth and "only subscript ≥ anchor point + maximum subscript at the same distance"
     * The geometrically closer previous item is dropped. In 1.log a two-finger swipe
     * moves the reader one extra item backward.
     * Within [minDist + a narrow extra band], pick the candidate whose |linear index − anchor| is closest to the original slot; outside the band, keep the strict minimum distance.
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
     * Focus node caused by scrolling adjustedBounds=0x0 Find the nearest focusable replacement node with valid coordinates in the same rolling container.
     * Prioritize sorting by spatial nearest in the same container, if not found, fall back to any visible focusable node in the whole tree.
     * Leveraging old snapshots [oldMap] The last valid coordinates of the node in the space distance calculation.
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

    /** Sub-pixel or in-animation bounds jitter must not refresh the whole accessibility tree. */
    private fun adjustedBoundsMeaningfullyChanged(
        a: androidx.compose.ui.geometry.Rect,
        b: androidx.compose.ui.geometry.Rect,
    ): Boolean = shouldInvalidateNavigationOrderOnBoundsChange(previous = b, next = a)

    private var lastLayoutActivityTimeMs: Long = 0L

    internal fun onLayoutChange(nodeId: Int) {
        if (!accessibilityEnabled) {
            // Inspect-only (a11y OFF + UI Viewer): keep Find* cache dirty; no events / focus hot path.
            if (structureQueryEnabled) {
                markSemanticsContentInvalidated()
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
        // First frame after defer: if the map is empty/dirty, warm under control (ExportTree sync)
        // then refresh this subtree locally.
        warmSemanticsMapIfNeeded("onLayoutChange_after_defer_or_dirty")
        val cached = _allSemanticsNodes?.get(nodeId)
        val root = if (cached != null) {
            val fresh = cached.semanticsNode.toSemanticsNodeWithAdjustedBounds()
            // Geometry-only (same id): compare vs sort-time pool rects (not last map put) so
            // 1px steps that cumulatively swap B↔C still drop rootId-keyed order pools.
            if (
                shouldInvalidateNavigationOrderOnLayoutBounds(
                    sortTimeBounds = navigationOrderSortTimeBounds(nodeId),
                    lastLayoutBounds = cached.adjustedBounds,
                    next = fresh.adjustedBounds,
                )
            ) {
                invalidateNavigationOrderCaches()
            }
            _allSemanticsNodes?.put(nodeId, fresh)
            fresh
        } else {
            // Map miss / over-cap (no durable table): cannot prove order; drop pools if present.
            if (shouldInvalidateNavigationOrderOnMapMiss(hasNavigationOrderCache())) {
                invalidateNavigationOrderCaches()
            }
            // Still gate on Owner ancestor↔focus (O(depth)). Unrelated Spacer must not
            // coalesce live FindById / PAGE_CONTENT every tick.
            if (!shouldLayoutChangeAffectFocusBoundsWithoutMap(nodeId)) {
                return
            }
            val fid = accessibilityFocusedId
            if (cachedSemanticsNodeForIdQuery(fid) != null) {
                emitLayoutDrivenFocusBoundsPageContent(now, fid)
            } else {
                // No sync live FindById on this callback (APP_INPUT_BLOCK). Coalesce once.
                scheduleCoalescedFocusBoundsRefreshFromLayout()
            }
            return
        }
        // Layout: sync only this node's ExportTree token; full-map sync stays in warm/adopt.
        syncExportTreePlaceholderForNode(root)
        if (shouldLayoutChangeRefreshAccessibilityBounds(nodeId, root)) {
            // Map hit: O(1) focus-rect refresh + coalesced PAGE_CONTENT (post-click suppress inside emit).
            emitLayoutDrivenFocusBoundsPageContent(now, accessibilityFocusedId)
        } else if (shouldScheduleCoalescedFocusBoundsRefresh(
                focusedId = accessibilityFocusedId,
                focusedPresentInMap = _allSemanticsNodes?.containsKey(accessibilityFocusedId) == true,
            )
        ) {
            // Focus not in map → cannot prove "layout is ancestor of focus"; coalesce once so the
            // focus rect does not stay stale for the whole dirty window.
            scheduleCoalescedFocusBoundsRefreshFromLayout()
        }
    }

    @Volatile
    internal var providerUnregistered: Boolean = false

    private var disposed: Boolean = false

    /**
     * The native NodeHandle of the owning instance was unregistered (XComponent surface destroyed,
     * controller reaped, or controller disposed): the engine-side provider may already be freed or
     * replaced, so drop the cached pointer. Teardown keeps emitting semantics between the unregister
     * and dispose(); a queued post would otherwise reach a freed provider and fault inside
     * ArkUI_AccessibilityProvider::SendAccessibilityAsyncEvent. Callers that come back to life go
     * through ensureProviderRegistered() and obtain a fresh pointer.
     */
    internal fun onNodeHandleReleased() {
        providerUnregistered = true
        provider = null
    }

    internal fun rebindProvider(newProvider: ArkUIAccessibilityProvider) {
        if (disposed) return
        provider = newProvider
        providerUnregistered = false
    }

    fun dispose() {
        // Idempotent: aboutToDisappear (page teardown) and onSemanticsOwnerRemoved both reach
        // this via unregisterAllMediators; a second call must not re-run teardown below.
        if (disposed) return
        disposed = true
        providerUnregistered = true
        // Release the engine provider before the owning XComponent unregisters the instance:
        // queued/in-flight OH_ArkUI_SendAccessibilityAsyncEvent posts would otherwise reach the
        // freed provider (SIGSEGV in ArkUI_AccessibilityProvider::SendAccessibilityAsyncEvent).
        // sendEvent() then takes the null-provider path in Accessibility.kt and only destroys.
        provider = null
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
            // Overlay open and close: PAGE_CLOSE was already sent before unregister, and the
            // subtree is closed as a whole. providerUnregistered is already true above, so a
            // FOCUS_CLEARED here would only queue a CLEAR for a removed split id and take the
            // null-provider path (destroy without sending). Skip it unconditionally.
            if (COMPOSE_A11Y_INTERNAL_DIAG) {
                kLog.d(
                    "ComposeA11y:",
                    "dispose: skip FOCUS_CLEARED on id=$accessibilityFocusedId " +
                        "(provider unregistered; PAGE_CLOSE already emitted pre-unregister)",
                )
            }
            // Overlay: PAGE_CLOSE is sent before unregister. Do not send PAGE_STATE here for
            // the overlay root, so a lookup of the removed subtree id does not return -10002.
            if (!isOverlayMediator && SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                sendEvent(rootId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_STATE_UPDATE)
            }
        }

        accessibilityEnabled = false
        structureQueryEnabled = false
        _previousSemanticsNodes = null
        _allSemanticsNodes = null
        semanticsIdSparseLiveCache.clear()
        bulkSemanticsLookupMap = null
        transientSnackBarTrackedSemanticsIds.clear()
        clearNavigationOrderCaches()
        previousLiveRegionText.clear()
        accessibilityJob?.cancel()
        stableScanJob?.cancel()
        coordinateRefreshJob?.cancel()
        layoutFocusBoundsRefreshJob?.cancel()
        navigationProtectionJob?.cancel()
        coroutineScope.cancel()
    }

    /**
     * ArkUI No independent SHOW_ON_SCREEN action: After reading the screen to focus on a node, use [ensureVisible] Along Nearest [SemanticsActions.ScrollBy]
     * Ancestors roll into the viewport so that LazyList triggers more prefetches/loads as it continues to focus.
     *
     * - Navigation Floor Window [isNavigationPending] skip inside, avoid [notifyNavigationFinished] Delayed focus saw.
     * - [adjustedBounds] Skip near 0×0 (consistent with the handling of invalid focus by the PAGE_CONTENT branch).
     * After focus lands, this frame only runs [ensureVisible], the bounds safety pass, and
     * settle. Do not send [ACCESSIBILITY_FOCUSED] on every scroll tier. In 1.log the green
     * box flashes on every FOCUSED plus UPDATE tier: a middle frame lined up and the last
     * frame did not, because the list was still converging. After the tiers finish, if a
     * scroll happened, wait and call [sendAccessibilityFocusBoundsRefreshAfterScroll].
     * Otherwise call [sendFocusNodeUpdateForAccessibilityBounds] once more.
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
                if (!accessibilityEnabled || providerUnregistered) return@launch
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
                if (!accessibilityEnabled || providerUnregistered) return@launch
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
                    // After ScrollBy, wait for at least one frame of layout. Otherwise the next
                    // ensureVisible still reads the old adjustedBounds (the logged dy).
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
            if (!accessibilityEnabled || providerUnregistered) return@launch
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
                // The list may still be moving after the last scroll: wait one more frame before issuing FOCUSED/UPDATE to avoid "last time" covering the middle aligned box with a half-old rect.
                delay(COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS)
                if (!accessibilityEnabled || accessibilityFocusedId != elementId || isNavigationPending) return@launch
                sendAccessibilityFocusBoundsRefreshAfterScroll(elementId)
                // Lazy Inertial/Multi-step ScrollBy Compose geometry may still drift by one frame; push FOCUS_NODE only once more to mitigate green box and pixel level rendering differences.
                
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
     * Invalidate the semantics cache after a short delay so Lazy nodes refresh
     * [SemanticsNodeWithAdjustedBounds.adjustedBounds] after ScrollBy. Then run the bounds
     * safety pass to scroll a bit more or send [FOCUS_NODE_UPDATE]. Otherwise several
     * calculations in the same coroutine see the same dy, and the green box misses the node.
     */
    private suspend fun settleLayoutAfterEnsureVisibleScroll(elementId: Int) {
        markSemanticsContentInvalidated()
        invalidateNavigationOrderCaches()
        delay(COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS)
        if (!accessibilityEnabled || providerUnregistered) return
        if (accessibilityFocusedId != elementId) return
        if (isNavigationPending) return
    }

    private fun shouldRunEnsureVisibleForElement(elementId: Int): Boolean {
        val wrapper = getSemanticsNode(elementId) ?: return false
        val b = wrapper.adjustedBounds
        return b.width > 1f && b.height > 1f
    }

    /**
     * When the neighbor id is known but that item has not GAINed yet, call [ensureVisible].
     * If a scroll happens, send [FOCUS_NODE_UPDATE] with the new bounds so the host refreshes
     * that id before the next frame's GAIN.
     * See [COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_REFRESH_BOUNDS_AFTER_SCROLL].
     * @return whether ScrollBy ran.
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
        // Lazy Single-frame bounds often lag: multiple rounds ensureVisible until no more scrolling or upper limit is reached (1.log no findNext, especially convergence when CLEAR pre-scrolling only).
        var anyScrolled = false
        var pass = 0
        while (pass < COMPOSE_A11Y_PREFETCH_ENSURE_VISIBLE_MAX_PASSES) {
            pass++
            val scrolled = ensureVisible(nextId)
            if (!scrolled) break
            anyScrolled = true
            markSemanticsContentInvalidated()
            invalidateNavigationOrderCaches()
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
     * After the prefetch scroll, tell the host to refresh the node from the latest semantics
     * geometry. [FOCUS_NODE_UPDATE] can also be sent before GAIN, so the green box and the
     * hit test do not keep the rect from before the scroll.
     */
    private fun refreshPrefetchTargetBoundsOnHost(elementId: Int) {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_REFRESH_BOUNDS_AFTER_SCROLL) return
        sendFocusNodeUpdateForAccessibilityBounds(elementId)
    }

    /** Look up [findSemanticsNodeWithAdjustedBoundsById] again and send [FOCUS_NODE_UPDATE].
     * This does not depend on focus. It corrects the host's cached rect. */
    private fun sendFocusNodeUpdateForAccessibilityBounds(elementId: Int) {
        if (elementId <= 0) return
        markSemanticsContentInvalidated()
        val w = semanticsOwner.findSemanticsNodeWithAdjustedBoundsById(elementId, allowUnplaced = true) ?: return
        if (w.adjustedBounds.width > 1f && w.adjustedBounds.height > 1f) {
            sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_FOCUS_NODE_UPDATE)
        }
    }

    /**
     * Read the green box on the screen [SemanticsActions.ScrollBy] After the real node dislocation: and [onOrientationChanged] Rotation focus correction is the same.
     * Refresh the semantics snapshot, then send [FOCUS_NODE_UPDATE] again after the first
     * [ACCESSIBILITY_FOCUSED], so [createNodeInfo] draws the focus box from the latest rect.
     *
     * Only when [accessibilityFocusedId] is still [elementId]. A prefetch or async scroll
     * must not update a node that is not focused.
     */
    /** @return true when at least one refresh was sent. If false, the caller sends
     * [ACCESSIBILITY_FOCUSED] itself. */
    private fun sendAccessibilityFocusBoundsRefreshAfterScroll(elementId: Int): Boolean {
        if (elementId <= 0) return false
        if (accessibilityFocusedId != elementId) return false
        markSemanticsContentInvalidated()
        _allSemanticsNodes = null
        invalidateNavigationOrderCaches()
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
     * After GAIN of a new focus, ArkUI may CLEAR a different id
     * (1.log: GAIN 72 then CLEAR 74; GAIN 61 then CLEAR 72).
     * [accessibilityFocusedId] is already the new focus. The cleared id is not always the
     * next linear neighbor; 67 and 70 can sit between them.
     * If the distance on the linear list is small, prefetch-scroll the cleared id.
     * If it cannot be placed on the list, try that id once, with no neighbor constraint.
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
     * Same first scroll step as [ensureVisible]: estimate the first ScrollBy |dx|+|dy| for that id (do not actually scroll), and use it to choose between the previous and next neighbor on CLEAR.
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

    /** When CLEAR is the current focus, compare prefetch-scroll needs of the linear neighbors
     * before and after, and scroll the side that needs it more. If neither needs it, try a
     * light scroll. The second try is often a no-op. */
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
     * Do not guess the direction of the Next Focus: Use ** Current Focus ** to make a defocus and backroll relative to the upper and lower seatbelts of the scrollable viewport.
     *
     * and [ensureVisible] The difference:
     * - [ensureVisible] Scrolls only when cropped/out of bounds;
     * - This function also scrolls into the seat belt while still visible but close to the top/bottom edge of the viewport.
     *
     * Key point: The seat belt is based on the "scrolling ancestor viewport" rather than the semantic root. This way, when the item is attached to the bottom of the List, LazyList
     * Even if it is still far from the bottom of the semantic root, it can also trigger the complement roll (corresponding to 1.log screenEdgeComfort=false The missing scene).
     *
     * @return Did it actually trigger ScrollBy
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

    /** Matches [COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL]. A pure horizontal
     * scroller such as LazyRow does not take part in show-on-screen. */
    private fun SemanticsConfiguration.isPureHorizontalScrollAxisForEnsureVisibleSkip(): Boolean {
        if (!COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL) return false
        val hasHorz = contains(SemanticsProperties.HorizontalScrollAxisRange)
        val hasVert = contains(SemanticsProperties.VerticalScrollAxisRange)
        return hasHorz && !hasVert
    }

    /** When all ScrollBy ancestors from bottom up are purely lateral axes, there is no need for multiple ensureVisible retry after focus. */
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
        val isTarget = wrapper.semanticsNode.allContentText?.contains("Item 4") == true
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
        // Single-pass ScrollBy only: multi-pass in the same coroutine continuation repeats the same dy when layout is not updated (see 1.log pass=1..6 all 168).
        // Multi-frame settle is handled by [maybeEnsureVisibleAfterGainAccessibilityFocus] delaysMs.
        markSemanticsContentInvalidated()
        invalidateNavigationOrderCaches()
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
     * Nested scroll: send [SCROLLED] to the host only for the inner scrolling container.
     * The outer full-page List must not take that context. See the companion switch.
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
     * @return whether [SemanticsActions.ScrollBy] ran on any ancestor. An outer layer may not
     * send [SCROLLED] for a nested scroll. See [shouldEmitScrolledForNestedEnsureVisibleScroll].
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
     * Bottom margin is a fraction of the current scroll viewport. A nested short list does not
     * use the full-screen 160dp. Take the smaller of that and
     * [COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP], and stay within about half the
     * viewport height so targetBottom does not pass the viewport.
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
     * Cap one ScrollBy so Lazy layout can keep converging on later frames.
     * One large jump leaves the green box on the old rect.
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
     * **Native stack routing/multi-instance **: ArkUI side `page` Wait will still send its own 2048/focus chain; CMP can only be in this [AccessibilityMediator] Inside to heavy.
     * `refreshPageShowFocusGlobally` walks every instance. A main scene that does not pass
     * [shouldEmitPageNavigationAccessibilitySignalsToHost] does not send root 32 or 2048.
     * The host still handles the foreground GAIN and CLEAR storm through the winner provider.
     * If the reader speaks the page once and the Skia title once, two container layers each
     * reported. That is not two dedupe variables overlapping.
     */
    internal fun onPageShow() {
        if (!accessibilityEnabled || providerUnregistered) return
        val now = nowMs
        val isLikelyLayoutTransient = now - lastLayoutActivityTimeMs < COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS
        
        // Same as the full-page navigation signals in [checkForSemanticsChanges].
        // [refreshPageShowFocusGlobally] walks every Mediator. If a non-owner main scene still
        // calls requestIdentityRefresh, PAGE_STATE and FOCUSED go out together with the
        // heuristic owner, and the host focuses twice.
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
        // When the current focus is stable and valid, do not refresh identity.
        // That avoids speaking the title again after several instances return.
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
     * The main scene sends [PAGE_STATE_UPDATE]. When the overlay switch is on, [PAGE_OPEN]
     * replaces STATE. That is the default.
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
     * Material3 [SnackbarHost]: the same node has PaneTitle and LiveRegion and is not a Dialog.
     * Treat it as a short-lived announcement surface.
     */
    private fun isTransientAnnouncementSurface(node: SemanticsNode): Boolean {
        val u = node.unmergedConfig
        if (!u.contains(SemanticsProperties.PaneTitle)) return false
        if (u.getOrNull(SemanticsProperties.LiveRegion) == null) return false
        if (u.contains(SemanticsProperties.IsDialog)) return false
        return true
    }

    /**
     * One SnackbarHost insert: a transient root (PaneTitle and LiveRegion) plus several child
     * semantics nodes. A child may have no paneTitle.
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
     * On exit the Snackbar host can briefly carry [SemanticsProperties.IsDialog], and ArkUI
     * often reports Dialog. [isTransientAnnouncementSurface] then becomes false. Decide that
     * a subtree is a Snackbar from PaneTitle and LiveRegion only.
     */
    private fun isSnackBarPaneHostForRemovalNavSuppression(node: SemanticsNode): Boolean {
        val u = node.unmergedConfig
        if (!u.contains(SemanticsProperties.PaneTitle)) return false
        if (u.getOrNull(SemanticsProperties.LiveRegion) == null) return false
        return true
    }

    /**
     * Whether the removed node from the previous snapshot belongs to the Snackbar transient subtree (host or its ancestor on the exit frame chain).
     * Children can be removed first, so removedIds has no host, or the host may no longer
     * satisfy [isTransientAnnouncementSurface] on exit.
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
        
        // The time tiers are unified, so the throttle always applies and the extra `> 0L` check is gone.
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
        
        // Step 2: Soft-invalidate semantics cache.
        // Keep existing map for O(1) FindById during page_show Hover storm; mark dirty so
        // createNodeInfo / getSemanticsNode use live clip and the next warm/rebuild refreshes
        // geometry + ExportTree Bind. Dropping the map here forced O(N) finds × Hover → AppFreeze.
        markSemanticsContentInvalidated()
        if (!COMPOSE_A11Y_SOFT_IDENTITY_REFRESH_KEEP_MAP) {
            _allSemanticsNodes = null
        } else {
            // Soft-keep: lightweight sync Bind with the current map first; hole portals need not wait for async warm;
            // the full node set is still refreshed on the next beat by adoptSemanticsNodesSnapshot.
            _allSemanticsNodes?.let { syncExportTreePlaceholders(it) }
        }
        _previousSemanticsNodes = null
        _allSemanticsNodes = null
        semanticsIdSparseLiveCache.clear()
        bulkSemanticsLookupMap = null
        transientSnackBarTrackedSemanticsIds.clear()
        lightPrefetchUntilMs = nowMs + COMPOSE_A11Y_LIGHT_PREFETCH_WINDOW_MS

        // Async warm map: do not sync full rebuild on the FindById/Hover stack; next beat adoptSemanticsNodesSnapshot clears dirty + syncs Bind.
        if (COMPOSE_A11Y_SOFT_IDENTITY_REFRESH_KEEP_MAP) {
            coroutineScope.launch {
                yield()
                // dispose() cancels the scope; when Full is off but Inspect is still on, a warm map is still needed.
                if (!isProviderQueryEnabled) return@launch
                warmSemanticsMapIfNeeded("identity_refresh_async")
            }
        }
        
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
                "requestIdentityRefresh scheduled (needsInitialFocus=$needsInitialFocus, focusId=$requestFocusId, " +
                    "keepMap=$COMPOSE_A11Y_SOFT_IDENTITY_REFRESH_KEEP_MAP lightPrefetchUntil=$lightPrefetchUntilMs)",
            )
        }
    }

    /**
     * Called when system configuration changes (font size, theme, orientation, etc.)
     * Invalidates layout caches and schedules incremental update check
     */
    internal fun onConfigurationUpdate() {
        if (!accessibilityEnabled || providerUnregistered) return
        if (COMPOSE_A11Y_INTERNAL_DIAG) {
            kLog.d("ComposeA11y:", "onConfigurationUpdate: invalidating layout caches")
        }
        markSemanticsContentInvalidated()
        _allSemanticsNodes = null
        _previousSemanticsNodes = null
        _allSemanticsNodes = null
        semanticsIdSparseLiveCache.clear()
        bulkSemanticsLookupMap = null
        transientSnackBarTrackedSemanticsIds.clear()
        clearNavigationOrderCaches()
        
        // Rotation layout is heavier than normal increment, wait for 150ms at most before making model snapshot;
        // Social calendar onSemanticsChange may cancel this job, and that doesn't matter (onSemanticsChange's 48ms job will take over).
        accessibilityJob?.cancel()
        accessibilityJob = coroutineScope.launch {
            delay(A11Y_TIME_SHORT_MS) // Give rotation layout more time to settle (orientation change)
            checkForSemanticsChanges()
        }
        
        // Coordinates refresh dirty: ArkUI caches the old interface coordinates after rotation, and the position of the focus ring on the screen is even in the old position.
        // Not as part of accessibilityJob to avoid being interrupted by onSemanticsChange.
        val savedFocusId = accessibilityFocusedId
        if (savedFocusId > 0) {
            coordinateRefreshJob?.cancel()
            coordinateRefreshJob = coroutineScope.launch {
                // 500ms After: Rotation animation + layout should be completed, resend FOCUSED with new coordinates to correct the cursor offset.
                delay(A11Y_TIME_MEDIUM_MS)
                val fid = accessibilityFocusedId
                if (fid > 0 && fid == savedFocusId) {
                    if (COMPOSE_A11Y_INTERNAL_DIAG) {
                        kLog.d("ComposeA11y:", "onConfigurationUpdate: coordinate refresh pulse for focusId=$fid")
                    }
                    markSemanticsContentInvalidated()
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
        if (!accessibilityEnabled || providerUnregistered) return
        
        // 1. Root level de-duplication interception: If the physical attributes of the horizontal and vertical screens are exactly the same as the last time, it means that this is only a redundant system confirmation notice, and it is intercepted directly!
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
        
        // 2. Record and update the physical status and release the first true screen cut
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
        
        // Set focus lock: guard the target node in both directions during rotation (CLEAR false success + GAIN block), and refresh the coordinates by Pulse and rebroadcast after expiration.
        // Window = rotation (~300ms) + accessibility rescan (~200ms) + margin (~500ms).
        // That sum is about A11Y_TIME_LONG_MS.
        // The time window expires automatically and does not require manual clearing.
        if (rotationSavedFocusId > 0) {
            focusLockTargetId = rotationSavedFocusId
            focusLockUntilMs = nowMs + A11Y_TIME_LONG_MS
        }
        
        // After rotation, invalidate all caches but preserve focus ID.
        rotationFocusJob = coroutineScope.launch {
            // Delay 300ms: Trigger as soon as the system rotation layout is basically stable, re-anchor the focus and read the correct node before the screen is ready to read the Title! fallback
            delay(A11Y_TIME_SHORT_MS)

            val focusId = rotationSavedFocusId
            if (focusId > 0) {
                if (COMPOSE_A11Y_INTERNAL_DIAG) {
                    kLog.d("ComposeA11y:", "Rotation focus correction (Pulse): re-anchoring focus for id=$focusId")
                }
                markSemanticsContentInvalidated()
                _allSemanticsNodes = null

                // Physical Focus Recovery: Perform a complete 5-step signal combination punch to instantly weld the focus to the target and open the mouth to read aloud
                forceRestoreAccessibilityFocusSignals(focusId)
            }
        }
    }
    
    /**
     * Tell ArkUI that the semantics path from [elementId] to the root changed.
     * Each ancestor used to send [PAGE_CONTENT_UPDATE]. That was dozens of sends in one frame,
     * and the reader walked every id on the path, so focus jumped between the TopBar and
     * list items. Send one root-level [PAGE_CONTENT_UPDATE]. The system loads a node with
     * findNodeById when it needs it.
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
        // Originally in the right [elementId] PAGE_CONTENT is sent; now merged to root one-shot, see function comment.
        if (elementId == rootId) {
            if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldEmitPageNavigationAccessibilitySignalsToHost(this)) {
                sendEvent(elementId, ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_PAGE_CONTENT_UPDATE)
            }
        }
    }

    companion object {
        // ---------------------------------------------------------------------------
        // Log switch. It only affects kLog and HiLog. Default false, so a release build drops the string.
        // ---------------------------------------------------------------------------
        /** Locally troubleshoot the L2 page focus resolution: cache/ unplaced /traversal miss contexts. */
        private const val COMPOSE_A11Y_FOCUS_LOOKUP_DIAG = false
        /**
         * is true: in [createNodeInfo] by [logAccessibilityBoundsDiagnostics] Print setScreenRect and boundsInWindow, etc.
         * and detects RECT_CHANGED_AFTER_PREV. [COMPOSE_A11Y_BOUNDS_ATTRS_DIAG] Independent.
         * Default false;Lazy is temporarily turned on during cross-line failback troubleshooting.
         */
        private const val COMPOSE_A11Y_BOUNDS_DIAG = false
        /** is true: in [populateArkUIAccessibilityElementInfo] Print one line of A11Y_ATTRS for each node (very large). */
        private const val COMPOSE_A11Y_BOUNDS_ATTRS_DIAG = false
        /** Logs for overlay and pageShow focus correction. Default false. */
        private const val COMPOSE_A11Y_TRACE_FOCUS_RESTORE = false
        /** Debug for the hot Find, Execute, and sendEvent paths. */
        private const val COMPOSE_A11Y_HOTPATH_TRACE = false
        /** Debug for cooler paths: semantics scan, navigation stableScan, rotation, dispose, and bounds handoff. */
        private const val COMPOSE_A11Y_INTERNAL_DIAG = false
        /**
         * True: Print [maybeEnsureVisibleAfterGainAccessibilityFocus] / [ensureVisible] Skip reason, whether to scroll, secondary pass, etc.
         * Independent of [COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS]. Affects logs only. Default false.
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_DIAG = false
        /**
         * True: print `PAGE_CONTENT_DIAG` with added, removed, changedRoots, and each emit branch.
         * Used when Toast, Snackbar, and [PAGE_CONTENT_UPDATE] need a trace. Default false.
         */
        private const val COMPOSE_A11Y_SEMANTICS_CONTENT_DIFF_DIAG = false

        // ---------------------------------------------------------------------------
        // Accessibility time tiers.
        // ---------------------------------------------------------------------------
        /** Fine debounce, 48ms. About three frames. The smallest debounce for a semantics refresh. */
        private const val A11Y_TIME_DEBOUNCE_MS = 48L
        /** Very short window, 150ms. A brief state buffer or grace period. */
        private const val A11Y_TIME_TINY_MS = 150L
        /** Fast window, 300ms. High-frequency signal filtering or a quick re-anchor. */
        private const val A11Y_TIME_SHORT_MS = 300L
        /** Standard window, 500ms. Layout-change suppression and focus-clear cooldown. */
        private const val A11Y_TIME_MEDIUM_MS = 500L
        /** Stability window, 1000ms. Dialog recovery and protection after a page loads. */
        private const val A11Y_TIME_LONG_MS = 1000L
        /** Long window, 2000ms. Navigation protection, or the longest wait after a failure. */
        private const val A11Y_TIME_EXTENDED_MS = 2000L

        // ---------------------------------------------------------------------------
        // Core layout and signal control (original top-level migration)
        // ---------------------------------------------------------------------------
        /** Layout change window: In this window (e.g. keyboard pop-up, rotation, list insertion), suppress some of the "auto-calibration" logic that easily causes focus to jump.*/
        private const val COMPOSE_A11Y_LAYOUT_TRANSIENT_WINDOW_MS = A11Y_TIME_MEDIUM_MS
        /** Cooldown period of focus clearing: ArkUI may send CLEAR repeatedly during fast navigation, and silent processing is performed on CLEAR with the same ID in this window. */
        private const val COMPOSE_A11Y_FOCUS_CLEAR_COOLDOWN_MS = A11Y_TIME_MEDIUM_MS
        /** Root node content update cooldown period: Prevent reading overlap caused by repeated full-page refreshes in a short period of time. */
        private const val COMPOSE_A11Y_ROOT_PAGE_CONTENT_COOLDOWN_MS = A11Y_TIME_MEDIUM_MS

        // ---------------------------------------------------------------------------
        // Overlay and pageShow focus guard. This changes behavior, not only logs.
        // ---------------------------------------------------------------------------
        /** For a short window after an overlay closes, if the host tries to move focus back
         * to Back, keep the anchor of the parent page that was just restored. */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_ENABLED = true
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_WINDOW_MS = A11Y_TIME_LONG_MS
        /** After the base window, extend the guard if the host keeps sending a bad GAIN at
         * short intervals. Leave the guard when the silence is longer than this. */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_EXTEND_IDLE_MS = A11Y_TIME_SHORT_MS
        /** overlay restore guard Absolute cap prevents unlimited renewal on abnormal devices. */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_GUARD_MAX_WINDOW_MS = A11Y_TIME_EXTENDED_MS
        /**
         * true: Within a short window after overlay recovery, if the internal focus is already at the anchor point and the host still sends GAIN to other ids (after correction effective==current focus),
         * Do not send 2048, 32768, FOCUS_NODE, or ANNOUNCE again. This avoids the
         * "Minimal dialog..." case in 1.log. See [COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_HOST_REANCHOR_MS].
         */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_REDUNDANT_HOST_REANCHOR = true
        /** Measured from [lastOverlayDismissRestoredAtMs]. Suppress that resend only for this
         * many milliseconds. After the timeout, send again so a slow host can catch up. */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_SUPPRESS_HOST_REANCHOR_MS = A11Y_TIME_SHORT_MS
        /** requested!=effective time **2048(requestFocus)** FOCUSED/32768 is not subject to this limitation. */
        private const val COMPOSE_A11Y_OVERLAY_RESTORE_REANCHOR_MIN_INTERVAL_MS = A11Y_TIME_SHORT_MS
        private const val COMPOSE_A11Y_PAGE_SHOW_GAIN_GUARD_ENABLED = true
        private const val COMPOSE_A11Y_PAGE_SHOW_GAIN_GUARD_WINDOW_MS = A11Y_TIME_MEDIUM_MS
        /** If the host immediately refills the same id GAIN after CLEAR, press the one-time token and swallow it directly. */
        private const val COMPOSE_A11Y_SUPPRESS_STALE_REGAIN_AFTER_HOST_CLEAR = true
        /**
         * [suppressStaleRegainAfterClear] applies only while the swallowed anchor
         * [lastClearedFocusedIdForSequentialTraversal] equals elementId, and only for a few
         * milliseconds after the CLEAR token was consumed. If the host then sends GAIN for
         * that same virtualId, swallow it and return true. Internal focus is -1, or it is
         * still the same id: CLEAR and GAIN are out of order (1.log 09:12:24.930 to 25.004).
         * That avoids a second XComponent 65536. 0 turns this off. A new CLEAR sets
         * [lastHostClearActionElementId] to that id. This path requires
         * `lastHostClearActionElementId != elementId` so the legal first move still runs.
         */
        private const val COMPOSE_A11Y_SUPPRESS_HOST_GAIN_REPLAY_MS_AFTER_STALE_SUPPRESS = A11Y_TIME_SHORT_MS
        /**
         * host [GAIN_ACCESSIBILITY_FOCUS] Full path taken and issued for ** same request id** [ACCESSIBILITY_FOCUSED] After, within ** milliseconds ** if
         * [accessibilityFocusedId] is-1 ** or ** is still the id (GAIN of the second beat falls into the library earlier than the corresponding CLEAR), and [lastHostClearActionElementId] If it is not reset to the same id, GAIN with the same id will be swallowed directly.
         * Limits a replay storm. It does not depend on the stale anchor still being set. 0 turns it off.
         */
        private const val COMPOSE_A11Y_SUPPRESS_HOST_DUPLICATE_GAIN_SAME_REQUESTED_ID_MS = A11Y_TIME_MEDIUM_MS
        /** pageShow: swallow the next passive CLEAR of the same id only after the GAIN path
         * has written the seed. See [pendingPageShowAutoFocusedIdForClearSuppress]. */
        private const val COMPOSE_A11Y_SUPPRESS_PASSIVE_CLEAR_AFTER_PAGE_SHOW_AUTO_FOCUS = true
        /** pageShow: if focus is still stable and valid, do not refresh identity.
         * That avoids speaking the title again. */
        private const val COMPOSE_A11Y_SKIP_IDENTITY_REFRESH_WHEN_FOCUS_STABLE_ON_PAGE_SHOW = true
        /** Global: collapse repeated ACCESSIBILITY_FOCUSED on the same node, so a page return
         * or a heavy re-anchor does not read the title again. */
        private const val COMPOSE_A11Y_DEBOUNCE_DUPLICATE_FOCUSED_EVENT = true
        /**
         * In 1.log a host title CLEAR or GAIN clears [lastSentAccessibilityFocusedEventId]
         * on the CLEAR path, so the debounce cannot collapse events across the storm.
         * This switch lets the first FOCUSED for a virtualId through under one broadcast key.
         * The key increments only in the success body of [requestIdentityRefresh], not when
         * the id changes, so a diff that resends FOCUSED for another node does not bump it.
         */
        private const val COMPOSE_A11Y_COALESCE_REPEAT_FOCUSED_SAME_BROADCAST_KEY = true
        /**
         * Path not "Resync after Host CLEAR Set Pending": successfully issued [ACCESSIBILITY_FOCUSED] The same virtualId will not send the next packet within ** this millisecond **.
         * pending resynchronization [pendingHostClearResyncThisSend] Snapshots distinguish between packets that are released after CLEAR is blocked by mistake.
         * Set to 0 off.
         */
        private const val COMPOSE_A11Y_THROTTLE_REPEAT_FOCUSED_SAME_ID_MS = A11Y_TIME_TINY_MS
        /**
         * Any path successfully sent [ACCESSIBILITY_FOCUSED] After that, the same virtualId will not send the next packet (including pending resynchronization and GAIN direct) within ** this millisecond **,
         * Blocks 1.log where host GAIN waves are farther apart than the old MIN_GAP and each
         * one still reads the title. [requestIdentityRefresh] resets the anchor. 0 turns it off.
         */
        private const val COMPOSE_A11Y_SAME_VIRTUAL_ID_FOCUSED_GLOBAL_COOLDOWN_MS = A11Y_TIME_MEDIUM_MS
        /**
         * On the first [checkForSemanticsChanges] frame, when _previousSemanticsNodes is null,
         * if a host GAIN already set [accessibilityFocusedId] to the same id as
         * [findInitialFocusCandidate], do not call [sendFullPageRefreshEvents].
         * That avoids speaking the title twice. When [forceInitialFocus] is true, the
         * stableScan winner, the full focus-landing chain still runs.
         */
        private const val COMPOSE_A11Y_SKIP_REDUNDANT_INITIAL_FOCUS_WHEN_ALREADY_FOCUSED = true
        /**
         * After [requestIdentityRefresh] or [sendFullPageRefreshEvents], the first frame
         * already sent root 2048. [checkForSemanticsChanges] with previous null must not
         * send 32 and 2048 again, or the host reads and refocuses (1.log, about 692ms apart).
         * Inside this window the null branch skips [emitMajorPageStructuralSignal] and root 2048.
         * 0 turns it off.
         */
        private const val COMPOSE_A11Y_SUPPRESS_REDUNDANT_NULL_BRANCH_PAGE_REFRESH_MS = A11Y_TIME_LONG_MS
        /**
         * true: null branch cause of first frame [COMPOSE_A11Y_SUPPRESS_REDUNDANT_NULL_BRANCH_PAGE_REFRESH_MS] Skip root 32+2048,
         * The initial focus clear no longer sends a second root [PAGE_CONTENT_UPDATE].
         * It sends only [sendPathUpdate] and [ACCESSIBILITY_FOCUSED].
         */
        private const val COMPOSE_A11Y_INITIAL_FOCUS_LIGHTWEIGHT_AFTER_REDUNDANT_NULL_SUPPRESS = true
        /**
         * When true: after [requestIdentityRefresh] on this page, if the first-frame candidate
         * is in [hostStaleRegainSuppressedIdsThisRefresh], the light path does not send
         * [ACCESSIBILITY_FOCUSED] again. The set keeps every stale id, not only the last one.
         */
        private const val COMPOSE_A11Y_SKIP_INITIAL_FOCUSED_WHEN_STALE_REGAIN_SUPPRESSED = true
        /**
         * When true, the light initial path skips another [ACCESSIBILITY_FOCUSED] whenever
         * [hostStaleRegainSuppressedIdsThisRefresh] is not empty. This page swallowed a stale
         * GAIN, and the candidate does not have to be in the set. In 1.log the host keeps
         * probing the title (10) while [findInitialFocusCandidate] often returns another id,
         * so "candidate is in the set" does not stop the overlap. When false, skip only if
         * the candidate id is in the set.
         */
        private const val COMPOSE_A11Y_LIGHTWEIGHT_INITIAL_SKIP_FOCUSED_WHEN_ANY_STALE_REGAIN = true

        // ---------------------------------------------------------------------------
        // ensureVisible: viewport margin, one ScrollBy cap, and scrolling into view after focus.
        // ---------------------------------------------------------------------------
        /**
         * Main switch: whether CMP may call ScrollBy so a focused element becomes visible.
         * This is a workaround. Default off, until the platform provides a scroll-to-node API.
         */
        private const val COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN = false

        /**
         * [ensureVisible] bottom margin is the smaller of viewport height times the factor and
         * [COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP]. A nested short list, about
         * 100px tall, shrinks the margin with the viewport. A full-screen list is capped by max dp.
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_FRACTION_OF_VIEWPORT = 0.08f // Reduced from 0.18f

        /** Maximum margin (dp) for the bottom edge, scaled to the viewport in minutes to avoid excessive margin for large scrolling areas. Set to 0 to scale only, not to cap by dp. */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_BOTTOM_COMFORT_MAX_DP = 40f // Reduced from 200f

        /**
         * once [SemanticsActions.ScrollBy] Maximum ratio of relative scrolling viewport width/height (0.5≈ half screen), and framing [maybeEnsureVisibleAfterGainAccessibilityFocus] To cooperate.
         * Set to 0 to indicate no limit (restore single roll-over difference).
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT = 0.5f

        /**
         * When true, landing accessibility focus on a node tries [ensureVisible], the same
         * idea as show-on-screen. A list can follow focus, and Lazy can prefetch while focus
         * moves through it. Set false if this fights navigation landing.
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_ON_GAIN_FOCUS = COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN

        /**
         * When true, an ancestor with only a horizontal scroll axis
         * (`HorizontalScrollAxisRange` and no `VerticalScrollAxisRange`, such as LazyRow)
         * does not run [ensureVisible] or [ensureVisibleForRootScreenEdgeComfort] ScrollBy.
         * That avoids RTL and Lazy stacking with host geometry and losing focus.
         * An outer vertical scroller plus an inner one still scrolls the vertical ancestor
         * into the viewport. Set false to bring horizontal show-on-screen back.
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_SKIP_PURE_HORIZONTAL_SCROLL = true

        // ---------------------------------------------------------------------------
        // CLEAR then GAIN: same-container correction, explicit click bypass, and ANNOUNCE.
        // ---------------------------------------------------------------------------
        /**
         * When true, if the host GAINs the outer node at the top within a short window after
         * CLEAR of the current focus, move the target to a neighbor in the same scroll
         * container. Prefer the next item, then the previous one. This runs only when the
         * requested index is before the cleared index, so normal navigation is left alone.
         */
        private const val COMPOSE_A11Y_GAIN_FOCUS_KEEP_WITHIN_SCROLL_CONTAINER_AFTER_CLEAR = false

        /** Window, in ms, for the CLEAR-to-GAIN correction used with
         * [COMPOSE_A11Y_GAIN_FOCUS_KEEP_WITHIN_SCROLL_CONTAINER_AFTER_CLEAR]. */
        private const val COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_AFTER_CLEAR_WINDOW_MS = A11Y_TIME_MEDIUM_MS

        /** CLEAR Maximum number of steps to scan candidate neighbors in linear order on both sides of a node (same container precedence). */
        private const val COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_NEARBY_SCAN_SPAN = 8

        /** True: When GAIN target is overridden to internal node, ANNOUNCE is reissued to correct voice broadcast content. override */
        private const val COMPOSE_A11Y_ANNOUNCE_ON_GAIN_OVERRIDE = true

        /** After a click or long press, if the requested id matches inside this window,
         * do not apply the anti-jump override. */
        private const val COMPOSE_A11Y_GAIN_FOCUS_EXPLICIT_ACTION_BYPASS_WINDOW_MS = A11Y_TIME_MEDIUM_MS
        /** How long an internal landing point stays valid for a continuous override, in ms. */
        private const val COMPOSE_A11Y_GAIN_FOCUS_OVERRIDE_CONTINUITY_WINDOW_MS = A11Y_TIME_EXTENDED_MS
        /** External requested jump backflow by mistake, priority reuse the current internal focus in the short window, avoid back to jump again after. */
        private const val COMPOSE_A11Y_GAIN_FOCUS_REUSE_CURRENT_FOCUS_WINDOW_MS = A11Y_TIME_LONG_MS

        // ---------------------------------------------------------------------------
        // Reader finger leaves the XComponent: HOVER_EXIT guard.
        // ---------------------------------------------------------------------------
        /**
         * HOVER_EXIT guard: while focus moves inside an inner scroll container, ignore a
         * brief boundary exit that would clear focus. That keeps the host from moving the
         * sequential-navigation anchor onto an outside node chain.
         */
        private const val COMPOSE_A11Y_HOVER_EXIT_CLEAR_GUARD_ENABLED = true
        private const val COMPOSE_A11Y_HOVER_EXIT_NATIVE_HANDOFF_FRESH_WINDOW_MS = A11Y_TIME_MEDIUM_MS

        // ---------------------------------------------------------------------------
        // Nested scroll: when to send SCROLLED for an outer container.
        // ---------------------------------------------------------------------------
        /**
         * Typical case: an outer `Column.verticalScroll` plus an inner `LazyColumn`
         * (two or more ScrollBy ancestors). [ensureVisible] and
         * [ensureVisibleForRootScreenEdgeComfort] still ScrollBy on each layer so the
         * focused item enters the viewport. Sending
         * [ARKUI_ACCESSIBILITY_NATIVE_EVENT_TYPE_SCROLLED] for the outer container makes
         * ArkUI bind the accessibility context to the whole-page List. The reader then
         * treats focus as taken by the outer layer (1.log: eventType=4096, componentType List).
         * When true, SCROLLED is sent only for the innermost scrolling ancestor.
         */
        private const val COMPOSE_A11Y_NESTED_SCROLL_SUPPRESS_OUTER_SCROLLED_EVENT = true

        // ---------------------------------------------------------------------------
        // Linear order: next pre-roll, auxiliary CLEAR pre-roll distance
        // ---------------------------------------------------------------------------
        /**
         * When true, if the linear next semantics id is known, call [ensureVisible] before
         * the next GAIN:
         * - [findNextFocusAccessibilityNode] when the next item is hit;
         * - [prefetchLinearNeighborsBidirectionalOnClear] on [CLEAR_ACCESSIBILITY_FOCUS],
         *   which probes the previous and next neighbors.
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_LINEAR_NEIGHBOR = false

        /**
         * Extra CLEAR path: the cleared id is not the current accessibility focus.
         * Prefetch-scroll that id only when its distance in [linearFocusableNodesForNavigation]
         * is at most this value. A larger gap is skipped so a distant clear does not scroll the page.
         * Logs show ids 61 and 72 stay 2 to 4 items apart.
         */
        private const val COMPOSE_A11Y_AUXILIARY_CLEAR_PREFETCH_MAX_LINEAR_DISTANCE = 8

        // ---------------------------------------------------------------------------
        // After focus lands, the viewport safety pass can scroll back from the screen edge.
        // ---------------------------------------------------------------------------
        /**
         * When true, inside [maybeEnsureVisibleAfterGainAccessibilityFocus], after
         * [ensureVisible], if the focused rect is closer to the nearest scrolled viewport
         * edge than the safety margin, ScrollBy along that ancestor. This does not guess
         * the next focus direction.
         */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_AFTER_GAIN = COMPOSE_A11Y_ENABLE_SHOW_ON_SCREEN

        /** Minimum distance to keep above or below the viewport, in dp. */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_AFTER_GAIN_DP = 72f

        /** safety belt and `max(dp, Focus height × scale)` max; makes the Bottom fit decision related to the current focus box size rather than fixed viewport scale. */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_FRACTION_OF_ELEMENT_HEIGHT = 0.22f

        /** Cap for one side's safety margin as a fraction of the viewport. In 1.log,
         * `0.18 x viewport` was too large, safePx was about half the screen, and the same dy repeated. */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_MAX_INSET_FRACTION_OF_VIEWPORT = 0.20f

        /** Cap for one ScrollBy as a fraction of the viewport. It may be higher than
         * [COMPOSE_A11Y_ENSURE_VISIBLE_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT]. */
        private const val COMPOSE_A11Y_SCREEN_EDGE_COMFORT_MAX_SCROLL_DELTA_FRACTION_OF_VIEWPORT = 0.92f

        // ---------------------------------------------------------------------------
        // Stable layout after rolling, FOCUS_NODE ending, whether to reissue ACCESSIBILITY_FOCUSED
        // ---------------------------------------------------------------------------
        /**
         * ScrollBy Lazy: read-boundaries/notify host again (ms). adjust-boundaries often lag within a frame after rolling, 16ms tight; bounds adjustedBounds
         * and [sendAccessibilityFocusBoundsRefreshAfterScroll] with a slight stretch to increase that probability that the green box is consistent with the node (1. log: 32 ms last frame still off).
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_POST_SCROLL_LAYOUT_SETTLE_MS = A11Y_TIME_DEBOUNCE_MS

        /**
         * in [maybeEnsureVisibleAfterGainAccessibilityFocus] If a ScrollBy has occurred in the
         * After [sendAccessibilityFocusBoundsRefreshAfterScroll], wait this many milliseconds
         * and send one [FOCUS_NODE_UPDATE]. 0 turns it off. Used when a Lazy multi-step
         * scroll needs one more beat for geometry to settle.
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_TRAILING_FOCUS_NODE_MS = 56L

        /**
         * When true, after [ensureVisible] or the safety scroll, send [ACCESSIBILITY_FOCUSED]
         * and then [FOCUS_NODE_UPDATE] again. See the [onOrientationChanged] comment.
         * When false, send only FOCUS_NODE_UPDATE. Use that if the reader speaks focus
         * again for the same control.
         */
        private const val COMPOSE_A11Y_POST_SCROLL_RESEND_ACCESSIBILITY_FOCUSED = true

        // ---------------------------------------------------------------------------
        // Linear Roll-Forward: Multiple EnsureVisible, Roll-Forward Re-Check bounds
        // ---------------------------------------------------------------------------
        /** [tryPrefetchEnsureVisibleForLinearNeighbor] Continuous for the same id [ensureVisible] The maximum number of rounds (Lazy multiframe convergence). */
        private const val COMPOSE_A11Y_PREFETCH_ENSURE_VISIBLE_MAX_PASSES = 4

        /**
         * When true, if a forward [ensureVisible] actually ScrollBy, recheck that id's bounds
         * and send [FOCUS_NODE_UPDATE]. The next frame's GAIN then does not keep the old coordinates.
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_PREFETCH_REFRESH_BOUNDS_AFTER_SCROLL = true

        // ---------------------------------------------------------------------------
        // Rectangle reporting ArkUI: Refresh after GAIN
        // ---------------------------------------------------------------------------
        /**
         * When true, [GAIN_ACCESSIBILITY_FOCUS] sends [ACCESSIBILITY_FOCUSED] and then
         * [FOCUS_NODE_UPDATE], so the host uses the layout rect.
         */
        private const val COMPOSE_A11Y_GAIN_FOCUSED_BOUNDS_REFRESH = true

        // ---------------------------------------------------------------------------
        // ensureVisible Secondary layout retry;STICKY path required isPlaced
        // ---------------------------------------------------------------------------
        /**
         * True: First frame [ensureVisible] Delay one frame and try again (Lazy combination after bounds/clipping may change).
         */
        private const val COMPOSE_A11Y_ENSURE_VISIBLE_POST_LAYOUT_RETRY = true

        /**
         * When true:[findFocusedAccessibilityNode] STICKY Path Out of Window Requirements [LayoutNode.isPlaced] At the same time as effective geometry,
         * Mitigate unplaced Lazy item Host-10002/green box misplaced when STICKY. Navigation landing/ pending /new focus is still relaxed within 500ms (consistent with empty rect tolerance). placement
         * Set false if this fights the Lazy first-frame focus grab.
         */
        private const val COMPOSE_A11Y_STICKY_REQUIRES_PLACED = true

        // ---------------------------------------------------------------------------
        // Overlay page events: PAGE_OPEN and PAGE_STATE, replace or stack.
        // ---------------------------------------------------------------------------
        /**
         * When true, an overlay Dialog or Popup sends [PAGE_OPEN] instead of
         * [PAGE_STATE_UPDATE]. If [COMPOSE_A11Y_OVERLAY_PAGE_EVENT_STACK] is also true,
         * STATE is sent again after OPEN.
         */
        private const val COMPOSE_A11Y_OVERLAY_PAGE_OPEN_CLOSE_ENABLED = true

        /** When true, send PAGE_STATE again on top of Replace.
         * Only for comparing reader behavior. */
        private const val COMPOSE_A11Y_OVERLAY_PAGE_EVENT_STACK = false

        // ---------------------------------------------------------------------------
        // Snackbar and Root PAGE_CONTENT Suppression Strategies
        // ---------------------------------------------------------------------------
        /**
         * When true, a PaneTitle plus LiveRegion surface that is not a Dialog, such as
         * SnackbarHost, only sends ANNOUNCE. A Snackbar that only grows does not send
         * a root-level PAGE_CONTENT update.
         */
        private const val COMPOSE_A11Y_TRANSIENT_PANE_ANNOUNCE_ONLY = true

        /**
         * Experiment: semantic nodes removed in this frame ** all ** belong to [transientSnackBarTrackedSemanticsIds] registered Snackbar subtree,
         * Do not send a root [PAGE_CONTENT_UPDATE]. Send a subtree 2048 for [keepFocusId]
         * only, as with a transient add or pure geometry. That keeps ArkUI from clearing
         * focus and then walking DFS to TopBar Back. Set false once the product behavior
         * is settled.
         */
        private const val COMPOSE_A11Y_TRANSIENT_SNACKBAR_DISMISS_SUPPRESS_ROOT_PAGE_CONTENT = true

        // ---------------------------------------------------------------------------
        // Large Delta Subtree: Suppress root-level requestFocus (churn / changedRoots threshold)
        // ---------------------------------------------------------------------------
        /**
         * LazyList/LazyGrid Continuous scrolling single frame often appear a lot of added+removed (pool multiplexing), or **added+removed a few but many changedRoots**
         * A one-cell pool plus geometry or merged-bounds jitter on many children
         * (1.log: churn=1, changedRoots=14) still took normal_root and landed on Back.
         * A root [PAGE_CONTENT_UPDATE], even with requestFocus on the current item, makes
         * the host CLEAR and DFS to the TopBar title again.
         * When true, and churn is at least [COMPOSE_A11Y_LARGE_INCREMENTAL_CHURN_THRESHOLD]
         * or changedRoots is at least [COMPOSE_A11Y_CHANGED_ROOTS_SUBTREE_ONLY_THRESHOLD],
         * and this is not [pageNavigationDetected], and the focus rect is still active:
         * send one subtree 2048 for keepFocusId with requestFocusId=keepFocusId.
         * Do not send the root event, and do not add ACCESSIBILITY_FOCUSED.
         * Same as snackbar dismiss and pure geometry.
         */
        private const val COMPOSE_A11Y_LARGE_INCREMENTAL_SUPPRESS_ROOT_REQUEST_FOCUS = true

        /** and [COMPOSE_A11Y_LARGE_INCREMENTAL_SUPPRESS_ROOT_REQUEST_FOCUS] Fit:`addedIds.size + removedIds.size` The lower limit. */
        private const val COMPOSE_A11Y_LARGE_INCREMENTAL_CHURN_THRESHOLD = 10

        /**
         * and [COMPOSE_A11Y_LARGE_INCREMENTAL_SUPPRESS_ROOT_REQUEST_FOCUS] fits: this frame [diffSemanticsTrees] returned `changedRoots` The lower limit of quantity.
         * One Lazy scroll frame often adds or removes a single semantics id, while many rows
         * change geometry at once. Churn stays under
         * [COMPOSE_A11Y_LARGE_INCREMENTAL_CHURN_THRESHOLD], but the update should still be
         * subtree-only so the root 2048 is not sent.
         */
        private const val COMPOSE_A11Y_CHANGED_ROOTS_SUBTREE_ONLY_THRESHOLD = 8

        // ---------------------------------------------------------------------------
        // Virtual Root, Semantic Tree Size and Increment PAGE_CONTENT
        // ---------------------------------------------------------------------------
        private const val HOST_VIEW_PARENT_ID = -2100000
        private const val TREE_SIZE_CAP_FOR_INCREMENTAL = 32768
        private const val MAX_RECURSIVE_PREFETCH_NODES = 256
        /** PREFETCH cap during the identity soft-refresh window; dampens foreground Hover storms. */
        private const val MAX_RECURSIVE_PREFETCH_NODES_LIGHT = 32
        private const val MAX_TEXT_SEARCH_RESULTS = 48
        private const val ENABLE_INCREMENTAL_PAGE_CONTENT_UPDATE = true

        /**
         * On identity refresh keep the old map (dirty only) to avoid O(N) FindById after page_show.
         * While dirty, [getSemanticsNode] uses live clip for hits; then [warmSemanticsMapIfNeeded]
         * rebuilds via [adoptSemanticsNodesSnapshot] and syncs ExportTree Bind.
         * soft-keep first [syncExportTreePlaceholders] on the old map so hole Bind is not delayed to async warm.
         */
        private const val COMPOSE_A11Y_SOFT_IDENTITY_REFRESH_KEEP_MAP = true

        /** Duration (ms) to use lightweight PREFETCH after soft identity refresh. */
        private const val COMPOSE_A11Y_LIGHT_PREFETCH_WINDOW_MS = 800L

        // ---------------------------------------------------------------------------
        // Lazy / Focal space recovery: first index calculation, equidistant bandwidth, STICKY 0×0 grace window
        // ---------------------------------------------------------------------------
        /**
         * and [androidx.compose.foundation.lazy.layout.estimatedLazyScrollOffset] Consistent:
         * `firstVisibleItemIndex * 500 + firstVisibleItemScrollOffset`, recovered backward
         * from [ScrollAxisRange.value] as the leading index.
         */
        private const val COMPOSE_LAZY_ACCESSIBILITY_SCROLL_INDEX_QUANTUM = 500f

        /**
         * With [COMPOSE_A11Y_SCROLL_RECOVERY_TIE_EXTRA_DIST_SQ], the tie band is
         * minDist + minDist times fraction + extra. Keep fraction small. A wide band treats
         * the whole list as tied and lets sequence correction override the closer geometry.
         */
        private const val COMPOSE_A11Y_SCROLL_RECOVERY_TIE_SLACK_FRACTION_OF_MIN = 0.06f

        /** Extra distance squared (about sqrt(extra) pixels). Used when several Lazy rows
         * are almost equidistant and the reader slot needs correction. */
        private const val COMPOSE_A11Y_SCROLL_RECOVERY_TIE_EXTRA_DIST_SQ = 28_000f

        /**
         * After a LazyList or LazyGrid scroll, if the focused node's bounds become 0x0,
         * [createNodeInfo] may keep returning the last valid coordinates for this many
         * milliseconds. Inside the window ArkUI reuses the cache and does not run its
         * built-in restore. After the window, [findNearestVisibleAlternativeInTree] takes over.
         * 150ms covers the 48ms debounce plus checkForSemanticsChanges.
         */
        private const val STICKY_FOCUS_BOUNDS_GRACE_MS = A11Y_TIME_TINY_MS

        // ---------------------------------------------------------------------------
        // Other fixed parameters (weakly coupled with accessibility strategy)
        // ---------------------------------------------------------------------------
        private const val SCROLL_AMOUNT_DP = 50f
        /** SDK API 24 and above: Slider rangeInfo uses a path separate from text.
         * ELEMENT_INFO_CHANGE exists in the enum, but CMP does not send that event. */
        private const val COMPOSE_A11Y_SLIDER_RANGE_INFO_PATH_MIN_API = 24
        /** SDK API 23 and above: HideFromAccessibility keeps the historical focusable-only
         * behavior. Older versions can also set level and hitTest. */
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


