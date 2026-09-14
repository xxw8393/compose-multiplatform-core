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
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.gettimeofday
import platform.posix.timeval

/**
 * IR011-style scroll jank: while a [androidx.compose.foundation.gestures.ScrollableState.scroll] block
 * is active, counts VSync gaps strictly greater than 50ms; on the outermost block end, reports
 * `PERFORMANCE` / `OTHER_SCROLL_JANK` when any such gap occurred. Each report includes
 * [resolveScrollJankPhase] (`user_input` vs `velocity_fling`, etc.) from the outermost block's
 * [ScrollGesturePerformanceHook] ordinals captured at session start.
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
    private var gestureStartEpochMillis = 0L
    private var gestureBlockKindOrdinal = ScrollGesturePerformanceHook.BLOCK_KIND_UNSPECIFIED
    private var gestureScrollPriorityOrdinal = 0

    /** Scroll sessions ended since the last successful jank HiAppEvent (including the current one when reporting). */
    private var scrollEndedSinceLastJankReport = 0

    fun onScrollGestureBlockEntered(scrollPriorityOrdinal: Int, scrollBlockKindOrdinal: Int) {
        synchronized(lock) {
            if (gestureDepth == 0) {
                gestureBlockKindOrdinal = scrollBlockKindOrdinal
                gestureScrollPriorityOrdinal = scrollPriorityOrdinal
                beginGestureLocked()
            }
            gestureDepth++
        }
    }

    fun onScrollGestureBlockExited(
        @Suppress("UNUSED_PARAMETER") scrollPriorityOrdinal: Int,
        @Suppress("UNUSED_PARAMETER") scrollBlockKindOrdinal: Int,
    ) {
        val report = synchronized(lock) {
            if (gestureDepth <= 0) return
            gestureDepth--
            if (gestureDepth == 0) {
                endGestureLockedAndPrepareReport()
            } else {
                null
            }
        }
        report?.let(OhosScrollJankReporter::enqueue)
    }

    private fun epochMillisWall(): Long = memScoped {
        val tv = alloc<timeval>()
        gettimeofday(tv.ptr, null)
        tv.tv_sec * 1000L + tv.tv_usec / 1000L
    }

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
        gestureStartEpochMillis = epochMillisWall()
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

    /**
     * Tear down gesture observers and snapshot metrics. Must run under [lock]; does not call native code.
     */
    private fun endGestureLockedAndPrepareReport(): ScrollJankReport? {
        scrollEndedSinceLastJankReport++
        val obs = vsyncObserver
        if (obs != null) {
            ChoreographerManager.removeVsyncObserver(obs)
            vsyncObserver = null
        }
        val endMillis = epochMillisWall()
        val missed = missedOver50ms
        val totalFrames = totalFramesInGesture.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val recentCount = scrollEndedSinceLastJankReport
        val maxNs = maxIntervalNs

        if (missed <= 0) {
            return null
        }
        if (!OhosPerformanceRadarReporter.hiAppEventEnabled) {
            return null
        }

        scrollEndedSinceLastJankReport = 0

        val maxFrameTimeMillis = maxNs / 1_000_000L
        val maxMissedFrameRate =
            if (maxNs > 0L) {
                (1_000_000_000L / maxNs).toInt().coerceIn(1, 240)
            } else {
                0
            }
        return ScrollJankReport(
            startTimeMillis = gestureStartEpochMillis,
            endTimeMillis = endMillis,
            maxFrameTimeMillis = maxFrameTimeMillis,
            maxMissedFrameRate = maxMissedFrameRate,
            totalMissedFrames = missed,
            totalFrames = totalFrames,
            pageName = resolvedPageNameForHiAppEvent(),
            recentScrollCount = recentCount,
            scrollPhase = resolveScrollJankPhase(gestureBlockKindOrdinal, gestureScrollPriorityOrdinal),
        )
    }
}

/** [androidx.compose.foundation.MutatePriority.UserInput.ordinal] — finger-drag scroll blocks. */
private const val SCROLL_PRIORITY_USER_INPUT = 1

/**
 * Human-readable scroll phase for Performance Radar (`OTHER_SCROLL_JANK` → `scrollPhase`).
 * [scrollBlockKindOrdinal] from [ScrollGesturePerformanceHook]; [scrollPriorityOrdinal] from
 * [androidx.compose.foundation.MutatePriority.ordinal] when block kind is unspecified.
 */
internal fun resolveScrollJankPhase(scrollBlockKindOrdinal: Int, scrollPriorityOrdinal: Int): String =
    when (scrollBlockKindOrdinal) {
        ScrollGesturePerformanceHook.BLOCK_KIND_VELOCITY_FLING -> "velocity_fling"
        ScrollGesturePerformanceHook.BLOCK_KIND_SEMANTICS_ANIMATED -> "semantics_animated"
        else ->
            if (scrollPriorityOrdinal == SCROLL_PRIORITY_USER_INPUT) {
                "user_input"
            } else {
                "scroll_other"
            }
    }
