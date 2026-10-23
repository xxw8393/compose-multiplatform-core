/*
 * Copyright 2026 Eazytec Co., Ltd.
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

package androidx.compose.ui.platform

import androidx.compose.ui.interop.OhosTrace
import org.jetbrains.skiko.currentNanoTime

/** IR011 SR002 scroll / fling HiTrace reporter (Skia engine). */
internal object OhosScrollTraceReporter {
    private const val SCROLL_DELTA_SAMPLE_NS = 300_000_000L

    private var lastScrollDeltaSampleNs = 0L
    private var nestedScrollLoggedThisGesture = false

    fun onDragStarted(orientationOrdinal: Int, x: Float, y: Float) {
        nestedScrollLoggedThisGesture = false
        OhosTrace.tracePoint("compose:scroll:drag_start")
        OhosTrace.traceValue("compose:scroll:drag_position_x", x.toLong())
        OhosTrace.traceValue("compose:scroll:drag_position_y", y.toLong())
        OhosTrace.traceValue("compose:scroll:drag_orientation", orientationOrdinal.toLong())
    }

    fun onDragStopped(velocityX: Float, velocityY: Float) {
        nestedScrollLoggedThisGesture = false
        OhosTrace.tracePoint("compose:scroll:drag_end")
        OhosTrace.traceValue("compose:scroll:drag_velocity_x", velocityX.toLong())
        OhosTrace.traceValue("compose:scroll:drag_velocity_y", velocityY.toLong())
        // LazyList image memory: release unlocked GPU textures after the drag settles.
        OhosSkiaMemoryTrim.trimGpuCachesAfterScrollSettle()
    }

    fun onScrollDelta(delta: Float, consumed: Float, sourceOrdinal: Int) {
        val now = currentNanoTime()
        if (now - lastScrollDeltaSampleNs < SCROLL_DELTA_SAMPLE_NS) return
        lastScrollDeltaSampleNs = now
        OhosTrace.tracePoint("compose:scroll:scroll_delta")
        OhosTrace.traceValue("compose:scroll:scroll_delta", delta.toLong())
        OhosTrace.traceValue("compose:scroll:scroll_delta_consumed", consumed.toLong())
        OhosTrace.traceValue("compose:scroll:scroll_delta_source", sourceOrdinal.toLong())
    }

    fun onNestedScroll(preConsumed: Float, selfConsumed: Float, postConsumed: Float) {
        if (nestedScrollLoggedThisGesture) return
        nestedScrollLoggedThisGesture = true
        OhosTrace.tracePoint("compose:scroll:nested_scroll")
        OhosTrace.traceValue("compose:scroll:nested_pre_consumed", preConsumed.toLong())
        OhosTrace.traceValue("compose:scroll:nested_self_consumed", selfConsumed.toLong())
        OhosTrace.traceValue("compose:scroll:nested_post_consumed", postConsumed.toLong())
    }

    fun onFlingStarted(initialVelocity: Float) {
        OhosTrace.tracePoint("compose:scroll:fling_begin")
        OhosTrace.traceValue("compose:scroll:fling_initial_velocity", initialVelocity.toLong())
    }

    fun onFlingEnded(leftVelocity: Float, cycleCount: Int) {
        OhosTrace.tracePoint("compose:scroll:fling_end")
        OhosTrace.traceValue("compose:scroll:fling_left_velocity", leftVelocity.toLong())
        OhosTrace.traceValue("compose:scroll:fling_cycle_count", cycleCount.toLong())
        // LazyList image memory: release unlocked GPU textures after the fling settles.
        OhosSkiaMemoryTrim.trimGpuCachesAfterScrollSettle()
    }

    fun onGestureBlockEntered(priorityOrd: Int, blockKindOrd: Int) = Unit

    fun onGestureBlockExited(priorityOrd: Int, blockKindOrd: Int) = Unit

    fun onLazyVisibleRangeChanged(firstIndex: Int, lastIndex: Int, firstOffset: Int) = Unit
}
