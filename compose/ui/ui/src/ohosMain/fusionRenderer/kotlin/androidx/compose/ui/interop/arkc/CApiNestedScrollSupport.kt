/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.interop.arkc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.pointed
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.useContents
import platform.ArkUI.ArkUI_NativeModule.NODE_SCROLL_EDGE
import platform.ArkUI.ArkUI_NativeModule.NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN
import platform.ArkUI.ArkUI_NativeModule.NODE_SCROLL_EVENT_ON_WILL_SCROLL
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetEventType
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetNodeComponentEvent
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetTargetId
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetUserData

/**
 * Fusion-renderer-only nested-scroll bridge for embedded CAPI scrollables.
 *
 * **Algorithm — intercept-and-redirect, mirrors ArkTS path's `handleNestedScroll`**:
 *
 * On every `NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN` we:
 *   1. Read the raw per-frame offset ArkUI is about to scroll (un-clamped, in vp)
 *   2. Clamp it to inner's available room (canConsume = min/max within content bounds)
 *   3. Override `data[0].f32 = canConsume` so ArkUI scrolls only what inner can actually absorb
 *      (this is the CAPI equivalent of ArkTS's `return { offsetRemain: canConsume }`)
 *   4. Dispatch the leftover (raw − canConsume) as `dispatchPostScroll(... UserInput)` so the
 *      outer Compose `LazyColumn` (or any other Compose nested-scroll parent) takes over
 *
 * Note: `data[0]` override is honored by ArkUI on detached fusion-renderer
 * Scroll handles — subsequent `WILL_SCROLL.dy` equals the value written.
 *
 * **Position tracking**: NODE_SCROLL_OFFSET attribute returns 0 on detached nodes (broken),
 * so we self-track `currentY` by accumulating `WILL_SCROLL.dy` (= the actual scroll amount
 * ArkUI applied = our overridden canConsume). `currentY` represents "distance scrolled from
 * top" (positive, in vp). Initial value 0 is correct because newly created Scroll nodes
 * always start at the top.
 *
 * **Sign convention** (matches ArkTS `Scroller`):
 *   - CAPI `FRAME_BEGIN.data[0]` and `WILL_SCROLL.data[1]`: positive = inner scrolls toward
 *     bottom (currentY+), negative = inner scrolls toward top (currentY-). Observed behavior:
 *     finger-up gesture → raw positive; finger-down → raw negative.
 *   - Compose `dispatchPostScroll` `available.y`: opposite of CAPI raw (negative = LazyColumn
 *     scrolls forward toward higher indices). Same `-vp2px(...)` negation as ArkTS path uses
 *     when bridging via NAPI.
 *
 * **Viewport / content-bound discovery**:
 *   - `viewHeight` is queried via `getMeasuredSize(handle)` on the first FRAME_BEGIN (after
 *     layout has run). Stable for the rest of the lifecycle.
 *   - `maxScrollOffset` (= contentHeight − viewHeight) is auto-detected by watching for
 *     `NODE_SCROLL_EDGE == BOTTOM` after a scroll: the inner's `currentY` at that moment IS
 *     the max. Mirrors ArkTS's `scroller.isAtEnd()` auto-detect path. Until first BOTTOM
 *     hit, the raw > 0 branch (toward bottom) passes-through (no override) — so the very
 *     first toward-bottom drag doesn't get partitioned, but every drag after that does.
 *   - The raw < 0 branch (toward top) doesn't need maxScrollOffset — it clamps against
 *     `currentY` directly — so reverse-direction nested scroll is precise from frame 1.
 *
 * **Why the previous double-track (pointer observer + PostFling) was replaced**: the
 * intercept-and-redirect approach precisely partitions every frame for both drag and fling
 * (FRAME_BEGIN fires in both phases on detached). The outer `LazyColumn` rides ArkUI's
 * fling-decay curve frame-by-frame instead of relying on a one-shot velocity hand-off, so
 * fling-overshoot inertia matches the ArkTS path exactly.
 */

// Unique target ID for nested-scroll event registration. Must not collide with IDs used by
// other registerNodeEvent callers on the same handle. 0xCA14 is reserved for CAPI nested scroll.
private const val CApiNestedScrollTargetId = 0xCA14
// NODE_SCROLL_EDGE values: -1 = not at edge, 0 = TOP, 1 = BOTTOM.
private const val EDGE_TOP = 0
private const val EDGE_BOTTOM = 1

