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
import kotlin.concurrent.Volatile
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.skiko.currentNanoTime

/** OHOS implementation of the Beta platform prefetch contract. */
@OptIn(InternalComposeUiApi::class)
internal object OhosPlatformPrefetchScheduler {

    private const val LowPriority = 0
    private const val HighPriority = 1
    private val lock = platformLockObject()
    private val queue = mutableListOf<PrefetchTask>()
    private val coroutineScope = CoroutineScope(Dispatchers.Main)
    private val requestScope = PrefetchRequestScopeImpl()
    private val vsyncIntervalTracker = OhosVsyncIntervalTracker()

    @Volatile private var executionScheduled = false
    private var frameStartTimeNanos = 0L
    private var frameId = 0L
    private var activeFusionOwnerCount = 0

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
                if (owner.usesFusionIdleBudget) {
                    owner.usesFusionIdleBudget = false
                    activeFusionOwnerCount = max(0, activeFusionOwnerCount - 1)
                    if (activeFusionOwnerCount == 0) {
                        requestScope.budgetSource = OhosPrefetchBudgetSource.TrustedVsyncDeadline
                        requestScope.localDeadlineNanos = 0L
                    }
                }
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

    internal fun useFusionIdleBudget(owner: OhosPlatformPrefetchSchedulerOwner) {
        synchronized(lock) {
            if (owner.isDisposed) return
            if (!owner.usesFusionIdleBudget) {
                owner.usesFusionIdleBudget = true
                activeFusionOwnerCount++
            }
            if (requestScope.budgetSource != OhosPrefetchBudgetSource.ArkUiIdleTimeLeft) {
                requestScope.budgetSource = OhosPrefetchBudgetSource.ArkUiIdleTimeLeft
                requestScope.localDeadlineNanos = 0L
            }
        }
    }

    internal fun onFusionFrameIdle(owner: OhosPlatformPrefetchSchedulerOwner, timeLeftNanos: Long) {
        useFusionIdleBudget(owner)
        if (owner.isDisposed) return

        val nowNanos = currentNanoTime()
        val update =
            synchronized(lock) {
                if (owner.isDisposed) return
                resolveFusionIdleDeadline(
                        nowNanos = nowNanos,
                        timeLeftNanos = timeLeftNanos,
                        currentDeadlineNanos = requestScope.localDeadlineNanos,
                    )
                    .also { result ->
                        if (result.status == FusionIdleDeadlineStatus.Updated) {
                            requestScope.localDeadlineNanos = result.deadlineNanos
                        }
                    }
            }
        when (update.status) {
            FusionIdleDeadlineStatus.Updated ->
                OhosTrace.traceValue(
                    "compose:lazy:prefetch:local_deadline_nanos",
                    update.deadlineNanos,
                )
            FusionIdleDeadlineStatus.InvalidBudget -> {
                OhosTrace.traceValue("compose:lazy:prefetch:invalid_idle_budget", timeLeftNanos)
            }
            FusionIdleDeadlineStatus.Overflow -> {
                OhosTrace.traceValue("compose:lazy:prefetch:idle_overflow", nowNanos)
            }
        }
    }

    internal fun onFrame(frameTimeNanos: Long) {
        OhosTrace.traceSync("compose:lazy:prefetch:shared_do_frame") {
            val shouldExecute =
                synchronized(lock) {
                    if (!executionScheduled || queue.isEmpty()) {
                        false
                    } else {
                        executionScheduled = false
                        true
                    }
                }
            if (!shouldExecute) return@traceSync
            frameId++
            frameIntervalNanos = vsyncIntervalTracker.onVsync(frameTimeNanos)
            // The raw timestamp remains useful for interval estimation, but the trusted fallback
            // deadline must stay in the currentNanoTime clock domain.
            frameStartTimeNanos = currentNanoTime()
            LazyPrefetchTrace.point("frame_draw_finished") {
                "frame=$frameId|source=frame_callback|finished=$frameStartTimeNanos|draw_elapsed=0"
            }
            coroutineScope.launch { executeRequests() }
        }
    }

    private fun executeRequests() {
        OhosTrace.traceSync("compose:lazy:prefetch:shared_run") {
            val now = currentNanoTime()
            if (requestScope.budgetSource == OhosPrefetchBudgetSource.TrustedVsyncDeadline) {
                requestScope.isFrameIdle = now > frameStartTimeNanos + 2 * frameIntervalNanos
                requestScope.nextFrameTimeNanos = frameStartTimeNanos + frameIntervalNanos
            } else {
                requestScope.isFrameIdle = false
                requestScope.nextFrameTimeNanos = 0L
            }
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
            OhosTrace.traceValue("compose:lazy:prefetch:available_time_nanos", 0L)
        }
    }

