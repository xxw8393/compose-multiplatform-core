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

import org.jetbrains.skiko.currentNanoTime
import kotlin.random.Random

/**
 * Per-screen frame metrics trace (Firebase **screen rendering**–style window: named trace + snapshot at end).
 *
 * Each handle owns a dedicated [FrameMetricsSession] and VSync observer. **Do not overlap** multiple active
 * handles unless you accept duplicate global VSync counts (each session observes every frame).
 *
 * Example (Compose):
 * ```
 * DisposableEffect(route) {
 *     val handle = FrameMetricsScreenTrace.start(
 *         traceName = "route_$route",
 *         slowFrameThresholdMode = SlowFrameThresholdMode.RefreshRateAware
 *     )
 *     onDispose {
 *         val result = handle.stop()
 *         result.uploadIfSampled(
 *             uploader = FrameMetricsUploader { payload ->
 *                 // Upload payload.toJson() to your backend.
 *             },
 *             sampling = FrameMetricsSamplingConfig(sampleRateInPercent = 20)
 *         )
 *     }
 * }
 * ```
 */
object FrameMetricsScreenTrace {

    /**
     * Start a named trace and VSync collection. Call [FrameMetricsScreenTraceHandle.stop] when the screen is gone.
     *
     * @param slowFrameThresholdNs Count slow when `intervalNs > this` (default 16ms, Firebase-style).
     * @param frozenFrameMinNs Inclusive lower bound for frozen (default 700ms); upper bound remains the pause threshold (1s).
     * @param reportDroppedToPerformanceRadar When true and [FrameMetricsSnapshot.droppedFrameCount] &gt; 0 at
     *   [FrameMetricsScreenTraceHandle.stop], invokes [OhosPerformanceRadarReporter.reportIfDropped] →
     *   [OhosPerformanceRadarReporter.logAdaptiveDroppedFramesSummaryWhenTraceDisabled] when HiTrace is off.
     * @param recordComposePhaseMetrics When true, enables [FrameComposePhaseMetrics] for this trace window
     *   (ref-counted). Adds `frame_pipe_compose_*` keys to [FrameMetricsSnapshot.diagnostics] at [FrameMetricsScreenTraceHandle.stop].
     */
    fun start(
        traceName: String,
        controllerId: String? = null,
        slowFrameThresholdNs: Long = FRAME_METRICS_DEFAULT_SLOW_THRESHOLD_NS,
        frozenFrameMinNs: Long = FRAME_METRICS_DEFAULT_FROZEN_MIN_NS,
        slowFrameThresholdMode: SlowFrameThresholdMode = SlowFrameThresholdMode.Fixed16Ms,
        refreshRateProvider: FrameMetricsRefreshRateProvider? = null,
        diagnosticsProvider: FrameMetricsDiagnosticsProvider? = null,
        reportDroppedToPerformanceRadar: Boolean = true,
        recordComposePhaseMetrics: Boolean = false,
    ): FrameMetricsScreenTraceHandle {
        val composePhaseAcquired = if (recordComposePhaseMetrics) {
            FrameComposePhaseMetrics.acquire()
            true
        } else {
            false
        }
        val session = FrameMetricsSession(
            slowFrameThresholdNs = slowFrameThresholdNs,
            frozenFrameMinNs = frozenFrameMinNs,
            slowFrameThresholdMode = slowFrameThresholdMode,
            refreshRateProvider = refreshRateProvider,
            diagnosticsProvider = diagnosticsProvider,
            pipelineScope = if (controllerId.isNullOrBlank()) {
                FramePipelineScope.Global
            } else {
                FramePipelineScope.Controller(controllerId)
            },
        )
        session.start()
        return FrameMetricsScreenTraceHandle(
            traceName = traceName,
            controllerId = controllerId?.takeIf { it.isNotBlank() },
            reportDroppedToPerformanceRadar = reportDroppedToPerformanceRadar,
            session = session,
            startWallNs = currentNanoTime(),
            composePhaseAcquired = composePhaseAcquired,
        )
    }
}

