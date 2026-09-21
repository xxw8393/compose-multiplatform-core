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

import androidx.compose.ui.graphics.ImageDecodeTraceHook
import androidx.compose.ui.interop.OhosTrace
import org.jetbrains.skiko.currentNanoTime
import kotlin.concurrent.Volatile

/** Wires commonMain performance hooks to OHOS HiTrace (process-wide, idempotent). */
internal object OhosPerformanceTraceHooks {
    @Volatile
    private var installed = false

    private var lastKeyEventNs = 0L
    private const val KEY_EVENT_MIN_INTERVAL_NS = 200_000_000L // 5/s max

    fun installIfNeeded() {
        if (installed) return
        installed = true

        ScrollDragPerformanceHook.onDragStarted = OhosScrollTraceReporter::onDragStarted
        ScrollDragPerformanceHook.onDragStopped = OhosScrollTraceReporter::onDragStopped
        ScrollDeltaPerformanceHook.onScrollDelta = OhosScrollTraceReporter::onScrollDelta
        ScrollDeltaPerformanceHook.onNestedScroll = OhosScrollTraceReporter::onNestedScroll
        FlingPerformanceHook.onFlingStarted = OhosScrollTraceReporter::onFlingStarted
        FlingPerformanceHook.onFlingEnded = OhosScrollTraceReporter::onFlingEnded
        LazyListVisibleRangeTrace.onVisibleRangeChanged =
            OhosScrollTraceReporter::onLazyVisibleRangeChanged

        TransitionPerformanceHook.onTransitionStart = { label, from, to ->
            OhosTrace.traceSync("compose:transition:start") {
                OhosTrace.traceValue("compose:transition:label", label.hashCode().toLong())
                OhosTrace.traceValue("compose:transition:from_state", from.hashCode().toLong())
                OhosTrace.traceValue("compose:transition:to_state", to.hashCode().toLong())
            }
        }
        TransitionPerformanceHook.onTransitionEnd = { label, durationMs ->
            OhosTrace.tracePoint("compose:transition:end")
            OhosTrace.traceValue("compose:transition:duration_ms", durationMs)
            OhosTrace.traceValue("compose:transition:label", label.hashCode().toLong())
        }
        var lastTransitionFrameSampleNs = 0L
        TransitionPerformanceHook.onTransitionFrame = { label, playTimeMs ->
            val now = currentNanoTime()
            if (now - lastTransitionFrameSampleNs >= 100_000_000L) {
                lastTransitionFrameSampleNs = now
                OhosTrace.tracePoint("compose:transition:frame")
                OhosTrace.traceValue("compose:transition:play_time_ms", playTimeMs)
                OhosTrace.traceValue("compose:transition:label", label.hashCode().toLong())
            }
        }

        TextInputPerformanceHook.onKeyEvent = {
            val now = currentNanoTime()
            if (now - lastKeyEventNs >= KEY_EVENT_MIN_INTERVAL_NS) {
                lastKeyEventNs = now
                OhosTrace.tracePoint("compose:text_input:key_event")
            }
        }

        NavTransitionPerformanceHook.onNavTransitionStart = { from, to, isPop, label ->
            OhosTrace.traceSync("compose:nav:transition:start") {
                OhosTrace.traceValue("compose:nav:transition:from", from.hashCode().toLong())
                OhosTrace.traceValue("compose:nav:transition:to", to.hashCode().toLong())
                OhosTrace.traceValue("compose:nav:transition:is_pop", if (isPop) 1L else 0L)
                OhosTrace.traceValue("compose:nav:transition:label", label.hashCode().toLong())
            }
        }
        NavTransitionPerformanceHook.onNavTransitionEnd = { from, to, isPop, label ->
            OhosTrace.tracePoint("compose:nav:transition:end")
            OhosTrace.traceValue("compose:nav:transition:from", from.hashCode().toLong())
            OhosTrace.traceValue("compose:nav:transition:to", to.hashCode().toLong())
            OhosTrace.traceValue("compose:nav:transition:is_pop", if (isPop) 1L else 0L)
            OhosTrace.traceValue("compose:nav:transition:label", label.hashCode().toLong())
        }

        ImageDecodeTraceHook.onStage = { stage ->
            OhosTrace.tracePoint("compose:image:decode:$stage")
        }
    }
}