internal class CApiNestedScrollState(
    val dispatcher: NestedScrollDispatcher,
    val density: Float,
    val handle: ArkUI_NodeHandle,
) {
    // Armed by FRAME_BEGIN, consumed by the next WILL_SCROLL. Guards against programmatic-scroll
    // WILL_SCROLL firing without a preceding FRAME_BEGIN (per doc: FRAME_BEGIN is suppressed
    // when controller API drives the scroll, but WILL_SCROLL is not).
    var armed: Boolean = false
    // Cached for WILL_SCROLL: the raw FRAME_BEGIN value we want to bridge to outer if inner
    // can't fully absorb. Compared against ArkUI's actual clamped dy in WILL_SCROLL.
    var pendingRawVp: Float = 0f
    // Accumulated by WILL_SCROLL.dy = actual inner scroll. Starts at 0 (newly created scroll).
    var currentY: Float = 0f
    // Probed via getMeasuredSize on first FRAME_BEGIN. -1 until then.
    var viewHeight: Float = -1f
    // Probed via getMeasuredSize on first child. -1 until then.
    var maxScrollOffset: Float = -1f
}

private val cApiNestedScrollEventReceiver = staticCFunction { event: ArkUINodeEvent ->
    if (event == null) return@staticCFunction
    if (OH_ArkUI_NodeEvent_GetTargetId(event) != CApiNestedScrollTargetId) return@staticCFunction
    val userData = OH_ArkUI_NodeEvent_GetUserData(event) ?: return@staticCFunction
    val st = userData.asStableRef<CApiNestedScrollState>().get()
    val ce = OH_ArkUI_NodeEvent_GetNodeComponentEvent(event) ?: return@staticCFunction

    when (OH_ArkUI_NodeEvent_GetEventType(event)) {
        NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN -> {
            val raw = ce.pointed.data[0].f32

            // Probe viewHeight + maxScrollOffset on first FRAME_BEGIN — by now layout has run.
            // viewHeight = scroll node's own measured size (the visible area).
            // contentHeight = first child's measured size (the full scrollable column).
            // maxScrollOffset = contentHeight - viewHeight, learned from frame 1 so that the
            // very first toward-bottom drag can be partitioned without waiting for BOTTOM edge.
            if (st.viewHeight < 0f) {
                KArkUINativeNodeAPI.getMeasuredSize(st.handle).useContents {
                    if (height > 0) st.viewHeight = height.toFloat() / st.density
                }
                val firstChild = st.handle.getChildAt(0)
                if (firstChild != null && st.viewHeight > 0f) {
                    KArkUINativeNodeAPI.getMeasuredSize(firstChild).useContents {
                        if (height > 0) {
                            val contentH = height.toFloat() / st.density
                            if (contentH > st.viewHeight) {
                                st.maxScrollOffset = contentH - st.viewHeight
                            }
                        }
                    }
                }
            }

            // Compute canConsume (clamp raw to inner's available room).
            //   raw > 0  → scroll toward bottom (currentY+): bound by maxScrollOffset - currentY
            //   raw < 0  → scroll toward top    (currentY-): bound by -currentY
            // Edge ground-truth: query NODE_SCROLL_EDGE first. If inner is pinned at the edge
            // matching our scroll direction, force canConsume = 0 regardless of currentY (which
            // may have drifted due to bounce / numeric accumulation). This prevents the subtle
            // bug where currentY-based math says "still room" but ArkUI's reality says "no
            // room", causing inner to silently absorb the full raw and outer to get nothing.
            val edge = KArkUINativeNodeAPI.getAttributeValue(st.handle, NODE_SCROLL_EDGE, -1) { v ->
                v[0].i32
            }
            val isAtTop = edge == EDGE_TOP
            val isAtBottom = edge == EDGE_BOTTOM

            var canConsume = raw
            if (raw > 0f) {
                if (isAtBottom) {
                    canConsume = 0f
                } else if (st.maxScrollOffset >= 0f) {
                    val roomToBottom = kotlin.math.max(0f, st.maxScrollOffset - st.currentY)
                    canConsume = kotlin.math.min(raw, roomToBottom)
                }
                // else passthrough until maxScrollOffset known + edge will catch BOTTOM
            } else if (raw < 0f) {
                if (isAtTop) {
                    canConsume = 0f
                } else {
                    canConsume = kotlin.math.max(raw, -st.currentY)
                }
            }

            // Override what ArkUI actually scrolls (CAPI equivalent of `offsetRemain`).
            ce.pointed.data[0].f32 = canConsume

            // Defer the outer-dispatch to WILL_SCROLL so we use ArkUI's ACTUAL dy (which may
            // differ from canConsume due to bounce / internal clamp at edge), not our
            // intended value. Also avoids double-counting if ArkUI re-clamps below canConsume.
            st.pendingRawVp = raw
            st.armed = true
        }
        NODE_SCROLL_EVENT_ON_WILL_SCROLL -> {
            if (!st.armed) return@staticCFunction
            st.armed = false

            // dy is what ArkUI ACTUALLY applies (could differ from our canConsume if ArkUI
            // re-clamped further at edge). Use it as the source of truth.
            val dy = ce.pointed.data[1].f32

            // Forward true unconsumed (raw - actual) to outer. CAPI raw sign is opposite of
            // Compose available.y (Compose: negative = LazyColumn scrolls forward), so negate.
            val unconsumed = st.pendingRawVp - dy
            if (kotlin.math.abs(unconsumed) > 0.5f) {
                val consumedPx = -dy * st.density
                val unconsumedPx = -unconsumed * st.density
                st.dispatcher.dispatchPostScroll(
                    consumed = Offset(0f, consumedPx),
                    available = Offset(0f, unconsumedPx),
                    source = NestedScrollSource.UserInput
                )
            }

            // Track inner's true position. Clamp to valid range to defend against bounce /
            // numeric drift — inner's logical position never goes outside [0, max].
            st.currentY += dy
            if (st.maxScrollOffset >= 0f) {
                st.currentY = st.currentY.coerceIn(0f, st.maxScrollOffset)
            } else {
                st.currentY = st.currentY.coerceAtLeast(0f)
            }

            // Backup auto-detect (in case getMeasuredSize on first child failed): when inner
            // first hits BOTTOM, currentY at that moment IS the max.
            if (st.maxScrollOffset < 0f) {
                val edge = KArkUINativeNodeAPI.getAttributeValue(st.handle, NODE_SCROLL_EDGE, -1) { v ->
                    v[0].i32
                }
                if (edge == EDGE_BOTTOM) {
                    st.maxScrollOffset = st.currentY
                }
            }
        }
    }
}

