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
import org.jetbrains.skiko.currentNanoTime

/**
 * Lifecycle callbacks for OHOS prefetch requests that hold composition resources.
 *
 * The scheduler checks [isValid] even when no frame budget remains, and calls [cancel] when a
 * request becomes invalid or its owner is disposed. [onFrame] identifies one shared scheduler frame
 * so requests from different containers can share a per-frame work limit.
 */
@InternalComposeUiApi
interface OhosPlatformPrefetchRequest : PlatformPrefetchRequest {
    val isValid: Boolean

    fun onFrame(frameId: Long)

    fun cancel()
}

/** OHOS implementation of the Beta platform prefetch contract. */
@OptIn(InternalComposeUiApi::class)
internal object OhosPlatformPrefetchScheduler {

    private const val LowPriority = 0
    private const val HighPriority = 1
    private val lock = platformLockObject()
    private val queue = mutableListOf<PrefetchTask>()
    private val requestScope = PrefetchRequestScopeImpl()
    private val vsyncIntervalTracker = OhosVsyncIntervalTracker()

    @Volatile
    private var executionScheduled = false
    private var frameStartTimeNanos = 0L

    // Monotonic-clock receipt time of the VSync that drove the currently executing prefetch
    // frame. The per-frame budget deadline is anchored here, not at frameStartTimeNanos (the
    // later dispatch time): anchoring at dispatch grants a full frame interval measured from
    // after the frame's own work already ran, i.e. over-grants by exactly the frame's own
    // elapsed time — a gap that compounds as frames get heavier (see 1.9.2's
    // SharedPrefetchTaskScheduler, which capped its budget by frameInterval - elapsed).
    private var frameVsyncReceiptNanos = 0L
    private var lastAcceptedFrameTimeNanos = 0L

    // True for the first accepted frame after the screen has been idle for more than two
    // frame intervals; consumed (and reset) by the next executeRequests() run.
    private var lastFrameWasAfterIdlePeriod = false
    private var frameId = 0L
    private var activeFusionOwnerCount = 0

