/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.interop.arkc

import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.useContents
import platform.ArkUI.ArkUI_NativeModule.NODE_SCROLL_BY
import platform.ArkUI.ArkUI_NativeModule.NODE_SCROLL_EDGE
import platform.ArkUI.ArkUI_NativeModule.NODE_SCROLL_ENABLE_SCROLL_INTERACTION

/**
 * **C→A same-axis driver for an inner CAPI Scroll node (fusion-only).**
 *
 * CAPI mirror of the ArkTS-side `ArkUIView.driveInnerScroll` (the ETS `setNestedScrollDriver` /
 * `driveInnerScroll` pair). In C→A route-1 the **outer Compose LazyColumn owns the gesture+fling**
 * and, on every scroll frame, calls [drive] to scroll this inner CAPI list first, keeping the
 * remainder for itself (see `C2AOuterNestedScroll.kt` / `rememberC2AOuterNestedScrollConnection`).
 *
 * The inner node has `enableScrollInteraction(false)` set (via [disableInteraction]) so it neither
 * self-scrolls nor edge-damps under the finger — but the **scroll-controller API is unaffected**
 * (per `NODE_SCROLL_ENABLE_SCROLL_INTERACTION` docs), so [drive] still moves it via `NODE_SCROLL_BY`.
 * This is exactly the ArkTS `enableScrollInteraction(false)` + `scroller.scrollBy()` combination.
 *
 * **Bounds tracking** mirrors [CApiNestedScrollState]: the `NODE_SCROLL_OFFSET` getter is broken on
 * detached fusion nodes, so position is self-tracked in [currentY] (distance scrolled from top, vp,
 * positive). `viewHeight` / `maxScrollOffset` are probed once via getMeasuredSize after layout.
 *
 * **Sign convention** mirrors the confirmed-working ArkTS path:
 *   - Input `composeDyVp`: Compose `onPreScroll` available.y / density (negative = finger up =
 *     LazyColumn would scroll toward higher indices).
 *   - `arkDelta = -composeDyVp`: positive = inner scrolls toward bottom (currentY+), matching
 *     `NODE_SCROLL_BY.value[1].f32` and `CApiNestedScrollState`'s raw sign.
 *   - Returns the consumed amount back in Compose convention (negated) so the outer connection's
 *     `onPreScroll` reports `Offset(0, consumedVp * density)`.
 */
internal class C2ACApiDriver(
    private val handle: ArkUI_NodeHandle,
    private val density: Float,
) {
    // NODE_SCROLL_EDGE values: -1 = not at edge, 0 = TOP, 1 = BOTTOM.
    private val edgeTop = 0
    private val edgeBottom = 1

    private var currentY: Float = 0f
    private var viewHeight: Float = -1f
    private var maxScrollOffset: Float = -1f
    private var probed: Boolean = false

    /** Disable finger/mouse scroll on the inner; the controller API ([drive]) is unaffected. */
    fun disableInteraction() {
        KArkUINativeNodeAPI.setAttributeValue(handle, NODE_SCROLL_ENABLE_SCROLL_INTERACTION, 1) { v ->
            v[0].i32 = 0
        }
    }

    // Probe viewHeight + maxScrollOffset once (after layout has run). viewHeight = scroll node's own
    // measured size; contentHeight = first child's measured size; max = content - view. Mirrors the
    // first-FRAME_BEGIN probe in CApiNestedScrollState.
    private fun probeBoundsIfNeeded() {
        if (probed) return
        KArkUINativeNodeAPI.getMeasuredSize(handle).useContents {
            if (height > 0) viewHeight = height.toFloat() / density
        }
        if (viewHeight > 0f) {
            val firstChild = handle.getChildAt(0)
            if (firstChild != null) {
                KArkUINativeNodeAPI.getMeasuredSize(firstChild).useContents {
                    if (height > 0) {
                        val contentH = height.toFloat() / density
                        if (contentH > viewHeight) maxScrollOffset = contentH - viewHeight
                    }
                }
            }
            // viewHeight resolved → probe is meaningful even if content not yet measured; the edge
            // query below still guards the toward-bottom branch until maxScrollOffset is known.
            probed = true
        }
    }

    /** Scroll the inner by the outer's per-frame delta; returns the amount consumed (Compose vp). */
    fun drive(composeDyVp: Float): Float {
        if (composeDyVp == 0f) return 0f
        probeBoundsIfNeeded()

        val arkDelta = -composeDyVp
        val edge = KArkUINativeNodeAPI.getAttributeValue(handle, NODE_SCROLL_EDGE, -1) { v -> v[0].i32 }
        val isAtTop = edge == edgeTop
        val isAtBottom = edge == edgeBottom

        var canConsume = 0f
        if (arkDelta > 0f) {
            // toward bottom (currentY+): bound by room to bottom; edge is ground-truth.
            if (!isAtBottom) {
                canConsume = if (maxScrollOffset >= 0f) {
                    val room = kotlin.math.max(0f, maxScrollOffset - currentY)
                    kotlin.math.min(arkDelta, room)
                } else {
                    // maxScrollOffset not yet known → pass through; edge will catch BOTTOM next frames.
                    arkDelta
                }
            }
        } else { // arkDelta < 0f
            // toward top (currentY-): bound by -currentY; edge is ground-truth.
            if (!isAtTop) {
                canConsume = kotlin.math.max(arkDelta, -currentY)
            }
        }

        if (canConsume != 0f) {
            KArkUINativeNodeAPI.setAttributeValue(handle, NODE_SCROLL_BY, 2) { v ->
                v[0].f32 = 0f
                v[1].f32 = canConsume
            }
            currentY += canConsume
            if (maxScrollOffset >= 0f) {
                currentY = currentY.coerceIn(0f, maxScrollOffset)
            } else {
                currentY = currentY.coerceAtLeast(0f)
                // Backup auto-detect (getMeasuredSize on the child failed): when the inner first
                // reaches BOTTOM, currentY at that moment IS the max. Mirrors CApiNestedScrollState.
                val edgeAfter = KArkUINativeNodeAPI.getAttributeValue(handle, NODE_SCROLL_EDGE, -1) { v -> v[0].i32 }
                if (edgeAfter == edgeBottom) maxScrollOffset = currentY
            }
        }
        return -canConsume
    }
}
