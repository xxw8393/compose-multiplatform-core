/*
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

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized

sealed interface FramePipelineScope {
    data object Global : FramePipelineScope
    data class Controller(val controllerId: String) : FramePipelineScope
}

internal data class FramePipelineSnapshot(
    val eglSampleCount: Long = 0L,
    val eglSumDispatchNs: Long = 0L,
    val eglSumPrepareNs: Long = 0L,
    val eglSumRecordNs: Long = 0L,
    val eglSumFlushNs: Long = 0L,
    val eglDispatchIncluded: Long = 0L,
    val fusionSampleCount: Long = 0L,
    val fusionSumRecordNs: Long = 0L,
    val lastControllerId: String = "",
    val lastEglDispatchNs: Long = -1L,
    val lastEglPrepareNs: Long = -1L,
    val lastEglRecordNs: Long = -1L,
    val lastEglFlushNs: Long = -1L,
    val lastFusionRecordNs: Long = -1L,
) {
    fun minus(base: FramePipelineSnapshot): FramePipelineSnapshot = FramePipelineSnapshot(
        eglSampleCount = (eglSampleCount - base.eglSampleCount).coerceAtLeast(0L),
        eglSumDispatchNs = (eglSumDispatchNs - base.eglSumDispatchNs).coerceAtLeast(0L),
        eglSumPrepareNs = (eglSumPrepareNs - base.eglSumPrepareNs).coerceAtLeast(0L),
        eglSumRecordNs = (eglSumRecordNs - base.eglSumRecordNs).coerceAtLeast(0L),
        eglSumFlushNs = (eglSumFlushNs - base.eglSumFlushNs).coerceAtLeast(0L),
        eglDispatchIncluded = (eglDispatchIncluded - base.eglDispatchIncluded).coerceAtLeast(0L),
        fusionSampleCount = (fusionSampleCount - base.fusionSampleCount).coerceAtLeast(0L),
        fusionSumRecordNs = (fusionSumRecordNs - base.fusionSumRecordNs).coerceAtLeast(0L),
        lastControllerId = lastControllerId,
        lastEglDispatchNs = lastEglDispatchNs,
        lastEglPrepareNs = lastEglPrepareNs,
        lastEglRecordNs = lastEglRecordNs,
        lastEglFlushNs = lastEglFlushNs,
        lastFusionRecordNs = lastFusionRecordNs,
    )
}

/**
 * Rolling CPU-side frame pipeline timings (v1 approximation).
 *
 * **Skia / EGL self-render**: [recordEglFrame] — `dispatch` ≈ VSync timestamp → start of work in
 * [androidx.compose.ui.arkui.BasicArkUIViewController.onFrameInner] (scheduling + Choreographer delay;
 * meaningful mainly when [onFrameInner] runs asynchronously); `eglPrepare` = [prepareDraw];
 * `composeRecord` = [onDraw] / scene render CPU; `surfaceFlush` = [finishDraw] (swap / flush — **not** GPU
 * completion time).
 *
 * **Fusion renderer**: [recordFusionRecordOnly] — only `composeRecord` (draw pipeline); no EGL prepare/flush
 * on this path.
 *
 * Values are merged into [FrameMetricsSnapshot.diagnostics] for upload via [FrameMetricsUploadPayload].
 */
internal object FramePipelineMetrics {

    private class Bucket {
        var eglSampleCount = 0L
        var eglSumDispatchNs = 0L
        var eglSumPrepareNs = 0L
        var eglSumRecordNs = 0L
        var eglSumFlushNs = 0L
        var eglDispatchIncluded = 0L
        var fusionSampleCount = 0L
        var fusionSumRecordNs = 0L
        var lastControllerId: String = ""
        var lastEglDispatchNs = -1L
        var lastEglPrepareNs = -1L
        var lastEglRecordNs = -1L
        var lastEglFlushNs = -1L
        var lastFusionRecordNs = -1L
    }

    private val lock = platformLockObject()
    private val buckets = LinkedHashMap<String, Bucket>()

    private const val GLOBAL_KEY = "__global__"

    private const val MAX_SAMPLES = 50_000L

    /**
     * @param dispatchNs VSync timestamp → start of [onFrameInner] body, if in a trusted range; otherwise pass -1.
     */
    fun recordEglFrame(
        controllerId: String,
        dispatchNs: Long,
        eglPrepareNs: Long,
        composeRecordNs: Long,
        surfaceFlushNs: Long,
    ) {
        synchronized(lock) {
            recordEglFrameToBucket(resolveBucket(GLOBAL_KEY), controllerId, dispatchNs, eglPrepareNs, composeRecordNs, surfaceFlushNs)
            if (controllerId.isNotBlank()) {
                recordEglFrameToBucket(
                    resolveBucket(controllerId),
                    controllerId,
                    dispatchNs,
                    eglPrepareNs,
                    composeRecordNs,
                    surfaceFlushNs,
                )
            }
        }
    }

    fun recordFusionRecordOnly(controllerId: String, composeRecordNs: Long) {
        synchronized(lock) {
            recordFusionToBucket(resolveBucket(GLOBAL_KEY), controllerId, composeRecordNs)
            if (controllerId.isNotBlank()) {
                recordFusionToBucket(resolveBucket(controllerId), controllerId, composeRecordNs)
            }
        }
    }

    fun capture(scope: FramePipelineScope): FramePipelineSnapshot = synchronized(lock) {
        val bucket = bucketForScope(scope) ?: return@synchronized FramePipelineSnapshot()
        bucket.toSnapshot()
    }

