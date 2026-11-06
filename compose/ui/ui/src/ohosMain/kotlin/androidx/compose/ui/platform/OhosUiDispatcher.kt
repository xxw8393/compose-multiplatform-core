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

package androidx.compose.ui.platform

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.native.concurrent.ThreadLocal
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Per-thread depth while `OhosUiDispatcher` runs its trampoline / vsync frame callback. Must be
 * file-level [ThreadLocal] (Kotlin/Native does not allow @ThreadLocal on companion).
 */
@ThreadLocal private var ohosUiDispatcherDispatchLoopDepth: Int = 0

/**
 * Ported from AndroidUiDispatcher.
 *
 * This dispatcher handles events using both Handler.post and Choreographer.postFrameCallback. It
 * processes tasks whenever the first callback occurs (either onFrame or run), ensuring tasks are
 * executed as early as possible within a frame.
 *
 * Implements [MonotonicFrameClock] to ensure [withFrameNanos] can drive [ChoreographerManager] for
 * frame-based animations while the page is active.
 */
class OhosUiDispatcher
private constructor(val choreographer: Choreographer, private val handler: Handler) :
    CoroutineDispatcher(), MonotonicFrameClock {

    override val key: CoroutineContext.Key<*>
        get() = ContinuationInterceptor

    @Suppress("UNCHECKED_CAST")
    override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? {
        if (key === MonotonicFrameClock) return this as E
        return super<CoroutineDispatcher>.get(key)
    }

    override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R): R {
        return operation(super<CoroutineDispatcher>.fold(initial, operation), this)
    }

    override fun minusKey(key: CoroutineContext.Key<*>): CoroutineContext {
        if (key === MonotonicFrameClock) return EmptyCoroutineContext
        return super<CoroutineDispatcher>.minusKey(key)
    }

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        return suspendCancellableCoroutine { continuation ->
            val callback =
                object : FrameCallback {
                    // region ohos
                    override val isFrameClockAwaiter: Boolean = true

                    // endregion

                    override fun doFrame(frameTimeNanos: Long) {
                        // region ohos
                        if (!continuation.isActive) return
                        // endregion
                        continuation.resume(onFrame(frameTimeNanos))
                    }
                }
            choreographer.postFrameCallback(callback)
            // region ohos
            continuation.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
            // endregion
        }
    }

    // Guards all properties in this class
    private val lock = platformLockObject()

    private val toRunTrampolined = ArrayDeque<CoroutineDispatcherTask>()
    private var toRunOnFrame = mutableListOf<FrameCallback>()
    private var spareToRunOnFrame = mutableListOf<FrameCallback>()
    private var scheduledTrampolineDispatch = false
    private var scheduledFrameDispatch = false

    /**
     * Per-thread depth while [dispatchCallback] is executing (see file-level
     * `ohosUiDispatcherDispatchLoopDepth`). A process-wide counter is wrong: Ace accessibility
     * hover runs on another thread; if that thread saw "already inside loop", [isDispatchNeeded]
     * would be false and Compose would run off-thread (SIGSEGV).
     */
    override fun isDispatchNeeded(context: CoroutineContext): Boolean {
        // region OHOS
        // FrameRecomposer can be created from inside this dispatch loop. GlobalSnapshotManager
        // probes its bare FlushCoroutineDispatcher during registration; treating that probe as
        // immediate would skip the snapshot apply pump and lose draw-only state invalidations.
        return ohosUiDispatcherDispatchLoopDepth == 0 || context is FlushCoroutineDispatcher
        // endregion
    }

    private val dispatchCallback =
        object : FrameCallback, Runnable {
            override fun run() {
                ohosUiDispatcherDispatchLoopDepth++
                var failure: Throwable? = null
                try {
                    performTrampolineDispatch()
                    synchronized(lock) {
                        if (toRunOnFrame.isEmpty()) {
                            choreographer.removeFrameCallback(this)
                            scheduledFrameDispatch = false
                        }
                    }
                } catch (throwable: Throwable) {
                    failure = throwable
                    throw throwable
                } finally {
                    failure?.let { recoverDispatchAfterFailure(ranFromFrameCallback = false, it) }
                    ohosUiDispatcherDispatchLoopDepth--
                }
            }

            override fun doFrame(frameTimeNanos: Long) {
                ohosUiDispatcherDispatchLoopDepth++
                var failure: Throwable? = null
                try {
                    synchronized(lock) { handler.removeCallbacks(this) }
                    performTrampolineDispatch()
                    performFrameDispatch(frameTimeNanos)
                } catch (throwable: Throwable) {
                    failure = throwable
                    throw throwable
                } finally {
                    failure?.let { recoverDispatchAfterFailure(ranFromFrameCallback = true, it) }
                    ohosUiDispatcherDispatchLoopDepth--
                }
            }
        }

    private fun nextTask(): CoroutineDispatcherTask? =
        synchronized(lock) {
            return toRunTrampolined.removeFirstOrNull()
        }

    private fun performTrampolineDispatch() {
        do {
            var task = nextTask()
            while (task != null) {
                task.run()
                task = nextTask()
            }
        } while (
            synchronized(lock) {
                if (toRunTrampolined.isEmpty()) {
                    scheduledTrampolineDispatch = false
                    false
                } else true
            }
        )
    }

    private fun recoverDispatchAfterFailure(ranFromFrameCallback: Boolean, throwable: Throwable) {
        try {
            synchronized(lock) {
                // Remove the callback that lost the Handler/Choreographer race. The callback that
                // ran is either already consumed or still executing and must not cancel itself.
                if (ranFromFrameCallback) {
                    handler.removeCallbacks(dispatchCallback)
                } else {
                    choreographer.removeFrameCallback(dispatchCallback)
                }
                scheduledTrampolineDispatch = false
                scheduledFrameDispatch = false
                if (toRunTrampolined.isNotEmpty() || toRunOnFrame.isNotEmpty()) {
                    scheduleTrampolineDispatchLocked()
                }
            }
        } catch (recoveryFailure: Throwable) {
            try {
                throwable.addSuppressed(recoveryFailure)
            } catch (_: Throwable) {
                // State recovery diagnostics must not replace the original task failure.
            }
        }
    }

    // Must be called with [lock] held.
    private fun scheduleTrampolineDispatchLocked() {
        scheduledTrampolineDispatch = true
        handler.post(dispatchCallback)
        if (!scheduledFrameDispatch) {
            scheduledFrameDispatch = true
            choreographer.postFrameCallback(dispatchCallback)
        }
    }

    private fun performFrameDispatch(frameTimeNanos: Long) {
        val toRun =
            synchronized(lock) {
                if (!scheduledFrameDispatch) return
                scheduledFrameDispatch = false
                val result = toRunOnFrame
                toRunOnFrame = spareToRunOnFrame
                spareToRunOnFrame = result
                result
            }
        for (i in 0 until toRun.size) {
            // This callback will not and must not throw, see AndroidUiFrameClock
            toRun[i].doFrame(frameTimeNanos)
        }
        toRun.clear()
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val task =
            CoroutineDispatcherTask(
                source = "OhosUiDispatcher:trampoline",
                coroutineContext = context,
                block = block,
            )
        synchronized(lock) {
            toRunTrampolined.addLast(task)
            if (!scheduledTrampolineDispatch) {
                scheduleTrampolineDispatchLocked()
            }
        }
    }

    /** Check if the dispatcher has pending tasks or frame callbacks. */
    fun hasPendingTasks(): Boolean {
        synchronized(lock) {
            return toRunTrampolined.isNotEmpty() ||
                toRunOnFrame.isNotEmpty() ||
                scheduledFrameDispatch
        }
    }

    companion object {
        val Main = OhosUiDispatcher(Choreographer(), Handler())
    }
}

class Choreographer {

    fun removeFrameCallback(callback: FrameCallback) {
        ChoreographerManager.removeFrameCallback(callback)
    }

    fun postFrameCallback(callback: FrameCallback) {
        ChoreographerManager.postFrameCallback(callback)
    }
}

class Handler {

    private val lock = platformLockObject()
    private val jobs = mutableMapOf<Runnable, Job>()

    fun removeCallbacks(action: Runnable) {
        val job = synchronized(lock) { jobs.remove(action) }
        job?.cancel(DefaultException.exception)
    }

    fun post(action: Runnable) {
        val job = CoroutineScope(Dispatchers.Main).launch { action.run() }
        synchronized(lock) { jobs[action] = job }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (jobs[action] === job) {
                    jobs.remove(action)
                }
            }
        }
    }
}
