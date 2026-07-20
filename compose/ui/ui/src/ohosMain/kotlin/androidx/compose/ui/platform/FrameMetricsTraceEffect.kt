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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlin.random.Random

/**
 * One-line screen metrics instrumentation for Compose routes/screens.
 *
 * Starts a [FrameMetricsScreenTrace] when this effect enters composition and stops it when leaving.
 * Optionally uploads with sampling, and always exposes [onTraceStopped] for local logging / testing.
 */
@Composable
fun FrameMetricsTraceEffect(
    traceName: String,
    controllerId: String? = null,
    enabled: Boolean = true,
    uploader: FrameMetricsUploader? = null,
    sampling: FrameMetricsSamplingConfig = FrameMetricsSamplingConfig(),
    slowFrameThresholdNs: Long = FRAME_METRICS_DEFAULT_SLOW_THRESHOLD_NS,
    frozenFrameMinNs: Long = FRAME_METRICS_DEFAULT_FROZEN_MIN_NS,
    slowFrameThresholdMode: SlowFrameThresholdMode = SlowFrameThresholdMode.RefreshRateAware,
    refreshRateProvider: FrameMetricsRefreshRateProvider? = null,
    diagnosticsProvider: FrameMetricsDiagnosticsProvider? = null,
    reportDroppedToPerformanceRadar: Boolean = true,
    recordComposePhaseMetrics: Boolean = false,
    rendererBackend: String? = null,
    sdkVersion: String? = null,
    appVersion: String? = null,
    customAttributes: Map<String, String> = emptyMap(),
    randomProvider: () -> Float = { Random.nextFloat() },
    onTraceStopped: ((FrameMetricsTraceResult) -> Unit)? = null
) {
    val latestUploader = rememberUpdatedState(uploader)
    val latestSampling = rememberUpdatedState(sampling)
    val latestRendererBackend = rememberUpdatedState(rendererBackend)
    val latestSdkVersion = rememberUpdatedState(sdkVersion)
    val latestAppVersion = rememberUpdatedState(appVersion)
    val latestCustomAttributes = rememberUpdatedState(customAttributes)
    val latestRandomProvider = rememberUpdatedState(randomProvider)
    val latestOnTraceStopped = rememberUpdatedState(onTraceStopped)

    DisposableEffect(
        enabled,
        traceName,
        controllerId,
        slowFrameThresholdNs,
        frozenFrameMinNs,
        slowFrameThresholdMode,
        refreshRateProvider,
        diagnosticsProvider,
        reportDroppedToPerformanceRadar,
        recordComposePhaseMetrics,
    ) {
        if (!enabled) {
            onDispose {}
        } else {
            val handle = FrameMetricsScreenTrace.start(
                traceName = traceName,
                controllerId = controllerId,
                slowFrameThresholdNs = slowFrameThresholdNs,
                frozenFrameMinNs = frozenFrameMinNs,
                slowFrameThresholdMode = slowFrameThresholdMode,
                refreshRateProvider = refreshRateProvider,
                diagnosticsProvider = diagnosticsProvider,
                reportDroppedToPerformanceRadar = reportDroppedToPerformanceRadar,
                recordComposePhaseMetrics = recordComposePhaseMetrics,
            )
            onDispose {
                val result = handle.stop()
                latestOnTraceStopped.value?.invoke(result)
                latestUploader.value?.let { uploader ->
                    result.uploadIfSampled(
                        uploader = uploader,
                        sampling = latestSampling.value,
                        rendererBackend = latestRendererBackend.value,
                        sdkVersion = latestSdkVersion.value,
                        appVersion = latestAppVersion.value,
                        customAttributes = latestCustomAttributes.value,
                        randomProvider = latestRandomProvider.value
                    )
                }
            }
        }
    }
}