    fun diagnosticsSnapshot(
        scope: FramePipelineScope,
        baseline: FramePipelineSnapshot? = null,
    ): Map<String, String> = synchronized(lock) {
        val current = (bucketForScope(scope)?.toSnapshot() ?: FramePipelineSnapshot())
        val view = if (baseline == null) current else current.minus(baseline)
        val scopeLabel = when (scope) {
            FramePipelineScope.Global -> "global"
            is FramePipelineScope.Controller -> "controller:${scope.controllerId}"
        }
        buildMap {
            put("frame_pipe_scope", scopeLabel)
            put("frame_pipe_last_controller_id", view.lastControllerId)
            put("frame_pipe_note", "v1_cpu_approx_no_gpu;flush!=gpu_done")

            put("frame_pipe_egl_samples", view.eglSampleCount.toString())
            if (view.eglSampleCount > 0L) {
                val n = view.eglSampleCount
                put("frame_pipe_egl_avg_prepare_us", avgUs(view.eglSumPrepareNs, n))
                put("frame_pipe_egl_avg_compose_record_us", avgUs(view.eglSumRecordNs, n))
                put("frame_pipe_egl_avg_surface_flush_us", avgUs(view.eglSumFlushNs, n))
                if (view.eglDispatchIncluded > 0L) {
                    put(
                        "frame_pipe_egl_avg_dispatch_us",
                        avgUs(view.eglSumDispatchNs, view.eglDispatchIncluded),
                    )
                }
                put("frame_pipe_egl_dispatch_samples", view.eglDispatchIncluded.toString())
            }
            if (view.lastEglPrepareNs >= 0L) {
                put("frame_pipe_egl_last_prepare_us", (view.lastEglPrepareNs / 1000L).toString())
                put("frame_pipe_egl_last_compose_record_us", (view.lastEglRecordNs / 1000L).toString())
                put("frame_pipe_egl_last_surface_flush_us", (view.lastEglFlushNs / 1000L).toString())
                if (view.lastEglDispatchNs >= 0L) {
                    put("frame_pipe_egl_last_dispatch_us", (view.lastEglDispatchNs / 1000L).toString())
                }
            }

            put("frame_pipe_fusion_samples", view.fusionSampleCount.toString())
            if (view.fusionSampleCount > 0L) {
                put(
                    "frame_pipe_fusion_avg_compose_record_us",
                    avgUs(view.fusionSumRecordNs, view.fusionSampleCount),
                )
            }
            if (view.lastFusionRecordNs >= 0L) {
                put("frame_pipe_fusion_last_compose_record_us", (view.lastFusionRecordNs / 1000L).toString())
            }
        }
    }

    fun resetAll() = synchronized(lock) {
        buckets.clear()
    }

    private fun resolveBucket(key: String): Bucket = buckets.getOrPut(key) { Bucket() }

    private fun bucketForScope(scope: FramePipelineScope): Bucket? = when (scope) {
        FramePipelineScope.Global -> buckets[GLOBAL_KEY]
        is FramePipelineScope.Controller -> buckets[scope.controllerId]
    }

    private fun recordEglFrameToBucket(
        bucket: Bucket,
        controllerId: String,
        dispatchNs: Long,
        eglPrepareNs: Long,
        composeRecordNs: Long,
        surfaceFlushNs: Long,
    ) {
        if (bucket.eglSampleCount >= MAX_SAMPLES) return
        bucket.lastControllerId = controllerId
        bucket.eglSampleCount++
        if (dispatchNs >= 0L && dispatchNs < 1_000_000_000L) {
            bucket.eglSumDispatchNs += dispatchNs
            bucket.eglDispatchIncluded++
        }
        bucket.eglSumPrepareNs += eglPrepareNs.coerceAtLeast(0L)
        bucket.eglSumRecordNs += composeRecordNs.coerceAtLeast(0L)
        bucket.eglSumFlushNs += surfaceFlushNs.coerceAtLeast(0L)
        bucket.lastEglDispatchNs = dispatchNs
        bucket.lastEglPrepareNs = eglPrepareNs
        bucket.lastEglRecordNs = composeRecordNs
        bucket.lastEglFlushNs = surfaceFlushNs
    }

    private fun recordFusionToBucket(
        bucket: Bucket,
        controllerId: String,
        composeRecordNs: Long,
    ) {
        if (bucket.fusionSampleCount >= MAX_SAMPLES) return
        bucket.lastControllerId = controllerId
        bucket.fusionSampleCount++
        val r = composeRecordNs.coerceAtLeast(0L)
        bucket.fusionSumRecordNs += r
        bucket.lastFusionRecordNs = r
    }

    private fun Bucket.toSnapshot(): FramePipelineSnapshot = FramePipelineSnapshot(
        eglSampleCount = eglSampleCount,
        eglSumDispatchNs = eglSumDispatchNs,
        eglSumPrepareNs = eglSumPrepareNs,
        eglSumRecordNs = eglSumRecordNs,
        eglSumFlushNs = eglSumFlushNs,
        eglDispatchIncluded = eglDispatchIncluded,
        fusionSampleCount = fusionSampleCount,
        fusionSumRecordNs = fusionSumRecordNs,
        lastControllerId = lastControllerId,
        lastEglDispatchNs = lastEglDispatchNs,
        lastEglPrepareNs = lastEglPrepareNs,
        lastEglRecordNs = lastEglRecordNs,
        lastEglFlushNs = lastEglFlushNs,
        lastFusionRecordNs = lastFusionRecordNs,
    )

    private fun avgUs(sumNs: Long, count: Long): String =
        ((sumNs / 1000L) / count).toString()
}
