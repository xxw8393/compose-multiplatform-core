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

import org.jetbrains.skiko.currentNanoTime
import kotlin.concurrent.Volatile

/**
 * Optional CPU timings for Compose scene rendering phases.
 *
 * Enable only while a trace/session needs it (see [acquire] / [release]); default off to avoid
 * per-frame overhead.
 */
internal object FrameComposePhaseMetrics {

    private val lock = makeSynchronizedObject()
    private var refCount = 0

    @Volatile
    var enabled: Boolean = false
        private set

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
        var sumEffectsNs = 0L
        var sumRecomposerTasksNs = 0L
        var sumSendFrameNs = 0L
        var sumMeasureLayout1Ns = 0L
        var sumPostMl1Ns = 0L
        var sumSnapshotApply1Ns = 0L
        var sumMeasureLayout2Ns = 0L
        var sumSnapshotApply2Ns = 0L
        var sumInvalidationOnDrawNs = 0L
        var sumDrawNs = 0L
        var lastEffectsNs = -1L
        var lastRecomposerTasksNs = -1L
        var lastSendFrameNs = -1L
        var lastMeasureLayout1Ns = -1L
        var lastPostMl1Ns = -1L
        var lastSnapshotApply1Ns = -1L
        var lastMeasureLayout2Ns = -1L
        var lastSnapshotApply2Ns = -1L
        var lastInvalidationOnDrawNs = -1L
        var lastDrawNs = -1L
    }

    private val bucket = Bucket()
    private const val MAX_SAMPLES = 50_000L

    /** Records the split frame/measure/draw pipeline used by Compose 1.12 scene hosts. */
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

    fun recordRenderFrame(
        runEffects: () -> Unit,
        runRecomposerTasks: () -> Unit,
        runSendFrame: () -> Unit,
        runMeasureLayout1: () -> Unit,
        runPostMl1: () -> Unit,
        runSnapshotApply1: () -> Unit,
        runMeasureLayout2: () -> Unit,
        runSnapshotApply2: () -> Unit,
        runInvalidationOnDraw: () -> Unit,
        runDraw: () -> Unit,
    ) {
        if (!enabled) {
            runEffects()
            runRecomposerTasks()
            runSendFrame()
            runMeasureLayout1()
            runPostMl1()
            runSnapshotApply1()
            runMeasureLayout2()
            runSnapshotApply2()
            runInvalidationOnDraw()
            runDraw()
            return
        }
        var t = currentNanoTime()
        runEffects()
        val d0 = currentNanoTime() - t
        t = currentNanoTime()
        runRecomposerTasks()
        val d1 = currentNanoTime() - t
        t = currentNanoTime()
        runSendFrame()
        val d2 = currentNanoTime() - t
        t = currentNanoTime()
        runMeasureLayout1()
        val d3 = currentNanoTime() - t
        t = currentNanoTime()
        runPostMl1()
        val d4 = currentNanoTime() - t
        t = currentNanoTime()
        runSnapshotApply1()
        val d5 = currentNanoTime() - t
        t = currentNanoTime()
        runMeasureLayout2()
        val d6 = currentNanoTime() - t
        t = currentNanoTime()
        runSnapshotApply2()
        val d7 = currentNanoTime() - t
        t = currentNanoTime()
        runInvalidationOnDraw()
        val d8 = currentNanoTime() - t
        t = currentNanoTime()
        runDraw()
        val d9 = currentNanoTime() - t

        synchronized(lock) {
            if (bucket.sampleCount >= MAX_SAMPLES) return
            bucket.sampleCount++
            bucket.sumEffectsNs += d0
            bucket.sumRecomposerTasksNs += d1
            bucket.sumSendFrameNs += d2
            bucket.sumMeasureLayout1Ns += d3
            bucket.sumPostMl1Ns += d4
            bucket.sumSnapshotApply1Ns += d5
            bucket.sumMeasureLayout2Ns += d6
            bucket.sumSnapshotApply2Ns += d7
            bucket.sumInvalidationOnDrawNs += d8
            bucket.sumDrawNs += d9
            bucket.lastEffectsNs = d0
            bucket.lastRecomposerTasksNs = d1
            bucket.lastSendFrameNs = d2
            bucket.lastMeasureLayout1Ns = d3
            bucket.lastPostMl1Ns = d4
            bucket.lastSnapshotApply1Ns = d5
            bucket.lastMeasureLayout2Ns = d6
            bucket.lastSnapshotApply2Ns = d7
            bucket.lastInvalidationOnDrawNs = d8
            bucket.lastDrawNs = d9
        }
    }

    fun capture(): FrameComposePhaseSnapshot = synchronized(lock) { bucket.toSnapshot() }

    fun diagnosticsSnapshot(baseline: FrameComposePhaseSnapshot? = null): Map<String, String> {
        val current = capture()
        val view = if (baseline == null) current else current.minus(baseline)
        return buildMap {
            put(
                "frame_pipe_compose_note",
                "v1_12_split_scene_render;global_only;send_frame_includes_recompose",
            )
            put("frame_pipe_compose_samples", view.sampleCount.toString())
            if (view.sampleCount <= 0L) return@buildMap
            val n = view.sampleCount
            put("frame_pipe_compose_avg_effects_us", avgUs(view.sumEffectsNs, n))
            put("frame_pipe_compose_avg_recomposer_tasks_us", avgUs(view.sumRecomposerTasksNs, n))
            put("frame_pipe_compose_avg_send_frame_us", avgUs(view.sumSendFrameNs, n))
            put("frame_pipe_compose_avg_measure_layout_1_us", avgUs(view.sumMeasureLayout1Ns, n))
            put("frame_pipe_compose_avg_post_ml1_us", avgUs(view.sumPostMl1Ns, n))
            put("frame_pipe_compose_avg_snapshot_apply_1_us", avgUs(view.sumSnapshotApply1Ns, n))
            put("frame_pipe_compose_avg_measure_layout_2_us", avgUs(view.sumMeasureLayout2Ns, n))
            put("frame_pipe_compose_avg_snapshot_apply_2_us", avgUs(view.sumSnapshotApply2Ns, n))
            put("frame_pipe_compose_avg_invalidation_on_draw_us", avgUs(view.sumInvalidationOnDrawNs, n))
            put("frame_pipe_compose_avg_draw_us", avgUs(view.sumDrawNs, n))
            if (view.lastEffectsNs >= 0L) {
                put("frame_pipe_compose_last_effects_us", (view.lastEffectsNs / 1000L).toString())
                put("frame_pipe_compose_last_recomposer_tasks_us", (view.lastRecomposerTasksNs / 1000L).toString())
                put("frame_pipe_compose_last_send_frame_us", (view.lastSendFrameNs / 1000L).toString())
                put("frame_pipe_compose_last_measure_layout_1_us", (view.lastMeasureLayout1Ns / 1000L).toString())
                put("frame_pipe_compose_last_post_ml1_us", (view.lastPostMl1Ns / 1000L).toString())
                put("frame_pipe_compose_last_snapshot_apply_1_us", (view.lastSnapshotApply1Ns / 1000L).toString())
                put("frame_pipe_compose_last_measure_layout_2_us", (view.lastMeasureLayout2Ns / 1000L).toString())
                put("frame_pipe_compose_last_snapshot_apply_2_us", (view.lastSnapshotApply2Ns / 1000L).toString())
                put("frame_pipe_compose_last_invalidation_on_draw_us", (view.lastInvalidationOnDrawNs / 1000L).toString())
                put("frame_pipe_compose_last_draw_us", (view.lastDrawNs / 1000L).toString())
            }
        }
    }

    private fun avgUs(sumNs: Long, count: Long): String =
        ((sumNs / 1000L) / count).toString()

    private fun Bucket.toSnapshot(): FrameComposePhaseSnapshot = FrameComposePhaseSnapshot(
        sampleCount = sampleCount,
        sumEffectsNs = sumEffectsNs,
        sumRecomposerTasksNs = sumRecomposerTasksNs,
        sumSendFrameNs = sumSendFrameNs,
        sumMeasureLayout1Ns = sumMeasureLayout1Ns,
        sumPostMl1Ns = sumPostMl1Ns,
        sumSnapshotApply1Ns = sumSnapshotApply1Ns,
        sumMeasureLayout2Ns = sumMeasureLayout2Ns,
        sumSnapshotApply2Ns = sumSnapshotApply2Ns,
        sumInvalidationOnDrawNs = sumInvalidationOnDrawNs,
        sumDrawNs = sumDrawNs,
        lastEffectsNs = lastEffectsNs,
        lastRecomposerTasksNs = lastRecomposerTasksNs,
        lastSendFrameNs = lastSendFrameNs,
        lastMeasureLayout1Ns = lastMeasureLayout1Ns,
        lastPostMl1Ns = lastPostMl1Ns,
        lastSnapshotApply1Ns = lastSnapshotApply1Ns,
        lastMeasureLayout2Ns = lastMeasureLayout2Ns,
        lastSnapshotApply2Ns = lastSnapshotApply2Ns,
        lastInvalidationOnDrawNs = lastInvalidationOnDrawNs,
        lastDrawNs = lastDrawNs,
    )
}

