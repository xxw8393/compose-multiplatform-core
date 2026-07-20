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
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosTrace
import kotlin.math.roundToLong

/** Single-frame interval at 60fps (ns), used as default/initial reference interval. */
private const val FRAME_INTERVAL_60_NS = 1_000_000_000L / 60

/** Lower bound (ms) for adaptive long-frame threshold; see adaptive logic below. */
private const val LONG_FRAME_FLOOR_MS = 25

private const val DROPPED_FRAME_MULTIPLIER = 1.8
private const val LONG_FRAME_MULTIPLIER = 1.5
private const val WARMUP_INTERVAL_COUNT = 8
private const val REF_INTERVAL_MIN_NS = 1_000_000_000L / 120
private const val REF_INTERVAL_MAX_NS = 1_000_000_000L / 50
private const val REF_INTERVAL_WINDOW_SIZE = 45

/** Intervals at or above this are "paused" (screen off, etc.); excluded from all frame-quality counts. */
internal const val FRAME_METRICS_PAUSE_THRESHOLD_NS = 1_000_000_000L // 1 second

/** Default slow-frame threshold (Firebase screen-rendering style): interval strictly greater than 16ms. */
internal const val FRAME_METRICS_DEFAULT_SLOW_THRESHOLD_NS = 16_000_000L

/** Frozen frame lower bound (Firebase): interval at least 700ms; must stay below [FRAME_METRICS_PAUSE_THRESHOLD_NS]. */
internal const val FRAME_METRICS_DEFAULT_FROZEN_MIN_NS = 700_000_000L

/** Slow-frame threshold strategy. */
enum class SlowFrameThresholdMode {
    /** Firebase-style default: fixed 16ms threshold. */
    Fixed16Ms,

    /**
     * Refresh-rate aware threshold: use provider-reported Hz when available; otherwise fall back to
     * observed reference interval.
     */
    RefreshRateAware
}

/** Optional display refresh-rate source for [SlowFrameThresholdMode.RefreshRateAware]. */
fun interface FrameMetricsRefreshRateProvider {
    fun currentRefreshRateHz(): Float?
}

/** Optional extra diagnostics source; used by upload schema to carry platform-specific signals. */
fun interface FrameMetricsDiagnosticsProvider {
    fun diagnostics(): Map<String, String>
}

/**
 * Per-session VSync-aligned frame metrics (FPS, adaptive long/dropped, Firebase-aligned slow/frozen).
 * Multiple sessions may register as separate [ChoreographerManager] VSync observers; avoid overlapping
 * screen traces if you need non-duplicated global counts—use one active trace per window.
 *
 * @param slowFrameThresholdNs Count [FrameMetricsSnapshot.slowFrameCount] when `intervalNs > this` (after warm-up).
 * @param frozenFrameMinNs Inclusive lower bound for [FrameMetricsSnapshot.frozenFrameCount]; upper bound is pause threshold.
 */
