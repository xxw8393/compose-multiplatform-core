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

import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_hiAppEventReportScrollJank
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosTrace
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * HiAppEvent (Performance Radar) helper: **scroll jank** (`OTHER_SCROLL_JANK`) only.
 *
 * Adaptive screen-trace “dropped” summaries are no longer sent as `FRAME_DROP` HiAppEvent; see
 * [reportIfDropped] / [logAdaptiveDroppedFramesSummaryWhenTraceDisabled].
 */
@OptIn(ExperimentalForeignApi::class)
object OhosPerformanceRadarReporter {

    const val DEFAULT_DOMAIN: String = "CMP_COMPOSE"
    const val DEFAULT_EVENT_NAME: String = "FRAME_DROP"

    /**
     * Process-wide kill-switch for **HiAppEvent** calls (scroll jank). Adaptive drop handling does not use HiAppEvent.
     */
    @Volatile
    var hiAppEventEnabled: Boolean = true

    /**
     * When [OhosTrace.isTraceOutputEnabled] is false, writes one `kLog` line with the adaptive dropped-frame summary
     * for a screen trace window. When trace output is on, does nothing (HiTrace / frame_metrics counters already cover
     * the session). Does **not** emit `FRAME_DROP` HiAppEvent.
     *
     * @param domain Legacy label for logs only (historical `FRAME_DROP` domain string).
     * @param eventName Legacy label for logs only (historical `FRAME_DROP` event name).
     */
    fun logAdaptiveDroppedFramesSummaryWhenTraceDisabled(
        traceName: String,
        controllerId: String?,
        droppedFrameCount: Int,
        longFrameCount: Int,
        durationMs: Long,
        avgFps: Float,
        domain: String = DEFAULT_DOMAIN,
        eventName: String = DEFAULT_EVENT_NAME,
    ) {
        if (droppedFrameCount <= 0) return
        if (OhosTrace.isTraceOutputEnabled()) return
        kLog.d(
            "OhosPerformanceRadarReporter",
            "adaptive_frame_drop_summary trace=$traceName controller=$controllerId " +
                "domain=$domain event=$eventName dropped=$droppedFrameCount long=$longFrameCount " +
                "durationMs=$durationMs avgFps=$avgFps"
        )
    }

    /**
     * IR011 / HiView: `PERFORMANCE` × `OTHER_SCROLL_JANK` with the documented scalar fields plus
     * CMP extension `scrollPhase` (drag vs fling vs semantics).
     *
     * @return hiappevent return code, or -1 when [hiAppEventEnabled] is false.
     */
    fun reportScrollJank(
        frameworkName: String = "CMP",
        versionCode: Int,
        startTimeMillis: Long,
        endTimeMillis: Long,
        maxFrameTimeMillis: Long,
        maxMissedFrameRate: Int,
        totalMissedFrames: Int,
        totalFrames: Int,
        pageName: String = "",
        recentScrollCount: Int,
        scrollPhase: String = "scroll_other",
        pid: Int = 0,
    ): Int {
        if (!hiAppEventEnabled) return -1
        return androidx_compose_ui_arkui_utils_hiAppEventReportScrollJank(
            frameworkName = frameworkName,
            versionCode = versionCode,
            startTimeMillis = startTimeMillis,
            endTimeMillis = endTimeMillis,
            maxFrameTimeMillis = maxFrameTimeMillis,
            maxMissedFrameRate = maxMissedFrameRate,
            totalMissedFrames = totalMissedFrames,
            totalFrames = totalFrames,
            pageName = pageName,
            recentScrollCount = recentScrollCount,
            scrollPhase = scrollPhase,
            pid = pid,
        )
    }

    /**
     * When adaptive [FrameMetricsSnapshot.droppedFrameCount] &gt; 0: if HiTrace output is on, skip (frame path
     * already emits counters); otherwise calls [logAdaptiveDroppedFramesSummaryWhenTraceDisabled]. Never sends
     * `FRAME_DROP` HiAppEvent.
     *
     * @return null when [droppedFrameCount] &lt;= 0; otherwise null after handling (no HiAppEvent code).
     */
    fun reportIfDropped(
        result: FrameMetricsTraceResult,
        domain: String = DEFAULT_DOMAIN,
        eventName: String = DEFAULT_EVENT_NAME,
    ): Int? {
        val dropped = result.snapshot.droppedFrameCount
        if (dropped <= 0) return null
        logAdaptiveDroppedFramesSummaryWhenTraceDisabled(
            traceName = result.traceName,
            controllerId = result.controllerId,
            droppedFrameCount = dropped,
            longFrameCount = result.snapshot.longFrameCount,
            durationMs = result.durationMs,
            avgFps = result.snapshot.avgFps,
            domain = domain,
            eventName = eventName,
        )
        return null
    }
}