/**
 * Opaque handle for an active screen trace; stop once.
 */
class FrameMetricsScreenTraceHandle internal constructor(
    val traceName: String,
    val controllerId: String?,
    private val reportDroppedToPerformanceRadar: Boolean,
    private val session: FrameMetricsSession,
    private val startWallNs: Long,
    private val composePhaseAcquired: Boolean,
) {
    private var stopped = false

    /**
     * Stop VSync observation and return aggregated metrics plus wall duration (monotonic, not VSync-based).
     */
    fun stop(): FrameMetricsTraceResult {
        check(!stopped) { "FrameMetricsScreenTraceHandle.stop() already called for traceName=$traceName" }
        stopped = true
        try {
            session.stop()
            val durationMs = (currentNanoTime() - startWallNs) / 1_000_000
            val result = FrameMetricsTraceResult(
                traceName = traceName,
                controllerId = controllerId,
                durationMs = durationMs,
                snapshot = session.snapshot()
            )
            if (reportDroppedToPerformanceRadar) {
                OhosPerformanceRadarReporter.reportIfDropped(result)
            }
            return result
        } finally {
            if (composePhaseAcquired) {
                FrameComposePhaseMetrics.release()
            }
        }
    }
}

/**
 * Result of [FrameMetricsScreenTraceHandle.stop], suitable for logging or upload pipelines.
 */
data class FrameMetricsTraceResult(
    val traceName: String,
    val controllerId: String? = null,
    val durationMs: Long,
    val snapshot: FrameMetricsSnapshot
) {
    /** Convert to upload-friendly schema (stage C). */
    fun toUploadPayload(
        rendererBackend: String? = null,
        sdkVersion: String? = null,
        appVersion: String? = null,
        customAttributes: Map<String, String> = emptyMap()
    ): FrameMetricsUploadPayload {
        val mergedCustom = buildMap {
            controllerId?.takeIf { it.isNotBlank() }?.let { put(FRAME_METRICS_CUSTOM_ATTR_CONTROLLER_ID, it) }
            putAll(customAttributes)
        }
        return FrameMetricsUploadPayload(
            capturedAtEpochMs = platform.posix.time(null).toLong() * 1000L,
            traceName = traceName,
            durationMs = durationMs,
            totalFrames = snapshot.totalFrames,
            avgCallbackFps = snapshot.avgFps,
            slowFrameCount = snapshot.slowFrameCount,
            frozenFrameCount = snapshot.frozenFrameCount,
            adaptiveLongFrameCount = snapshot.longFrameCount,
            adaptiveDroppedFrameCount = snapshot.droppedFrameCount,
            slowFrameRatio = snapshot.slowFrameRatio,
            slowThresholdNs = snapshot.slowThresholdNs,
            observedRefreshRateHz = snapshot.observedRefreshRateHz,
            rendererBackend = rendererBackend,
            sdkVersion = sdkVersion,
            appVersion = appVersion,
            diagnostics = snapshot.diagnostics,
            customAttributes = mergedCustom
        )
    }

    /**
     * Convenience helper for stage-C upload: apply [sampling] and dispatch payload if selected.
     *
     * @return true when payload is uploaded, false when sampled out.
     */
    fun uploadIfSampled(
        uploader: FrameMetricsUploader,
        sampling: FrameMetricsSamplingConfig = FrameMetricsSamplingConfig(),
        rendererBackend: String? = null,
        sdkVersion: String? = null,
        appVersion: String? = null,
        customAttributes: Map<String, String> = emptyMap(),
        randomProvider: () -> Float = { Random.nextFloat() }
    ): Boolean {
        if (!sampling.shouldUpload(traceName = traceName, totalFrames = snapshot.totalFrames, randomProvider = randomProvider)) {
            return false
        }
        uploader.upload(
            toUploadPayload(
                rendererBackend = rendererBackend,
                sdkVersion = sdkVersion,
                appVersion = appVersion,
                customAttributes = customAttributes
            )
        )
        return true
    }
}
