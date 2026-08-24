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
internal object OhosPlatformPrefetchScheduler {

    private const val LowPriority = 0
    private const val HighPriority = 1
    // Accept active-display refresh rates from roughly 120 Hz to 30 Hz. Longer gaps are
    // invalidate-on-demand or dropped-frame intervals and must not inflate the prefetch budget.
    private val frameIntervalRangeNs = 8_000_000L..34_000_000L

    private val lock = platformLockObject()
    private val queue = mutableListOf<PrefetchTask>()
    private val coroutineScope = CoroutineScope(Dispatchers.Main)
    private val requestScope = PrefetchRequestScopeImpl()

    @Volatile private var executionScheduled = false
    private var frameStartTimeNanos = 0L
    private var lastFrameTimeNanos = 0L
    private var frameId = 0L

    @Volatile private var frameIntervalNanos = 1_000_000_000L / 60

    fun createOwner(requestFrame: () -> Unit) =
        OhosPlatformPrefetchSchedulerOwner(this, requestFrame)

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
        val shouldRequestFrame =
            synchronized(lock) {
                if (owner.isDisposed) return
                val task = PrefetchTask(owner, priority, request)
                if (priority == HighPriority) queue.add(0, task) else queue.add(task)
                if (!executionScheduled) {
                    executionScheduled = true
                    true
                } else {
                    false
                }
            }
        if (shouldRequestFrame) owner.requestFrame()
    }

    internal fun disposeOwner(owner: OhosPlatformPrefetchSchedulerOwner) {
        val result =
            synchronized(lock) {
                if (owner.isDisposed) return
                owner.isDisposed = true
                val queueSizeBefore = queue.size
                queue.removeAll { it.owner === owner }
                if (queue.isEmpty()) executionScheduled = false
                OwnerDisposalResult(
                    removedTaskCount = queueSizeBefore - queue.size,
                    remainingTaskCount = queue.size,
                )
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

    internal fun onFrame(frameTimeNanos: Long) {
        val shouldExecute =
            synchronized(lock) {
                if (!executionScheduled || queue.isEmpty()) {
                    false
                } else {
                    executionScheduled = false
                    true
                }
            }
        if (!shouldExecute) return
        frameId++
        if (lastFrameTimeNanos > 0L) {
            val delta = frameTimeNanos - lastFrameTimeNanos
            if (delta in frameIntervalRangeNs) frameIntervalNanos = delta
        }
        lastFrameTimeNanos = frameTimeNanos
        // Fusion frame timestamps use the system VSync time base, while currentNanoTime() is
        // process-relative on Kotlin/Native. Keep the raw timestamp for interval estimation, but
        // calculate the prefetch budget entirely in the currentNanoTime() domain.
        frameStartTimeNanos = currentNanoTime()
        LazyPrefetchTrace.point("frame_draw_finished") {
            "frame=$frameId|source=frame_callback|finished=$frameStartTimeNanos|draw_elapsed=0"
        }
        coroutineScope.launch { executeRequests() }
    }

    private fun executeRequests() {
        OhosTrace.traceSync("ui", "lazy_prefetch", "execute_requests") {
            val now = currentNanoTime()
            requestScope.isFrameIdle = now > frameStartTimeNanos + 2 * frameIntervalNanos
            requestScope.nextFrameTimeNanos = frameStartTimeNanos + frameIntervalNanos
            if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) {
                val realtimeElapsedNanos = max(0L, now - frameStartTimeNanos)
                val dynamicBudgetNanos = max(0L, frameIntervalNanos - realtimeElapsedNanos)
                LazyPrefetchTrace.point("scheduler_frame_snapshot") {
                    "frame=$frameId|start=$frameStartTimeNanos|interval=$frameIntervalNanos|" +
                        "idle=${requestScope.isFrameIdle.asInt()}|reported=0|reported_valid=0|" +
                        "realtime=$realtimeElapsedNanos|realtime_valid=1|" +
                        "resolved=$realtimeElapsedNanos|margin=0|budget=$dynamicBudgetNanos|" +
                        "deadline=${requestScope.nextFrameTimeNanos}"
                }
            }

            var needsAnotherFrame = false
            while (true) {
                val task = synchronized(lock) { queue.firstOrNull() } ?: break
                needsAnotherFrame = runRequest(task)
                if (needsAnotherFrame) break
                synchronized(lock) {
                    if (queue.firstOrNull() === task) queue.removeAt(0) else queue.remove(task)
                }
            }

            val ownerToRequestFrame =
                synchronized(lock) {
                    if (queue.isEmpty()) {
                        executionScheduled = false
                        null
                    } else if (!executionScheduled) {
                        executionScheduled = true
                        queue.first().owner
                    } else {
                        null
                    }
                }
            ownerToRequestFrame?.requestFrame()
        }
    }

    private fun runRequest(task: PrefetchTask): Boolean {
        if (task.owner.isDisposed) return false
        val availableTimeNanos = requestScope.availableTimeNanos()
        if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) {
            val sampleEmitTimeNanos = currentNanoTime()
            LazyPrefetchTrace.point("request_budget_sample") {
                "frame=$frameId|r=${LazyPrefetchTrace.shortId(task.request)}|" +
                    "idle=${requestScope.isFrameIdle.asInt()}|" +
                    "calculation=${requestScope.lastCalculationNowNanos}|" +
                    "emit=$sampleEmitTimeNanos|available=$availableTimeNanos"
            }
        }
        if (availableTimeNanos <= 0L) {
            return true
        }
        val hasMoreWork =
            trace("compose:lazy:prefetch:ohos") {
                LazyPrefetchTrace.withFrame(frameId) {
                    with(task.request) { requestScope.execute() }
                }
            }
        requestScope.isFrameIdle = false
        return hasMoreWork && !task.owner.isDisposed
    }

    private data class PrefetchTask(
        val owner: OhosPlatformPrefetchSchedulerOwner,
        val priority: Int,
        val request: PlatformPrefetchRequest,
    )

    private data class OwnerDisposalResult(val removedTaskCount: Int, val remainingTaskCount: Int)

    private class PrefetchRequestScopeImpl : PlatformPrefetchRequestScope {
        var isFrameIdle = false
        var nextFrameTimeNanos = 0L
        var lastCalculationNowNanos = 0L

        override fun availableTimeNanos(): Long {
            val calculationNowNanos = currentNanoTime()
            lastCalculationNowNanos = calculationNowNanos
            return if (isFrameIdle) {
                Long.MAX_VALUE
            } else {
                max(0L, nextFrameTimeNanos - calculationNowNanos)
            }
        }
    }
}

private fun Boolean.asInt(): Int = if (this) 1 else 0

@OptIn(InternalComposeUiApi::class)
internal class OhosPlatformPrefetchSchedulerOwner
internal constructor(
    private val scheduler: OhosPlatformPrefetchScheduler,
    private val requestFrameCallback: () -> Unit,
) : PlatformPrefetchScheduler {
    @Volatile internal var isDisposed = false

    override fun scheduleHighPriorityPrefetch(request: PlatformPrefetchRequest) {
        scheduler.scheduleHighPriorityPrefetch(this, request)
    }

    override fun scheduleLowPriorityPrefetch(request: PlatformPrefetchRequest) {
        scheduler.scheduleLowPriorityPrefetch(this, request)
    }

    internal fun requestFrame() {
        if (!isDisposed) requestFrameCallback()
    }

    internal fun onFrame(frameTimeNanos: Long) {
        if (!isDisposed) scheduler.onFrame(frameTimeNanos)
    }

    fun dispose() {
        scheduler.disposeOwner(this)
    }
}