internal class CApiNestedScrollInstall internal constructor(
    private val handle: ArkUI_NodeHandle,
    private val ref: StableRef<CApiNestedScrollState>,
) {
    fun dispose() {
        KArkUINativeNodeAPI.unregisterNodeEvent(handle, NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN)
        KArkUINativeNodeAPI.unregisterNodeEvent(handle, NODE_SCROLL_EVENT_ON_WILL_SCROLL)
        KArkUINativeNodeAPI.removeNodeEventReceiver(handle, cApiNestedScrollEventReceiver)
        ref.dispose()
    }
}

internal fun installCApiNestedScroll(
    handle: ArkUI_NodeHandle,
    dispatcher: NestedScrollDispatcher,
    density: Float,
): CApiNestedScrollInstall {
    val state = CApiNestedScrollState(dispatcher, density, handle)
    val ref = StableRef.create(state)
    // Defensive: re-add (existing handle may already have this receiver from a stale install).
    KArkUINativeNodeAPI.removeNodeEventReceiver(handle, cApiNestedScrollEventReceiver)
    KArkUINativeNodeAPI.addNodeEventReceiver(handle, cApiNestedScrollEventReceiver)
    KArkUINativeNodeAPI.registerNodeEvent(
        handle, NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN, CApiNestedScrollTargetId, ref.asCPointer()
    )
    KArkUINativeNodeAPI.registerNodeEvent(
        handle, NODE_SCROLL_EVENT_ON_WILL_SCROLL, CApiNestedScrollTargetId, ref.asCPointer()
    )
    return CApiNestedScrollInstall(handle, ref)
}
