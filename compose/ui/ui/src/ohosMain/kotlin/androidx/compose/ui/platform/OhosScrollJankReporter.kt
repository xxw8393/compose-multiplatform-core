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

import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_getHarmonyApiVersion
import androidx.compose.ui.graphics.kLog
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * Immutable scroll-jank payload assembled on gesture end; delivered off the scroll hot path.
 */
internal data class ScrollJankReport(
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val maxFrameTimeMillis: Long,
    val maxMissedFrameRate: Int,
    val totalMissedFrames: Int,
    val totalFrames: Int,
    val pageName: String,
    val recentScrollCount: Int,
    /** Radar-friendly label: `user_input`, `velocity_fling`, `semantics_animated`, `scroll_other`. */
    val scrollPhase: String,
)

/**
 * Posts [ScrollJankReport] to the next main-thread VSync before calling HiAppEvent, so
 * [OhosScrollJankSession] never invokes native code from inside scroll-block exit / [synchronized].
 */
@OptIn(ExperimentalForeignApi::class)
internal object OhosScrollJankReporter {

    fun enqueue(report: ScrollJankReport) {
        ChoreographerManager.postFrameCallback(
            object : FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    deliver(report)
                }
            }
        )
    }

    private fun deliver(report: ScrollJankReport) {
        if (!OhosPerformanceRadarReporter.hiAppEventEnabled) {
            return
        }
        val rc = OhosPerformanceRadarReporter.reportScrollJank(
            frameworkName = "CMP",
            versionCode = androidx_compose_ui_arkui_utils_getHarmonyApiVersion(),
            startTimeMillis = report.startTimeMillis,
            endTimeMillis = report.endTimeMillis,
            maxFrameTimeMillis = report.maxFrameTimeMillis,
            maxMissedFrameRate = report.maxMissedFrameRate,
            totalMissedFrames = report.totalMissedFrames,
            totalFrames = report.totalFrames,
            pageName = report.pageName,
            recentScrollCount = report.recentScrollCount,
            scrollPhase = report.scrollPhase,
            pid = 0,
        )
        kLog.d(
            "OhosScrollJankSession",
            "OTHER_SCROLL_JANK rc=$rc pageName=${report.pageName} phase=${report.scrollPhase} " +
                "missed=${report.totalMissedFrames} totalFrames=${report.totalFrames} " +
                "recentScrollCount=${report.recentScrollCount}"
        )
    }
}
