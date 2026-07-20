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
 * Upload sink for frame metrics payload.
 */
fun interface FrameMetricsUploader {
    fun upload(payload: FrameMetricsUploadPayload)
}

/**
 * Stage-C sampling policy (client-side).
 *
 * @param sampleRateInPercent 0..100; set 100 to upload all traces.
 * @param minFramesToUpload Skip tiny sessions with fewer frames than this threshold.
 * @param traceNameAllowList Always upload these trace names regardless of random sampling.
 */
data class FrameMetricsSamplingConfig(
    val sampleRateInPercent: Int = 20,
    val minFramesToUpload: Long = 30,
    val traceNameAllowList: Set<String> = emptySet()
) {
    init {
        require(sampleRateInPercent in 0..100) { "sampleRateInPercent must be in [0,100]" }
        require(minFramesToUpload >= 0) { "minFramesToUpload must be >= 0" }
    }

    fun shouldUpload(
        traceName: String,
        totalFrames: Long,
        randomProvider: () -> Float
    ): Boolean {
        if (traceName in traceNameAllowList) return true
        if (totalFrames < minFramesToUpload) return false
        if (sampleRateInPercent == 100) return true
        if (sampleRateInPercent == 0) return false
        val threshold = sampleRateInPercent.toFloat() / 100f
        return randomProvider() < threshold
    }
}