    @Volatile
    private var frameIntervalNanos = 1_000_000_000L / 60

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
        val enqueued =
            synchronized(lock) {
                if (owner.isDisposed) {
                    false
                } else {
                    val task = PrefetchTask(owner, priority, request)
                    if (priority == HighPriority) queue.add(0, task) else queue.add(task)
                    executionScheduled = true
                    true
                }
            }
        if (enqueued) {
            // A previously queued owner's frame request may be suspended while its page is hidden.
            // Always wake the submitting owner; the platform coalesces its invalidations.
            owner.requestFrame()
        } else {
            (request as? OhosPlatformPrefetchRequest)?.cancel()
        }
    }

    internal fun disposeOwner(owner: OhosPlatformPrefetchSchedulerOwner) {
        val result = synchronized(lock) {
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
            val removedRequests = mutableListOf<PlatformPrefetchRequest>()
            queue.removeAll {
                if (it.owner === owner) {
                    removedRequests.add(it.request)
                    true
                } else {
                    false
                }
            }
            if (queue.isEmpty()) executionScheduled = false
            OwnerDisposalResult(
                removedRequests = removedRequests,
                remainingTaskCount = queue.size,
                ownersToRequestFrame = pendingOwnersLocked(),
            )
        }
        // Cancellation can dispose precomposed content; do not call back while holding the queue
        // lock or before all requests belonging to this owner have been removed.
        result.removedRequests.forEach { (it as? OhosPlatformPrefetchRequest)?.cancel() }
        // The outstanding frame request may have belonged to the disposed owner. Ensure another
        // container can continue draining the shared queue without waiting for new prefetch work.
        result.ownersToRequestFrame.forEach { it.requestFrame() }
        OhosTrace.traceValue(
            "ui",
            "lazy_prefetch",
            "owner_disposed_task_count",
            result.removedRequests.size.toLong(),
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

        // The ArkUI idle notification means this frame's rendering is done and time is left;
        // no recomposition is running, so this is the safest moment to advance the queue.
        // The idle callback arrives on the UI main thread (same thread as executeRequests),
        // so calling synchronously cannot interleave with it, and a queued recomposition
        // cannot slip in between the notification and the drain.
        drainOneIdleRequest()
    }

    /**
     * Executes at most one queued request during a fusion idle notification, with the relaxed
     * idle budget (see [PrefetchRequestScopeImpl.availableTimeNanos]). One request per idle
     * notification keeps the idle time from being monopolized; the rest waits for the next
     * notification or the next frame.
     */
    private fun drainOneIdleRequest() {
        OhosTrace.traceSync("compose:lazy:prefetch:idle_drain") {
            val task = synchronized(lock) { queue.firstOrNull() } ?: return@traceSync
            requestScope.isFrameIdle = true
            val hasMoreWork = runRequest(task)
            requestScope.isFrameIdle = false
            if (!hasMoreWork) {
                synchronized(lock) {
                    if (queue.firstOrNull() === task) queue.removeAt(0) else queue.remove(task)
                }
            } else {
                // The request still holds unfinished (possibly paused) work; make sure it is
                // driven again even if no further idle notification arrives.
                task.owner.requestFrame()
            }
        }
    }

    internal fun onFrame(frameTimeNanos: Long) {
        OhosTrace.traceSync("compose:lazy:prefetch:shared_do_frame") {
            var ownersToRequestFrame = emptyList<OhosPlatformPrefetchSchedulerOwner>()
            val shouldExecute =
                synchronized(lock) {
                    if (!executionScheduled || queue.isEmpty()) {
                        false
                    } else if (
                        frameTimeNanos <= 0L || frameTimeNanos <= lastAcceptedFrameTimeNanos
                    ) {
                        // Every container can report the same native VSync. A later callback must
                        // not reset the shared budget or text batch limit after an earlier drain.
                        // Invalid/stale callbacks do not consume the outstanding frame request.
                        ownersToRequestFrame = pendingOwnersLocked()
                        false
                    } else {
                        // A gap of more than two frame intervals since the last accepted frame
                        // means the screen was idle in between (no rendering happened), so this
                        // prefetch-driven frame carries no rendering pressure. The first frame
                        // after such an idle period gets a relaxed budget in executeRequests,
                        // so pending paused precompositions can be finished (and their window
                        // closed) while no recomposition can race with them.
                        lastFrameWasAfterIdlePeriod =
                            lastAcceptedFrameTimeNanos > 0L &&
                                frameTimeNanos - lastAcceptedFrameTimeNanos > 2 * frameIntervalNanos
                        lastAcceptedFrameTimeNanos = frameTimeNanos
                        executionScheduled = false
                        true
                    }
                }
            if (!shouldExecute) {
                ownersToRequestFrame.forEach { it.requestFrame() }
                return@traceSync
            }
            frameId++
            frameIntervalNanos = vsyncIntervalTracker.onVsync(frameTimeNanos)
            // The raw timestamp remains useful for interval estimation, but the trusted fallback
            // deadline must stay in the currentNanoTime clock domain.
            frameVsyncReceiptNanos =
                ChoreographerManager.getLastVsyncReceiptMonotonicNs().takeIf { it > 0L }
                    ?: currentNanoTime()
            frameStartTimeNanos = currentNanoTime()
            LazyPrefetchTrace.point("frame_draw_finished") {
                "frame=$frameId|source=frame_callback|finished=$frameStartTimeNanos|draw_elapsed=0"
            }
            // Execute synchronously in the frame callback, mirroring the iOS scheduler's
            // display-link execution: queueing the drain behind the main dispatcher would let
            // the frame's recomposition run first and hit a still-pending paused
            // precomposition before prefetch gets a chance to close it (b/455589928).
            executeRequests()
        }
    }

    private fun executeRequests() {
        OhosTrace.traceSync("compose:lazy:prefetch:shared_run") {
            val now = currentNanoTime()
            if (requestScope.budgetSource == OhosPrefetchBudgetSource.TrustedVsyncDeadline) {
                // Either this frame follows an idle period (no rendering pressure at all) or the
                // frame callback was severely delayed; both mean relaxed-budget execution is
                // safe. Mirrors the iOS scheduler's draw-idle treatment (Long.MAX_VALUE below).
                // The delay is measured from the VSync receipt: the drain runs synchronously
                // moments after frameStartTimeNanos is taken, so a dispatch-time anchor can
                // never exceed the threshold and would miss a delayed callback.
                requestScope.isFrameIdle =
                    lastFrameWasAfterIdlePeriod ||
                        now > frameVsyncReceiptNanos + 2 * frameIntervalNanos
                // Deadline anchored at the VSync receipt: the budget is the true remaining time
                // of the frame that requested this work, not a full interval from dispatch time.
                requestScope.nextFrameTimeNanos = frameVsyncReceiptNanos + frameIntervalNanos
            } else {
                requestScope.isFrameIdle = false
                requestScope.nextFrameTimeNanos = 0L
            }
            // Consume the marker on every path: while the fusion budget source is active the
            // frame branch above is skipped, and a stale true value would grant a relaxed
            // budget to the first frame after the source switches back to vsync.
            lastFrameWasAfterIdlePeriod = false
            if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) {
                // Anchored at the VSync receipt like the budget above, so the snapshot stays
                // self-consistent (deadline - start = interval); now - frameStartTimeNanos is
                // only microseconds since the drain runs synchronously.
                val realtimeElapsedNanos = max(0L, now - frameVsyncReceiptNanos)
                val dynamicBudgetNanos = max(0L, frameIntervalNanos - realtimeElapsedNanos)
                LazyPrefetchTrace.point("scheduler_frame_snapshot") {
                    "frame=$frameId|start=$frameVsyncReceiptNanos|interval=$frameIntervalNanos|" +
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

            val ownersToRequestFrame =
                synchronized(lock) {
                    executionScheduled = queue.isNotEmpty()
                    pendingOwnersLocked()
                }
            // Any queued owner may be hidden. Request each distinct owner so a visible container
            // can keep the shared queue progressing; native invalidation is already coalesced.
            ownersToRequestFrame.forEach { it.requestFrame() }
            OhosTrace.traceValue("compose:lazy:prefetch:available_time_nanos", 0L)
        }
    }

    private fun runRequest(task: PrefetchTask): Boolean {
        val lifecycleRequest = task.request as? OhosPlatformPrefetchRequest
        if (task.owner.isDisposed || lifecycleRequest?.isValid == false) {
            lifecycleRequest?.cancel()
            return false
        }
        lifecycleRequest?.onFrame(frameId)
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
        val hasMoreWork = OhosTrace.traceSync("compose:lazy:prefetch:execute") {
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

    private fun pendingOwnersLocked(): List<OhosPlatformPrefetchSchedulerOwner> =
        queue.map { it.owner }.distinct()

    private data class OwnerDisposalResult(
        val removedRequests: List<PlatformPrefetchRequest>,
        val remainingTaskCount: Int,
        val ownersToRequestFrame: List<OhosPlatformPrefetchSchedulerOwner>,
    )

    private class PrefetchRequestScopeImpl : PlatformPrefetchRequestScope {
        var isFrameIdle = false
        var nextFrameTimeNanos = 0L
        var lastCalculationNowNanos = 0L
        @Volatile var localDeadlineNanos = 0L
        @Volatile var budgetSource = OhosPrefetchBudgetSource.TrustedVsyncDeadline

        override fun availableTimeNanos(): Long {
            // While the frame is considered idle (idle period just ended, or fusion idle
            // drain) the normal per-frame deadline is ignored, like the iOS scheduler does
            // for draw-idle frames. This lets a paused precomposition finish composing and
            // apply within one execution, closing the cross-frame window during which a
            // concurrent recomposition of the same key would crash SaveableStateHolder.
            // runRequest() resets isFrameIdle after a single request, so the relaxed budget
            // never applies to more than one request per trigger.
            if (isFrameIdle) {
                return Long.MAX_VALUE
            }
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
internal class OhosPlatformPrefetchSchedulerOwner internal constructor(
    private val scheduler: OhosPlatformPrefetchScheduler,
    private val requestFrameCallback: () -> Unit,
) : PlatformPrefetchScheduler {
    @Volatile
    internal var isDisposed = false
    @Volatile
    internal var usesFusionIdleBudget = false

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
