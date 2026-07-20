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
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_getHarmonyApiVersion
import androidx.compose.ui.graphics.kLog
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.time

/**
 * IR011-style scroll jank: while a [androidx.compose.foundation.gestures.ScrollableState.scroll] block
 * is active, counts VSync gaps strictly greater than 50ms; on the outermost block end, reports
 * `PERFORMANCE` / `OTHER_SCROLL_JANK` when any such gap occurred.
 */
@OptIn(ExperimentalForeignApi::class)
object OhosScrollJankSession {

    /** VSync-to-VSync gap strictly greater than this counts as one missed frame (IR011 50ms rule). */
    private const val SCROLL_JANK_FRAME_GAP_THRESHOLD_NS = 50_000_000L

    private val lock = platformLockObject()

    private var gestureDepth = 0
    private var vsyncObserver: ((Long) -> Unit)? = null
    private var lastVsyncNs = 0L
    private var totalFramesInGesture = 0L
    private var missedOver50ms = 0
    private var maxIntervalNs = 0L
    private var gestureStartEpochMicros = 0L

    /** Scroll sessions ended since the last successful jank HiAppEvent (including the current one when reporting). */
    private var scrollEndedSinceLastJankReport = 0

    @Suppress("UNUSED_PARAMETER")
    fun onScrollGestureBlockEntered(scrollPriorityOrdinal: Int, scrollBlockKindOrdinal: Int) {
        synchronized(lock) {
            if (gestureDepth == 0) {
                beginGestureLocked()
            }
            gestureDepth++
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun onScrollGestureBlockExited(scrollPriorityOrdinal: Int, scrollBlockKindOrdinal: Int) {
        synchronized(lock) {
            if (gestureDepth <= 0) return
            gestureDepth--
            if (gestureDepth == 0) {
                endGestureLocked()
            }
        }
    }

    private fun epochMicrosWall(): Long = time(null).toLong() * 1_000_000L

    /**
     * [ScrollJankPageNameRegistry.userPageName] when set (via [TrackOhosScrollJankPageName] / [RememberOhosScrollJankPageName]);
     * otherwise `controller:{id}` from the active Compose scene.
     */
    private fun resolvedPageNameForHiAppEvent(): String {
        val user = ScrollJankPageNameRegistry.userPageName.trim()
        if (user.isNotEmpty()) return user
        val cid = ScrollJankPageNameRegistry.controllerId.trim()
        return if (cid.isNotEmpty()) "controller:$cid" else ""
    }

    private fun beginGestureLocked() {
        gestureStartEpochMicros = epochMicrosWall()
        lastVsyncNs = 0L
        totalFramesInGesture = 0L
        missedOver50ms = 0
        maxIntervalNs = 0L

        val obs: (Long) -> Unit = { timestampNs ->
            synchronized(lock) {
                if (gestureDepth <= 0) return@synchronized
                if (lastVsyncNs > 0L) {
                    val intervalNs = timestampNs - lastVsyncNs
                    if (intervalNs >= FRAME_METRICS_PAUSE_THRESHOLD_NS) {
                        lastVsyncNs = timestampNs
                        return@synchronized
                    }
                    totalFramesInGesture++
                    if (intervalNs > maxIntervalNs) maxIntervalNs = intervalNs
                    if (intervalNs > SCROLL_JANK_FRAME_GAP_THRESHOLD_NS) {
                        missedOver50ms++
                    }
                }
                lastVsyncNs = timestampNs
            }
        }
        vsyncObserver = obs
        ChoreographerManager.addVsyncObserver(obs)
    }

    private fun endGestureLocked() {
        scrollEndedSinceLastJankReport++
        val obs = vsyncObserver
        if (obs != null) {
            ChoreographerManager.removeVsyncObserver(obs)
            vsyncObserver = null
        }
        val endMicros = epochMicrosWall()
        val missed = missedOver50ms
        val totalFrames = totalFramesInGesture.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val recentCount = scrollEndedSinceLastJankReport
        val maxNs = maxIntervalNs

        if (missed <= 0) {
            return
        }
        if (!OhosPerformanceRadarReporter.hiAppEventEnabled) {
            return
        }

        scrollEndedSinceLastJankReport = 0

        val maxFrameTimeMicros = maxNs / 1000L
        val maxMissedFrameRate =
            if (maxNs > 0L) {
                (1_000_000_000L / maxNs).toInt().coerceIn(1, 240)
            } else {
                0
            }
        val versionCode = androidx_compose_ui_arkui_utils_getHarmonyApiVersion()
        val pageName = resolvedPageNameForHiAppEvent()
        val rc = OhosPerformanceRadarReporter.reportScrollJank(
            frameworkName = "CMP",
            versionCode = versionCode,
            startTimeMicros = gestureStartEpochMicros,
            endTimeMicros = endMicros,
            maxFrameTimeMicros = maxFrameTimeMicros,
            maxMissedFrameRate = maxMissedFrameRate,
            totalMissedFrames = missed,
            totalFrames = totalFrames,
            pageName = pageName,
            recentScrollCount = recentCount,
            pid = 0,
        )
        kLog.d(
            "OhosScrollJankSession",
            "OTHER_SCROLL_JANK rc=$rc pageName=$pageName missed=$missed totalFrames=$totalFrames recentScrollCount=$recentCount"
        )
    }
}