class FrameMetricsSession(
    private val slowFrameThresholdNs: Long = FRAME_METRICS_DEFAULT_SLOW_THRESHOLD_NS,
    private val frozenFrameMinNs: Long = FRAME_METRICS_DEFAULT_FROZEN_MIN_NS,
    private val slowFrameThresholdMode: SlowFrameThresholdMode = SlowFrameThresholdMode.Fixed16Ms,
    private val refreshRateProvider: FrameMetricsRefreshRateProvider? = null,
    private val diagnosticsProvider: FrameMetricsDiagnosticsProvider? = null,
    private val pipelineScope: FramePipelineScope = FramePipelineScope.Global,
) {
    private val lock = platformLockObject()
    private var lastVsyncNs = 0L
    private var totalFrames = 0L
    private var longFrameCount = 0
    private var droppedFrameCount = 0
    private var slowFrameCount = 0
    private var frozenFrameCount = 0
    private var intervalSumNs = 0L
    private val recentIntervalsMs = ArrayDeque<Long>(maxOf(120, 1))
    private val longFrameEventsMs = ArrayDeque<Long>(20)
    private var intervalIndex = 0
    private val recentIntervalNs = ArrayDeque<Long>(REF_INTERVAL_WINDOW_SIZE + 1)
    private var referenceIntervalNs = FRAME_INTERVAL_60_NS.toLong()
    private var latestSlowThresholdNs = slowFrameThresholdNs
    private var latestRefreshRateHz = 0f
    private var observer: ((Long) -> Unit)? = null
    private var started = false
    private var pipelineBaseline = FramePipelineSnapshot()
    private var composePhaseBaseline = FrameComposePhaseSnapshot()

    fun start() {
        stop()
        synchronized(lock) {
            pipelineBaseline = FramePipelineMetrics.capture(pipelineScope)
            composePhaseBaseline = FrameComposePhaseMetrics.capture()
        }
        val obs: (Long) -> Unit = { timestampNs ->
            synchronized(lock) {
                if (lastVsyncNs > 0L) {
                    val intervalNs = timestampNs - lastVsyncNs
                    val intervalMs = (intervalNs / 1_000_000).coerceAtLeast(0)

                    if (intervalNs >= FRAME_METRICS_PAUSE_THRESHOLD_NS) {
                        lastVsyncNs = timestampNs
                        return@synchronized
                    }

                    totalFrames++
                    intervalSumNs += intervalNs
                    if (intervalNs in REF_INTERVAL_MIN_NS..REF_INTERVAL_MAX_NS) {
                        recentIntervalNs.addLast(intervalNs)
                        while (recentIntervalNs.size > REF_INTERVAL_WINDOW_SIZE) recentIntervalNs.removeFirst()
                        referenceIntervalNs = if (recentIntervalNs.isEmpty()) FRAME_INTERVAL_60_NS.toLong()
                        else recentIntervalNs.min().coerceIn(REF_INTERVAL_MIN_NS, REF_INTERVAL_MAX_NS)
                    }
                    if (intervalIndex >= WARMUP_INTERVAL_COUNT) {
                        val refNs = referenceIntervalNs.coerceIn(REF_INTERVAL_MIN_NS, REF_INTERVAL_MAX_NS)
                        val currentSlowThresholdNs = resolveSlowThresholdNs(refNs)
                        latestSlowThresholdNs = currentSlowThresholdNs
                        if (intervalNs > currentSlowThresholdNs) {
                            slowFrameCount++
                        }
                        if (intervalNs >= frozenFrameMinNs) {
                            frozenFrameCount++
                            kLog.d("FrameMetricsSession", "FrozenFrame intervalMs=$intervalMs vsyncNs=$timestampNs")
                            OhosTrace.traceValue("ui", "frame_metrics", "frozen_frame_interval", intervalMs, "ms")
                            OhosTrace.tracePoint("ui", "frame_metrics", "frozen_frame_detected")
                        }
                        if (intervalMs >= LONG_FRAME_FLOOR_MS && intervalNs >= refNs * LONG_FRAME_MULTIPLIER) {
                            longFrameCount++
                            longFrameEventsMs.addLast(intervalMs)
                            while (longFrameEventsMs.size > MAX_LONG_FRAME_EVENTS) longFrameEventsMs.removeFirst()
                            kLog.d("FrameMetricsSession", "LongFrame intervalMs=$intervalMs vsyncNs=$timestampNs")
                            OhosTrace.traceValue("ui", "frame_metrics", "long_frame_interval", intervalMs, "ms")
                            OhosTrace.traceValue(
                                "ui", "frame_metrics", "long_frame_vsync_id",
                                intervalIndex.toLong(), "id"
                            )
                            OhosTrace.tracePoint("ui", "frame_metrics", "long_frame_detected")
                        }
                        if (intervalNs > REF_INTERVAL_MAX_NS && intervalNs >= refNs * DROPPED_FRAME_MULTIPLIER) {
                            droppedFrameCount++
                            OhosTrace.tracePoint("ui", "frame_metrics", "dropped_frame_detected")
                            OhosTrace.traceValue(
                                "ui", "frame_metrics", "dropped_frame_interval",
                                intervalMs, "ms"
                            )
                            OhosTrace.traceValue(
                                "ui", "frame_metrics", "dropped_reference_interval",
                                refNs / 1_000_000L, "ms"
                            )
                            OhosTrace.traceValue(
                                "ui", "frame_metrics", "dropped_frame_total",
                                droppedFrameCount.toLong(), "count"
                            )
                        }
                    }
                    intervalIndex++
                    recentIntervalsMs.addLast(intervalMs)
                    while (recentIntervalsMs.size > MAX_RECENT) recentIntervalsMs.removeFirst()
                }
                lastVsyncNs = timestampNs
            }
        }
        synchronized(lock) {
            observer = obs
            started = true
        }
        ChoreographerManager.addVsyncObserver(obs)
    }

    fun stop() {
        val obs = synchronized(lock) { observer }
        if (obs != null) {
            ChoreographerManager.removeVsyncObserver(obs)
            synchronized(lock) {
                observer = null
                started = false
            }
        }
    }

    fun snapshot(collectDiagnostics: Boolean = true): FrameMetricsSnapshot = synchronized(lock) {
        val avgFps = if (totalFrames > 0 && intervalSumNs > 0) {
            1e9f * totalFrames / intervalSumNs
        } else 0f
        FrameMetricsSnapshot(
            totalFrames = totalFrames,
            longFrameCount = longFrameCount,
            droppedFrameCount = droppedFrameCount,
            slowFrameCount = slowFrameCount,
            frozenFrameCount = frozenFrameCount,
            avgFps = (avgFps * 100).roundToLong() / 100f,
            slowThresholdNs = latestSlowThresholdNs,
            observedRefreshRateHz = latestRefreshRateHz,
            recentIntervalsMs = recentIntervalsMs.toList(),
            recentLongFrameIntervalsMs = longFrameEventsMs.toList(),
            diagnostics = if (collectDiagnostics) buildMap {
                putAll(FrameMetricsRefreshRateRegistry.diagnostics())
                putAll(FramePipelineMetrics.diagnosticsSnapshot(pipelineScope, pipelineBaseline))
                putAll(FrameComposePhaseMetrics.diagnosticsSnapshot(composePhaseBaseline))
                putAll(diagnosticsProvider?.diagnostics().orEmpty())
            } else emptyMap()
        )
    }

    fun reset() = synchronized(lock) {
        lastVsyncNs = 0
        totalFrames = 0
        longFrameCount = 0
        droppedFrameCount = 0
        slowFrameCount = 0
        frozenFrameCount = 0
        intervalSumNs = 0
        intervalIndex = 0
        recentIntervalNs.clear()
        referenceIntervalNs = FRAME_INTERVAL_60_NS.toLong()
        latestSlowThresholdNs = slowFrameThresholdNs
        latestRefreshRateHz = 0f
        recentIntervalsMs.clear()
        longFrameEventsMs.clear()
        pipelineBaseline = FramePipelineMetrics.capture(pipelineScope)
        composePhaseBaseline = FrameComposePhaseMetrics.capture()
    }

    fun isStarted(): Boolean = synchronized(lock) { started }

    fun exportJson(): String {
        val s = snapshot()
        val intervals = s.recentIntervalsMs.joinToString(",") { it.toString() }
        val longFrames = s.recentLongFrameIntervalsMs.joinToString(",") { it.toString() }
        return """
            {
                "totalFrames": ${s.totalFrames},
                "longFrameCount": ${s.longFrameCount},
                "droppedFrameCount": ${s.droppedFrameCount},
                "slowFrameCount": ${s.slowFrameCount},
                "frozenFrameCount": ${s.frozenFrameCount},
                "avgFps": ${s.avgFps},
                "slowFrameRatio": ${s.slowFrameRatio},
                "slowThresholdNs": ${s.slowThresholdNs},
                "observedRefreshRateHz": ${s.observedRefreshRateHz},
                "recentIntervalsMs": [$intervals],
                "recentLongFrameIntervalsMs": [$longFrames]
            }
        """.trimIndent()
    }

    fun exportCsvLine(): String {
        val s = snapshot()
        return "totalFrames,longFrameCount,droppedFrameCount,slowFrameCount,frozenFrameCount,avgFps,slowFrameRatio,slowThresholdNs,observedRefreshRateHz\n" +
            "${s.totalFrames},${s.longFrameCount},${s.droppedFrameCount},${s.slowFrameCount},${s.frozenFrameCount},${s.avgFps},${s.slowFrameRatio},${s.slowThresholdNs},${s.observedRefreshRateHz}"
    }

    private fun resolveSlowThresholdNs(referenceNs: Long): Long {
        if (slowFrameThresholdMode == SlowFrameThresholdMode.Fixed16Ms) {
            latestRefreshRateHz = 1_000_000_000f / slowFrameThresholdNs.toFloat()
            return slowFrameThresholdNs
        }
        val providedHz = (refreshRateProvider ?: FrameMetricsRefreshRateRegistry.provider)
            .currentRefreshRateHz()
            ?.takeIf { it.isFinite() && it > 0f }
        val resolvedNs = if (providedHz != null) {
            (1_000_000_000f / providedHz).roundToLong()
        } else {
            referenceNs
        }.coerceIn(REF_INTERVAL_MIN_NS, FRAME_METRICS_PAUSE_THRESHOLD_NS - 1)
        latestRefreshRateHz = 1_000_000_000f / resolvedNs.toFloat()
        return resolvedNs
    }

    private companion object {
        private const val MAX_RECENT = 120
        private const val MAX_LONG_FRAME_EVENTS = 20
    }
}

