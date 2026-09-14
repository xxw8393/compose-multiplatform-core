/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.platform

import kotlin.concurrent.Volatile
import org.jetbrains.skiko.currentNanoTime

/**
 * Optional process-wide CPU timings for the split scene pipeline on Skiko hosts.
 *
 * The frame phase includes recomposition. The draw phase includes its trailing layout and snapshot
 * work; these are not separate GPU timings. Recording is disabled outside a trace.
 */
internal object FrameComposePhaseMetrics {

    private val lock = makeSynchronizedObject(null)
    private var refCount = 0

    @Volatile
    var enabled: Boolean = false
        private set

    /**
     * Call when starting a screen trace (or equivalent) that should record compose-phase splits.
     * Ref-counted so overlapping traces keep recording until the last [release].
     */
    fun acquire() {
        synchronized(lock) {
            refCount++
            enabled = true
        }
    }

    fun release() {
        synchronized(lock) {
            refCount = (refCount - 1).coerceAtLeast(0)
            enabled = refCount > 0
        }
    }

    private class Bucket {
        var sampleCount = 0L
        var sumSendFrameNs = 0L
        var sumMeasureLayout1Ns = 0L
        var sumDrawNs = 0L
        var lastSendFrameNs = -1L
        var lastMeasureLayout1Ns = -1L
        var lastDrawNs = -1L
    }

    private val bucket = Bucket()

    private const val MAX_SAMPLES = 50_000L

    fun recordSplitSceneFrame(
        runFrame: () -> Unit,
        runMeasureAndLayout: () -> Unit,
        runDraw: () -> Unit,
    ) {
        if (!enabled) {
            runFrame()
            runMeasureAndLayout()
            runDraw()
            return
        }
        var start = currentNanoTime()
        runFrame()
        val frameNs = currentNanoTime() - start
        start = currentNanoTime()
        runMeasureAndLayout()
        val measureAndLayoutNs = currentNanoTime() - start
        start = currentNanoTime()
        runDraw()
        val drawNs = currentNanoTime() - start

        synchronized(lock) {
            if (bucket.sampleCount >= MAX_SAMPLES) return
            bucket.sampleCount++
            bucket.sumSendFrameNs += frameNs
            bucket.sumMeasureLayout1Ns += measureAndLayoutNs
            bucket.sumDrawNs += drawNs
            bucket.lastSendFrameNs = frameNs
            bucket.lastMeasureLayout1Ns = measureAndLayoutNs
            bucket.lastDrawNs = drawNs
        }
    }

    fun capture(): FrameComposePhaseSnapshot = synchronized(lock) { bucket.toSnapshot() }

    fun diagnosticsSnapshot(baseline: FrameComposePhaseSnapshot? = null): Map<String, String> {
        val current = capture()
        val view = if (baseline == null) current else current.minus(baseline)
        return buildMap {
            put(
                "frame_pipe_compose_note",
                "split_scene_cpu;global_only;send_frame_includes_recompose;" +
                    "measure_layout_1_may_be_skipped;draw_includes_trailing_layout_and_snapshots",
            )
            put("frame_pipe_compose_samples", view.sampleCount.toString())
            if (view.sampleCount <= 0L) return@buildMap
            val n = view.sampleCount
            put("frame_pipe_compose_avg_send_frame_us", avgUs(view.sumSendFrameNs, n))
            put("frame_pipe_compose_avg_measure_layout_1_us", avgUs(view.sumMeasureLayout1Ns, n))
            put("frame_pipe_compose_avg_draw_us", avgUs(view.sumDrawNs, n))
            if (view.lastSendFrameNs >= 0L) {
                put(
                    "frame_pipe_compose_last_send_frame_us",
                    (view.lastSendFrameNs / 1000L).toString(),
                )
                put(
                    "frame_pipe_compose_last_measure_layout_1_us",
                    (view.lastMeasureLayout1Ns / 1000L).toString(),
                )
                put("frame_pipe_compose_last_draw_us", (view.lastDrawNs / 1000L).toString())
            }
        }
    }

    private fun avgUs(sumNs: Long, count: Long): String = ((sumNs / 1000L) / count).toString()

    private fun Bucket.toSnapshot(): FrameComposePhaseSnapshot =
        FrameComposePhaseSnapshot(
            sampleCount = sampleCount,
            sumSendFrameNs = sumSendFrameNs,
            sumMeasureLayout1Ns = sumMeasureLayout1Ns,
            sumDrawNs = sumDrawNs,
            lastSendFrameNs = lastSendFrameNs,
            lastMeasureLayout1Ns = lastMeasureLayout1Ns,
            lastDrawNs = lastDrawNs,
        )
}

internal data class FrameComposePhaseSnapshot(
    val sampleCount: Long = 0L,
    val sumSendFrameNs: Long = 0L,
    val sumMeasureLayout1Ns: Long = 0L,
    val sumDrawNs: Long = 0L,
    val lastSendFrameNs: Long = -1L,
    val lastMeasureLayout1Ns: Long = -1L,
    val lastDrawNs: Long = -1L,
) {
    fun minus(base: FrameComposePhaseSnapshot): FrameComposePhaseSnapshot =
        FrameComposePhaseSnapshot(
            sampleCount = (sampleCount - base.sampleCount).coerceAtLeast(0L),
            sumSendFrameNs = (sumSendFrameNs - base.sumSendFrameNs).coerceAtLeast(0L),
            sumMeasureLayout1Ns =
                (sumMeasureLayout1Ns - base.sumMeasureLayout1Ns).coerceAtLeast(0L),
            sumDrawNs = (sumDrawNs - base.sumDrawNs).coerceAtLeast(0L),
            lastSendFrameNs = lastSendFrameNs,
            lastMeasureLayout1Ns = lastMeasureLayout1Ns,
            lastDrawNs = lastDrawNs,
        )
}