internal data class FrameComposePhaseSnapshot(
    val sampleCount: Long = 0L,
    val sumEffectsNs: Long = 0L,
    val sumRecomposerTasksNs: Long = 0L,
    val sumSendFrameNs: Long = 0L,
    val sumMeasureLayout1Ns: Long = 0L,
    val sumPostMl1Ns: Long = 0L,
    val sumSnapshotApply1Ns: Long = 0L,
    val sumMeasureLayout2Ns: Long = 0L,
    val sumSnapshotApply2Ns: Long = 0L,
    val sumInvalidationOnDrawNs: Long = 0L,
    val sumDrawNs: Long = 0L,
    val lastEffectsNs: Long = -1L,
    val lastRecomposerTasksNs: Long = -1L,
    val lastSendFrameNs: Long = -1L,
    val lastMeasureLayout1Ns: Long = -1L,
    val lastPostMl1Ns: Long = -1L,
    val lastSnapshotApply1Ns: Long = -1L,
    val lastMeasureLayout2Ns: Long = -1L,
    val lastSnapshotApply2Ns: Long = -1L,
    val lastInvalidationOnDrawNs: Long = -1L,
    val lastDrawNs: Long = -1L,
) {
    fun minus(base: FrameComposePhaseSnapshot): FrameComposePhaseSnapshot = FrameComposePhaseSnapshot(
        sampleCount = (sampleCount - base.sampleCount).coerceAtLeast(0L),
        sumEffectsNs = (sumEffectsNs - base.sumEffectsNs).coerceAtLeast(0L),
        sumRecomposerTasksNs = (sumRecomposerTasksNs - base.sumRecomposerTasksNs).coerceAtLeast(0L),
        sumSendFrameNs = (sumSendFrameNs - base.sumSendFrameNs).coerceAtLeast(0L),
        sumMeasureLayout1Ns = (sumMeasureLayout1Ns - base.sumMeasureLayout1Ns).coerceAtLeast(0L),
        sumPostMl1Ns = (sumPostMl1Ns - base.sumPostMl1Ns).coerceAtLeast(0L),
        sumSnapshotApply1Ns = (sumSnapshotApply1Ns - base.sumSnapshotApply1Ns).coerceAtLeast(0L),
        sumMeasureLayout2Ns = (sumMeasureLayout2Ns - base.sumMeasureLayout2Ns).coerceAtLeast(0L),
        sumSnapshotApply2Ns = (sumSnapshotApply2Ns - base.sumSnapshotApply2Ns).coerceAtLeast(0L),
        sumInvalidationOnDrawNs = (sumInvalidationOnDrawNs - base.sumInvalidationOnDrawNs).coerceAtLeast(0L),
        sumDrawNs = (sumDrawNs - base.sumDrawNs).coerceAtLeast(0L),
        lastEffectsNs = lastEffectsNs,
        lastRecomposerTasksNs = lastRecomposerTasksNs,
        lastSendFrameNs = lastSendFrameNs,
        lastMeasureLayout1Ns = lastMeasureLayout1Ns,
        lastPostMl1Ns = lastPostMl1Ns,
        lastSnapshotApply1Ns = lastSnapshotApply1Ns,
        lastMeasureLayout2Ns = lastMeasureLayout2Ns,
        lastSnapshotApply2Ns = lastSnapshotApply2Ns,
        lastInvalidationOnDrawNs = lastInvalidationOnDrawNs,
        lastDrawNs = lastDrawNs,
    )
}