/**
 * Immutable snapshot of frame metrics for one [FrameMetricsSession] (or global [FrameMetricsCollector]).
 *
 * @param longFrameCount Adaptive long-frame count (reference interval × multiplier), for internal tuning.
 * @param droppedFrameCount Adaptive dropped-frame signal; not identical to Firebase "slow".
 * @param slowFrameCount Intervals with `intervalNs > slowFrameThreshold` after warm-up (Firebase-style slow rendering).
 * @param frozenFrameCount Intervals in [700ms, 1s) after warm-up (Firebase-style frozen); ≥1s excluded as pause.
 */
data class FrameMetricsSnapshot(
    val totalFrames: Long,
    val longFrameCount: Int,
    val droppedFrameCount: Int,
    val slowFrameCount: Int,
    val frozenFrameCount: Int,
    val avgFps: Float,
    val slowThresholdNs: Long,
    val observedRefreshRateHz: Float,
    val recentIntervalsMs: List<Long>,
    val recentLongFrameIntervalsMs: List<Long> = emptyList(),
    val diagnostics: Map<String, String> = emptyMap()
) {
    val fps get() = avgFps

    /** Ratio of slow frames to [totalFrames]; 0 if no frames. */
    val slowFrameRatio: Float
        get() = if (totalFrames > 0) slowFrameCount.toFloat() / totalFrames.toFloat() else 0f
}
