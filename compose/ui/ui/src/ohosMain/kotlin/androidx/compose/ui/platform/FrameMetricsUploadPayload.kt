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
 * [FrameMetricsUploadPayload.customAttributes] key for the hosting controller / window id
 * ([androidx.compose.ui.arkui.BasicArkUIViewController.id]), when a trace is scoped to one instance.
 */
const val FRAME_METRICS_CUSTOM_ATTR_CONTROLLER_ID = "compose_controller_id"

/**
 * Upload-facing schema for screen frame metrics.
 *
 * This keeps Firebase-style fields (slow/frozen) and CMP adaptive fields (long/dropped) side by side,
 * allowing dashboards to migrate gradually without losing existing tuning signals.
 */
data class FrameMetricsUploadPayload(
    val schemaVersion: Int = 1,
    val platform: String = "ohos",
    val capturedAtEpochMs: Long,
    val traceName: String,
    val durationMs: Long,
    val totalFrames: Long,
    val avgCallbackFps: Float,
    val slowFrameCount: Int,
    val frozenFrameCount: Int,
    val adaptiveLongFrameCount: Int,
    val adaptiveDroppedFrameCount: Int,
    val slowFrameRatio: Float,
    val slowThresholdNs: Long,
    val observedRefreshRateHz: Float,
    val rendererBackend: String? = null,
    val sdkVersion: String? = null,
    val appVersion: String? = null,
    val diagnostics: Map<String, String> = emptyMap(),
    val customAttributes: Map<String, String> = emptyMap()
) {
    fun toJson(): String {
        fun esc(v: String): String =
            v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

        fun mapJson(map: Map<String, String>): String =
            map.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
                "\"${esc(k)}\":\"${esc(v)}\""
            }

        fun nullable(value: String?): String = if (value == null) "null" else "\"${esc(value)}\""

        return """
            {
              "schemaVersion": $schemaVersion,
              "platform": "${esc(platform)}",
              "capturedAtEpochMs": $capturedAtEpochMs,
              "traceName": "${esc(traceName)}",
              "durationMs": $durationMs,
              "totalFrames": $totalFrames,
              "avgCallbackFps": $avgCallbackFps,
              "slowFrameCount": $slowFrameCount,
              "frozenFrameCount": $frozenFrameCount,
              "adaptiveLongFrameCount": $adaptiveLongFrameCount,
              "adaptiveDroppedFrameCount": $adaptiveDroppedFrameCount,
              "slowFrameRatio": $slowFrameRatio,
              "slowThresholdNs": $slowThresholdNs,
              "observedRefreshRateHz": $observedRefreshRateHz,
              "rendererBackend": ${nullable(rendererBackend)},
              "sdkVersion": ${nullable(sdkVersion)},
              "appVersion": ${nullable(appVersion)},
              "diagnostics": ${mapJson(diagnostics)},
              "customAttributes": ${mapJson(customAttributes)}
            }
        """.trimIndent()
    }
}