    private fun runRequest(task: PrefetchTask): Boolean {
        if (task.owner.isDisposed) return false
        val availableTimeNanos = requestScope.availableTimeNanos()
        OhosTrace.traceValue("compose:lazy:prefetch:available_time_nanos", availableTimeNanos)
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
            OhosTrace.traceSync("compose:lazy:prefetch:execute") {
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
        @Volatile var localDeadlineNanos = 0L
        @Volatile var budgetSource = OhosPrefetchBudgetSource.TrustedVsyncDeadline

        override fun availableTimeNanos(): Long {
            val calculationNowNanos = currentNanoTime()
            lastCalculationNowNanos = calculationNowNanos
            return calculatePrefetchAvailableTimeNanos(
                budgetSource = budgetSource,
                localDeadlineNanos = localDeadlineNanos,
                trustedDeadlineNanos = nextFrameTimeNanos,
                nowNanos = calculationNowNanos,
            )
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
    @Volatile internal var usesFusionIdleBudget = false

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

    internal fun useFusionIdleBudget() {
        if (!isDisposed) scheduler.useFusionIdleBudget(this)
    }

    internal fun onFusionFrameIdle(timeLeftNanos: Long) {
        if (!isDisposed) scheduler.onFusionFrameIdle(this, timeLeftNanos)
    }

    fun dispose() {
        scheduler.disposeOwner(this)
    }
}

internal enum class OhosPrefetchBudgetSource {
    TrustedVsyncDeadline,
    ArkUiIdleTimeLeft,
}

internal enum class FusionIdleDeadlineStatus {
    Updated,
    InvalidBudget,
    Overflow,
}

internal data class FusionIdleDeadlineUpdate(
    val status: FusionIdleDeadlineStatus,
    val deadlineNanos: Long = 0L,
)

internal fun resolveFusionIdleDeadline(
    nowNanos: Long,
    timeLeftNanos: Long,
    currentDeadlineNanos: Long,
): FusionIdleDeadlineUpdate {
    if (timeLeftNanos <= 0L) {
        return FusionIdleDeadlineUpdate(FusionIdleDeadlineStatus.InvalidBudget)
    }
    if (nowNanos > Long.MAX_VALUE - timeLeftNanos) {
        return FusionIdleDeadlineUpdate(FusionIdleDeadlineStatus.Overflow)
    }
    val candidateDeadlineNanos = nowNanos + timeLeftNanos
    val resolvedDeadlineNanos =
        if (currentDeadlineNanos > nowNanos) {
            min(currentDeadlineNanos, candidateDeadlineNanos)
        } else {
            candidateDeadlineNanos
        }
    return FusionIdleDeadlineUpdate(
        status = FusionIdleDeadlineStatus.Updated,
        deadlineNanos = resolvedDeadlineNanos,
    )
}

internal fun calculatePrefetchAvailableTimeNanos(
    budgetSource: OhosPrefetchBudgetSource,
    localDeadlineNanos: Long,
    trustedDeadlineNanos: Long,
    nowNanos: Long,
): Long =
    when (budgetSource) {
        OhosPrefetchBudgetSource.ArkUiIdleTimeLeft -> max(0L, localDeadlineNanos - nowNanos)
        OhosPrefetchBudgetSource.TrustedVsyncDeadline ->
            max(0L, trustedDeadlineNanos - nowNanos)
    }

internal class OhosVsyncIntervalTracker(
    private val minimumDeltaNanos: Long = 1_000_000L,
    private val maximumDeltaNanos: Long = 1_000_000_000L,
    private val windowSize: Int = 8,
    initialIntervalNanos: Long = 1_000_000_000L / 120L,
) {
    private val recentDeltasNanos = ArrayDeque<Long>()
    private var lastFrameTimeNanos = 0L
    var intervalNanos: Long = initialIntervalNanos
        private set

    fun onVsync(frameTimeNanos: Long): Long {
        if (frameTimeNanos <= 0L) return intervalNanos
        val previousFrameTimeNanos = lastFrameTimeNanos
        if (previousFrameTimeNanos > 0L) {
            val deltaNanos = frameTimeNanos - previousFrameTimeNanos
            if (deltaNanos in minimumDeltaNanos..maximumDeltaNanos) {
                recentDeltasNanos.addLast(deltaNanos)
                while (recentDeltasNanos.size > windowSize) recentDeltasNanos.removeFirst()
                intervalNanos = recentDeltasNanos.minOrNull() ?: intervalNanos
                lastFrameTimeNanos = frameTimeNanos
            } else if (deltaNanos >= minimumDeltaNanos) {
                lastFrameTimeNanos = frameTimeNanos
            }
        } else {
            lastFrameTimeNanos = frameTimeNanos
        }
        return intervalNanos
    }
}
