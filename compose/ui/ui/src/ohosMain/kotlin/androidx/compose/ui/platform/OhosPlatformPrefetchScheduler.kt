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
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.util.trace
import kotlin.concurrent.Volatile
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.skiko.currentNanoTime

/** OHOS implementation of the Beta platform prefetch contract. */
@OptIn(InternalComposeUiApi::class)
internal object OhosPlatformPrefetchScheduler :
    PlatformPrefetchScheduler,
    FrameCallback {

    private const val LowPriority = 0
    private const val HighPriority = 1
    private val frameIntervalRangeNs = 8_333_333L..1_000_000_000L

    private val lock = platformLockObject()
    private val queue = mutableListOf<PrefetchTask>()
    private val coroutineScope = CoroutineScope(Dispatchers.Main)
    private val requestScope = PrefetchRequestScopeImpl()

    @Volatile
    private var executionScheduled = false
    private var frameStartTimeNanos = 0L
    private var lastFrameTimeNanos = 0L

    @Volatile
    private var frameIntervalNanos = 1_000_000_000L / 60

    override fun scheduleHighPriorityPrefetch(request: PlatformPrefetchRequest) {
        enqueue(HighPriority, request)
    }

    override fun scheduleLowPriorityPrefetch(request: PlatformPrefetchRequest) {
        enqueue(LowPriority, request)
    }

    private fun enqueue(priority: Int, request: PlatformPrefetchRequest) {
        synchronized(lock) {
            val task = PrefetchTask(priority, request)
            if (priority == HighPriority) queue.add(0, task) else queue.add(task)
            if (!executionScheduled) {
                executionScheduled = true
                ChoreographerManager.postFrameCallback(this)
            }
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (lastFrameTimeNanos > 0L) {
            val delta = frameTimeNanos - lastFrameTimeNanos
            if (delta in frameIntervalRangeNs) frameIntervalNanos = delta
        }
        lastFrameTimeNanos = frameTimeNanos
        frameStartTimeNanos = frameTimeNanos
        coroutineScope.launch { executeRequests() }
    }

    private fun executeRequests() {
        OhosTrace.traceSync("ui", "lazy_prefetch", "execute_requests") {
            val now = currentNanoTime()
            requestScope.isFrameIdle = now > frameStartTimeNanos + 2 * frameIntervalNanos
            requestScope.nextFrameTimeNanos = frameStartTimeNanos + frameIntervalNanos

            var needsAnotherFrame = false
            while (true) {
                val task = synchronized(lock) { queue.firstOrNull() } ?: break
                needsAnotherFrame = runRequest(task.request)
                if (needsAnotherFrame) break
                synchronized(lock) {
                    if (queue.firstOrNull() === task) queue.removeAt(0) else queue.remove(task)
                }
            }

            synchronized(lock) {
                if (needsAnotherFrame && queue.isNotEmpty()) {
                    ChoreographerManager.postFrameCallback(this)
                } else {
                    executionScheduled = false
                    if (queue.isNotEmpty()) {
                        executionScheduled = true
                        ChoreographerManager.postFrameCallback(this)
                    }
                }
            }
        }
    }

    private fun runRequest(request: PlatformPrefetchRequest): Boolean {
        if (requestScope.availableTimeNanos() <= 0L) return true
        val hasMoreWork = trace("compose:lazy:prefetch:ohos") {
            with(request) { requestScope.execute() }
        }
        requestScope.isFrameIdle = false
        return hasMoreWork
    }

    private data class PrefetchTask(
        val priority: Int,
        val request: PlatformPrefetchRequest,
    )

    private class PrefetchRequestScopeImpl : PlatformPrefetchRequestScope {
        var isFrameIdle = false
        var nextFrameTimeNanos = 0L

        override fun availableTimeNanos(): Long =
            if (isFrameIdle) Long.MAX_VALUE
            else max(0L, nextFrameTimeNanos - currentNanoTime())
    }
}
