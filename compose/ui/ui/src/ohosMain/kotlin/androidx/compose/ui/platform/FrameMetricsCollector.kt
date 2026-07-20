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

/**
 * Global frame-rate / long-frame / dropped-frame / **Firebase-aligned slow & frozen** collection
 * (VSync-aligned). Delegates to a default [FrameMetricsSession]; see [FrameMetricsSession] for metric
 * definitions and [FrameMetricsScreenTrace] for per-screen traces.
 *
 * **Metric meaning**: Statistics reflect "VSync count and interval received by this instance", i.e. **VSync
 * receive rate**, not physical display refresh rate. OHOS uses on-demand VSync: only when the current page
 * keeps requesting the next frame will it receive a callback each frame; a static page that does not request
 * frames will show low FPS by design. To measure close to device refresh rate on a page, keep requesting
 * frames on that page (e.g. [withFrameNanos] or animations).
 *
 * Usage: call [start] on the page to measure, [stop] when leaving; use [snapshot] for current stats,
 * [exportJson]/[exportCsvLine] to export.
 */
object FrameMetricsCollector {

    private val defaultSession = FrameMetricsSession()

    fun start() = defaultSession.start()

    fun stop() = defaultSession.stop()

    fun snapshot(): FrameMetricsSnapshot = defaultSession.snapshot()

    fun reset() = defaultSession.reset()

    fun isStarted(): Boolean = defaultSession.isStarted()

    fun exportJson(): String = defaultSession.exportJson()

    fun exportCsvLine(): String = defaultSession.exportCsvLine()

    /**
     * Factory for ad-hoc sessions (e.g. refresh-rate-aware slow threshold or custom diagnostics).
     */
    fun newSession(
        slowFrameThresholdNs: Long = FRAME_METRICS_DEFAULT_SLOW_THRESHOLD_NS,
        frozenFrameMinNs: Long = FRAME_METRICS_DEFAULT_FROZEN_MIN_NS,
        slowFrameThresholdMode: SlowFrameThresholdMode = SlowFrameThresholdMode.Fixed16Ms,
        refreshRateProvider: FrameMetricsRefreshRateProvider? = null,
        diagnosticsProvider: FrameMetricsDiagnosticsProvider? = null,
        pipelineScope: FramePipelineScope = FramePipelineScope.Global,
    ): FrameMetricsSession = FrameMetricsSession(
        slowFrameThresholdNs = slowFrameThresholdNs,
        frozenFrameMinNs = frozenFrameMinNs,
        slowFrameThresholdMode = slowFrameThresholdMode,
        refreshRateProvider = refreshRateProvider,
        diagnosticsProvider = diagnosticsProvider,
        pipelineScope = pipelineScope,
    )
}
