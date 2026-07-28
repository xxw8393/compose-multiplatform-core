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

    fun createOwner() = OhosPlatformPrefetchSchedulerOwner(this)

    internal fun scheduleHighPriorityPrefetch(
        owner: OhosPlatformPrefetchSchedulerOwner,
        request: PlatformPrefetchRequest,
    ) {
        enqueue(owner, HighPriority, request)
    }

    internal fun scheduleLowPriorityPrefetch(
        owner: OhosPlatformPrefetchSchedulerOwner,
        request: PlatformPrefetchRequest,
    ) {
        enqueue(owner, LowPriority, request)
    }

    private fun enqueue(
        owner: OhosPlatformPrefetchSchedulerOwner,
        priority: Int,
        request: PlatformPrefetchRequest,
    ) {
        synchronized(lock) {
            if (owner.isDisposed) return
            val task = PrefetchTask(owner, priority, request)
            if (priority == HighPriority) queue.add(0, task) else queue.add(task)
            if (!executionScheduled) {
                executionScheduled = true
                ChoreographerManager.postFrameCallback(this)
            }
        }
    }

    internal fun disposeOwner(owner: OhosPlatformPrefetchSchedulerOwner) {
        val result = synchronized(lock) {
            if (owner.isDisposed) return
            owner.isDisposed = true
            val queueSizeBefore = queue.size
            queue.removeAll { it.owner === owner }
            val removeFrameCallback = queue.isEmpty() && executionScheduled
            if (removeFrameCallback) executionScheduled = false
            OwnerDisposalResult(
                removedTaskCount = queueSizeBefore - queue.size,
                remainingTaskCount = queue.size,
                removeFrameCallback = removeFrameCallback,
            )
        }
        if (result.removeFrameCallback) {
            ChoreographerManager.removeFrameCallback(this)
        }
        OhosTrace.traceValue(
            "ui",
            "lazy_prefetch",
            "owner_disposed_task_count",
            result.removedTaskCount.toLong(),
            "count",
        )
        OhosTrace.traceValue(
            "ui",
            "lazy_prefetch",
            "queue_size",
            result.remainingTaskCount.toLong(),
            "count",
        )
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
                needsAnotherFrame = runRequest(task)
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

    private fun runRequest(task: PrefetchTask): Boolean {
        if (task.owner.isDisposed) return false
        if (requestScope.availableTimeNanos() <= 0L) return true
        val hasMoreWork = trace("compose:lazy:prefetch:ohos") {
            with(task.request) { requestScope.execute() }
        }
        requestScope.isFrameIdle = false
        return hasMoreWork && !task.owner.isDisposed
    }

    private data class PrefetchTask(
        val owner: OhosPlatformPrefetchSchedulerOwner,
        val priority: Int,
        val request: PlatformPrefetchRequest,
    )

    private data class OwnerDisposalResult(
        val removedTaskCount: Int,
        val remainingTaskCount: Int,
        val removeFrameCallback: Boolean,
    )

    private class PrefetchRequestScopeImpl : PlatformPrefetchRequestScope {
        var isFrameIdle = false
        var nextFrameTimeNanos = 0L

        override fun availableTimeNanos(): Long =
            if (isFrameIdle) Long.MAX_VALUE
            else max(0L, nextFrameTimeNanos - currentNanoTime())
    }
}

@OptIn(InternalComposeUiApi::class)
internal class OhosPlatformPrefetchSchedulerOwner internal constructor(
    private val scheduler: OhosPlatformPrefetchScheduler,
) : PlatformPrefetchScheduler {
    @Volatile
    internal var isDisposed = false

    override fun scheduleHighPriorityPrefetch(request: PlatformPrefetchRequest) {
        scheduler.scheduleHighPriorityPrefetch(this, request)
    }

    override fun scheduleLowPriorityPrefetch(request: PlatformPrefetchRequest) {
        scheduler.scheduleLowPriorityPrefetch(this, request)
    }

    fun dispose() {
        scheduler.disposeOwner(this)
    }
}
