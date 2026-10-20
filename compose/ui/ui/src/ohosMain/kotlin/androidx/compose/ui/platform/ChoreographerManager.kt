/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package androidx.compose.ui.platform

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.interop.OhosTrace
import kotlin.math.max
import org.jetbrains.skiko.currentNanoTime

/**
 * Choreographer singleton manager for the main thread, vsync callbacks are from XComponent.
 */
enum class FrameDrawSource {
    RenderNode,
    Skia,
}

object ChoreographerManager {

    private var curFrameTimeNs = 0L
    private val backingCallbacks1 = ArrayList<FrameCallback>()
    private val backingCallbacks2 = ArrayList<FrameCallback>()
    private var callbacks = backingCallbacks1
    private val backingPrefetchCallbacks1 = ArrayList<FrameCallback>()
    private val backingPrefetchCallbacks2 = ArrayList<FrameCallback>()
    private var prefetchCallbacks = backingPrefetchCallbacks1
    private val lock = platformLockObject()
    private val vsyncObservers = mutableListOf<(Long) -> Unit>()
    private val observersLock = platformLockObject()
    private val prefetchFrameCallbacks = mutableListOf<PrefetchFrameCallback>()

    private var lastVsyncReceiptMonotonicNs = 0L
    private var lastFrameDrawElapsedNs = Long.MAX_VALUE
    private var lastPrefetchDispatchFrameTimeNs = Long.MIN_VALUE
    // region ohos
    private var lastFrameClockDispatchTimeNs = Long.MIN_VALUE
    // endregion

    init {
        // Bridge the neutral FrameRenderTimingHook (used by the Skia pipeline-parallel
        // dispatcher) into the prefetch budget system. The dispatcher stays decoupled
        // from ChoreographerManager; only this wiring site knows the source is Skia.
        FrameRenderTimingHook.setMainThreadRenderWorkFinishedListener { frameId, finishedNs ->
            onFrameMainThreadWorkFinishedForPrefetch(
                source = FrameDrawSource.Skia,
                frameDrawId = frameId,
                mainWorkFinishedNs = finishedNs,
            )
        }
        FrameRenderTimingHook.setRenderFinishedListener { frameId, renderFinishedNs ->
            onFrameRenderFinished(
                source = FrameDrawSource.Skia,
                frameDrawId = frameId,
                renderFinishedNs = renderFinishedNs,
            )
        }
    }

    fun addVsyncObserver(observer: (Long) -> Unit) {
        synchronized(observersLock) { vsyncObservers.add(observer) }
    }

    fun removeVsyncObserver(observer: (Long) -> Unit) {
        synchronized(observersLock) { vsyncObservers.remove(observer) }
    }

    private fun normalizeTimestamp(rawTimestamp: Long): Long {
        var normalized = rawTimestamp
        val fallbackNowNs = max(currentNanoTime(), 1L)
        if (normalized <= 0L) {
            normalized = max(fallbackNowNs, curFrameTimeNs + 1L)
        }
        if (normalized <= curFrameTimeNs) {
            normalized = max(curFrameTimeNs + 1L, fallbackNowNs)
        }
        return normalized
    }

    fun postFrameCallback(callback: FrameCallback) {
        synchronized(lock) {
            if (callback.isPrefetch) {
                prefetchCallbacks.add(callback)
            } else {
                callbacks.add(callback)
            }
        }
    }

    fun removeFrameCallback(callback: FrameCallback) {
        synchronized(lock) {
            if (callback.isPrefetch) {
                prefetchCallbacks.remove(callback)
            } else {
                callbacks.remove(callback)
            }
        }
    }

    fun hasPendingCallbacks(): Boolean {
        synchronized(lock) {
            return callbacks.isNotEmpty() || prefetchCallbacks.isNotEmpty()
        }
    }

    // region ohos
    /**
     * Returns whether the current VSync dispatched a platform frame-clock awaiter, or another such
     * awaiter is queued for the next VSync. Ordinary dispatcher, snapshot and reporting callbacks
     * are deliberately excluded: they are work, but they do not prove continuous motion. Keeping
     * the just-dispatched signal for this VSync also provides the one-frame Fusion fallback while
     * a resumed coroutine is waiting to register its next frame awaiter.
     */
    internal fun hasFrameClockActivity(): Boolean = synchronized(lock) {
        lastFrameClockDispatchTimeNs == curFrameTimeNs || callbacks.any { it.isFrameClockAwaiter }
    }
    // endregion

    fun onVsync(timestamp: Long): Long {
        val normalizedTimestamp = normalizeTimestamp(timestamp)
        if (curFrameTimeNs == normalizedTimestamp && !hasPendingCallbacks()) {
            return normalizedTimestamp
        }
        curFrameTimeNs = normalizedTimestamp
        lastVsyncReceiptMonotonicNs = max(currentNanoTime(), 1L)
        lastFrameDrawElapsedNs = Long.MAX_VALUE
        lastPrefetchDispatchFrameTimeNs = Long.MIN_VALUE
        val observers = synchronized(observersLock) { vsyncObservers.toList() }
        observers.forEach { it(normalizedTimestamp) }

        val list = synchronized(lock) {
            val current = callbacks
            callbacks = if (callbacks === backingCallbacks1) backingCallbacks2 else backingCallbacks1
            // region ohos
            lastFrameClockDispatchTimeNs = if (current.any { it.isFrameClockAwaiter }) {
                normalizedTimestamp
            } else {
                Long.MIN_VALUE
            }
            // endregion
            current
        }
        list.forEach { it.doFrame(normalizedTimestamp) }
        list.clear()
        return normalizedTimestamp
    }

