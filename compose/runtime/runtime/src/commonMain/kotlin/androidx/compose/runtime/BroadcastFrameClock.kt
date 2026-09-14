/*
 * Copyright 2021 The Android Open Source Project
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

package androidx.compose.runtime

import androidx.compose.runtime.internal.AwaiterQueue
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * A simple frame clock.
 *
 * This implementation is intended for low-contention environments involving low total numbers of
 * threads in a pool on the order of ~number of CPU cores available for UI recomposition work, while
 * avoiding additional allocation where possible.
 *
 * [onNewAwaiters] will be invoked whenever the number of awaiters has changed from 0 to 1. If
 * [onNewAwaiters] **fails** by throwing an exception it will permanently fail this
 * [BroadcastFrameClock]; all current and future awaiters will resume with the thrown exception.
 */
public class BroadcastFrameClock(private val onNewAwaiters: (() -> Unit)? = null) :
    MonotonicFrameClock {

    public companion object {
        /**
         * When true, each [withFrameNanos] registration captures a stack trace for
         * [debugFormatAwaiterRegistrationStacks]. Platform debug builds only; default false.
         */
        public var debugCaptureRegistrationStacks: Boolean = false
    }

    private class FrameAwaiter<R>(onFrame: (Long) -> R, continuation: CancellableContinuation<R>) :
        AwaiterQueue.Awaiter() {

        private var continuation: CancellableContinuation<R>? = continuation
        private var onFrame: ((Long) -> R)? = onFrame
        var registrationStack: String? = null

        override fun cancel() {
            onFrame = null
            continuation = null
            registrationStack = null
        }

        override fun resumeWithException(exception: Throwable) {
            continuation?.resumeWithException(exception)
        }

        fun resume(timeNanos: Long) {
            val onFrame = onFrame ?: return
            continuation?.resumeWith(runCatching { onFrame(timeNanos) })
        }
    }

    private val queue = AwaiterQueue<FrameAwaiter<*>>()

    /** `true` if there are any callers of [withFrameNanos] awaiting to run for a pending frame. */
    public val hasAwaiters: Boolean
        get() = queue.hasAwaiters

    //region ohos
    /**
     * Debug helper: formatted registration stacks for current awaiters.
     * Empty when [debugCaptureRegistrationStacks] is false or there are no awaiters.
     * Platform diagnostics only; not an application API.
     */
    public fun debugFormatAwaiterRegistrationStacks(maxEntries: Int = 6): String {
        if (!debugCaptureRegistrationStacks) return ""
        val result = StringBuilder()
        var logged = 0
        val awaiterCount =
            queue.inspectAwaiters(maxEntries) { awaiter ->
                val stack = awaiter.registrationStack
                if (stack != null) {
                    result.append("--- awaiter #").append(logged).append(" ---\n").append(stack)
                    logged++
                }
            }
        if (awaiterCount > maxEntries) {
            result.append("... and ").append(awaiterCount - maxEntries).append(" more awaiter(s)\n")
        }
        if (logged == 0 && awaiterCount > 0) {
            result
                .append("awaiterCount=")
                .append(awaiterCount)
                .append(" (stacks not captured; enable debugCaptureRegistrationStacks)\n")
        }
        return result.toString()
    }

    //endregion
    /**
     * Send a frame for time [timeNanos] to all current callers of [withFrameNanos]. The `onFrame`
     * callback for each caller is invoked synchronously during the call to [sendFrame].
     */
    public fun sendFrame(timeNanos: Long) {
        queue.flushAndDispatchAwaiters { awaiter -> awaiter.resume(timeNanos) }
    }

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
        suspendCancellableCoroutine { co ->
            val awaiter = FrameAwaiter(onFrame, co)
            if (debugCaptureRegistrationStacks) {
                awaiter.registrationStack = Throwable().stackTraceToString()
            }
            val cancellationHandle = queue.addAwaiter(awaiter, onNewAwaiters)
            co.invokeOnCancellation { cancellationHandle.cancel() }
        }

    /**
     * Permanently cancel this [BroadcastFrameClock] and cancel all current and future awaiters with
     * [cancellationException].
     */
    public fun cancel(
        cancellationException: CancellationException = CancellationException("clock cancelled")
    ) {
        queue.fail(cancellationException)
    }
}