    fun onRenderNodeRedrawFinished(renderNodeId: Int) {
        onFrameDrawFinished(FrameDrawSource.RenderNode, renderNodeId.toLong())
    }

    fun onFrameDrawFinished(source: FrameDrawSource, frameDrawId: Long) {
        onFrameDrawFinished(
            source = source,
            frameDrawId = frameDrawId,
            drawFinishedNs = currentNanoTime()
        )
    }

    fun onFrameDrawFinished(source: FrameDrawSource, frameDrawId: Long, drawFinishedNs: Long) {
        updateFrameDrawFinishedStats(
            source = source,
            frameDrawId = frameDrawId,
            drawFinishedNs = drawFinishedNs,
        )
        dispatchPrefetchCallbacks()
    }

    fun onFrameMainThreadWorkFinishedForPrefetch(
        source: FrameDrawSource,
        frameDrawId: Long,
        mainWorkFinishedNs: Long
    ) {
        updateFrameDrawFinishedStats(
            source = source,
            frameDrawId = frameDrawId,
            drawFinishedNs = mainWorkFinishedNs,
        )
        dispatchPrefetchCallbacks()
    }

    fun onFrameRenderFinished(source: FrameDrawSource, frameDrawId: Long, renderFinishedNs: Long) {
        updateFrameDrawFinishedStats(
            source = source,
            frameDrawId = frameDrawId,
            drawFinishedNs = renderFinishedNs,
        )
    }

    private fun updateFrameDrawFinishedStats(
        source: FrameDrawSource,
        frameDrawId: Long,
        drawFinishedNs: Long,
    ) {
        val finishedNs = max(drawFinishedNs, lastVsyncReceiptMonotonicNs)
        if (lastVsyncReceiptMonotonicNs <= 0L) {
            lastVsyncReceiptMonotonicNs = finishedNs
        }
        if (curFrameTimeNs <= 0L) {
            curFrameTimeNs = finishedNs
        }
        lastFrameDrawElapsedNs =
            if (lastVsyncReceiptMonotonicNs > 0L) {
                max(0L, finishedNs - lastVsyncReceiptMonotonicNs)
            } else {
                0L
            }
    }

    private fun dispatchPrefetchCallbacks() {
        val list = synchronized(lock) {
            if (lastPrefetchDispatchFrameTimeNs == curFrameTimeNs) {
                return
            }
            lastPrefetchDispatchFrameTimeNs = curFrameTimeNs
            val current = prefetchCallbacks
            prefetchCallbacks =
                if (prefetchCallbacks === backingPrefetchCallbacks1) {
                    backingPrefetchCallbacks2
                } else {
                    backingPrefetchCallbacks1
                }
            current
        }
        if (list.isEmpty()) return
        list.forEach { callback ->
            callback.doFrame(curFrameTimeNs)
        }
        list.clear()
    }

    fun getCurFrameTimeNs(): Long = curFrameTimeNs

    /**
     * Monotonic-clock timestamp of the most recent VSync receipt. Prefetch budgeting anchors its
     * per-frame deadline here (receipt + one interval), not at the later moment the prefetch
     * callback is dispatched, so the granted budget is the frame's true remaining time rather
     * than a full interval granted after the frame's own work already consumed most of it.
     */
    fun getLastVsyncReceiptMonotonicNs(): Long = synchronized(lock) { lastVsyncReceiptMonotonicNs }

    fun getLastFrameDrawElapsedNs(): Long = lastFrameDrawElapsedNs

    fun registerPrefetchFrameCallback(callback: PrefetchFrameCallback) {
        synchronized(lock) { prefetchFrameCallbacks.add(callback) }
    }

    fun removePrefetchFrameCallback(callback: PrefetchFrameCallback) {
        synchronized(lock) { prefetchFrameCallbacks.remove(callback) }
    }

    fun onFusionFrameIdle(timeLeft: Long) {
        if (timeLeft <= 0L) {
            OhosTrace.tracePoint("compose:lazy:prefetch:invalid_idle_budget", timeLeft)
            return
        }
        val now = currentNanoTime()
        if (now > Long.MAX_VALUE - timeLeft) {
            OhosTrace.tracePoint("compose:lazy:prefetch:idle_overflow", now)
            return
        }
        val deadline = now + timeLeft
        val timing = PrefetchFrameTiming(
            frameSequence = curFrameTimeNs,
            localDeadlineNs = deadline,
            budgetSource = PrefetchBudgetSource.ArkUiIdleTimeLeft,
        )
        val callbacks = synchronized(lock) { prefetchFrameCallbacks.toList() }
        callbacks.forEach { it.doPrefetchFrame(timing) }
    }
}
