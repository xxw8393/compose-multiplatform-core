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

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package androidx.compose.foundation.lazy.layout

import androidx.annotation.IntRange
import androidx.annotation.VisibleForTesting
import androidx.collection.mutableScatterMapOf
import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.internal.checkPrecondition
import androidx.compose.foundation.internal.requirePrecondition
import androidx.compose.foundation.internal.requirePreconditionNotNull
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState.PrefetchHandle
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState.PrefetchResultScope
import androidx.compose.foundation.text.modifiers.OwnerToken
import androidx.compose.foundation.text.modifiers.TextPreparationCoordinator
import androidx.compose.foundation.text.modifiers.btmEnabled
import androidx.compose.foundation.text.modifiers.withBtmOwner
import androidx.compose.foundation.text.modifiers.withRetainedTextStringSimple
import androidx.compose.foundation.text.modifiers.PrefetchTextNode
import androidx.compose.foundation.text.modifiers.TextPrefetchKey
import androidx.compose.foundation.text.modifiers.TextPrefetchSupport
import androidx.compose.foundation.text.modifiers.TextPrefetchSupport.schedulePrefetchLayoutBatch
import androidx.compose.foundation.text.modifiers.TraversablePrefetchTextNodeKey
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.TraversableNode.Companion.TraverseDescendantsAction
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LazyPrefetchPremeasureTraceContext
import androidx.compose.ui.platform.LazyPrefetchTrace
import androidx.compose.ui.platform.LazyPrefetchTraceContext
import androidx.compose.ui.platform.LazyPrefetchTraceLevel
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.trace
import androidx.compose.ui.util.traceValue
import kotlin.time.TimeSource.Monotonic.markNow

/**
 * State for lazy items prefetching, used by lazy layouts to instruct the prefetcher.
 *
 * @sample androidx.compose.foundation.samples.LazyLayoutPrefetchStateSample
 */
@Suppress("DEPRECATION") // b/420551535
private const val TEXT_PREFETCH_CHUNK_SIZE = 8

@Stable
class LazyLayoutPrefetchState() {

    /**
     * State for lazy items prefetching, used by lazy layouts to instruct the prefetcher.
     *
     * @param prefetchScheduler the [PrefetchScheduler] implementation to use to execute prefetch
     *   requests. If null is provided, the default [PrefetchScheduler] for the platform will be
     *   used.
     * @param onNestedPrefetch a callback which will be invoked when this LazyLayout is prefetched
     *   in context of a parent LazyLayout, giving a chance to recursively prefetch its own
     *   children. See [NestedPrefetchScope].
     */
    @Deprecated("Please use overload without Prefetch Scheduler.")
    @ExperimentalFoundationApi
    constructor(
        prefetchScheduler: PrefetchScheduler? = null,
        onNestedPrefetch: (NestedPrefetchScope.() -> Unit)? = null,
    ) : this() {
        this.prefetchScheduler = prefetchScheduler
        this.onNestedPrefetch = onNestedPrefetch
    }

    /**
     * State for lazy items prefetching, used by lazy layouts to instruct the prefetcher.
     *
     * @param onNestedPrefetch a callback which will be invoked when this LazyLayout is prefetched
     *   in context of a parent LazyLayout, giving a chance to recursively prefetch its own
     *   children. See [NestedPrefetchScope].
     */
    @ExperimentalFoundationApi
    constructor(onNestedPrefetch: (NestedPrefetchScope.() -> Unit)? = null) : this() {
        this.onNestedPrefetch = onNestedPrefetch
    }

    @OptIn(ExperimentalFoundationApi::class)
    internal var prefetchScheduler: PrefetchScheduler? = null
    @OptIn(ExperimentalFoundationApi::class)
    private var onNestedPrefetch: (NestedPrefetchScope.() -> Unit)? = null

    private val prefetchMetrics: PrefetchMetrics = PrefetchMetrics()
    internal var onPrefetchProviderDisposed: (() -> Unit)? = null
    internal var shouldRetainTextStringSimple: ((Int) -> Boolean)? = null

    @OptIn(ExperimentalFoundationApi::class)
    internal var prefetchHandleProvider: PrefetchHandleProvider? = null

    /**
     * The nested prefetch count after collecting and averaging ideal counts for multiple lazy
     * layouts
     */
    internal var realizedNestedPrefetchCount: Int = UnspecifiedNestedPrefetchCount

    /**
     * The ideal nested prefetch count this Lazy Layout would like to have prefetched as part of
     * nested prefetching (e.g. number of visible items)
     */
    internal var idealNestedPrefetchCount = UnspecifiedNestedPrefetchCount

    /** The number of items that were nested prefetched in the most recent nested prefetch pass. */
    internal var lastNumberOfNestedPrefetchItems = 0

    /**
     * Schedules precomposition for the new item. If you also want to premeasure the item please use
     * [schedulePrecompositionAndPremeasure] instead. This function should only be called once per
     * item. If the item has already been composed at the time this request executes, either from a
     * previous call to this function or because the item is already visible, this request should
     * have no meaningful effect.
     *
     * @param index item index to prefetch.
     * @return A [PrefetchHandle] which can be used to control the lifecycle of the prefetch
     *   request. Use [PrefetchHandle.cancel] to cancel the request or [PrefetchHandle.markAsUrgent]
     *   to mark the request as urgent.
     */
    fun schedulePrecomposition(@IntRange(from = 0) index: Int): PrefetchHandle =
        schedulePrecomposition(index, true)

    /**
     * Internal implementation only. Schedules precomposition for the new item. If you also want to
     * premeasure the item please use [schedulePrecompositionAndPremeasure] instead. This function
     * should only be called once per item. If the item has already been composed at the time this
     * request executes, either from a previous call to this function or because the item is already
     * visible, this request should have no meaningful effect.
     *
     * @param index item index to prefetch.
     * @param isHighPriority If this request is high priority. High priority requests are executed
     *   in the order they're scheduled, but will take precedence over low priority requests.
     */
    @OptIn(ExperimentalFoundationApi::class)
    internal fun schedulePrecomposition(index: Int, isHighPriority: Boolean): PrefetchHandle {
        return prefetchHandleProvider?.schedulePrecomposition(
            index,
            isHighPriority,
            prefetchMetrics,
        ) ?: DummyHandle
    }

    /**
     * Schedules precomposition and premeasure for the new item. This should be used instead of
     * [schedulePrecomposition] if you also want to premeasure the item. This function should only
     * be called once per item. If the item has already been composed / measured at the time this
     * request executes, either from a previous call to this function or because the item is already
     * visible, this request should have no meaningful effect.
     *
     * @param index item index to prefetch.
     * @param constraints [Constraints] to use for premeasuring.
     * @param onItemPremeasured This callback is called when the item premeasuring is finished. If
     *   the request is canceled or no measuring is performed this callback won't be called. Use
     *   [PrefetchResultScope.getSize] to get the item's size.
     * @return A [PrefetchHandle] which can be used to control the lifecycle of the prefetch
     *   request. Use [PrefetchHandle.cancel] to cancel the request or [PrefetchHandle.markAsUrgent]
     *   to mark the request as urgent.
     */
    fun schedulePrecompositionAndPremeasure(
        @IntRange(from = 0) index: Int,
        constraints: Constraints,
        onItemPremeasured: (PrefetchResultScope.() -> Unit)? = null,
    ): PrefetchHandle =
        schedulePrecompositionAndPremeasure(index, constraints, true, onItemPremeasured)

    /**
     * Internal implementation only. Schedules precomposition and premeasure for the new item. This
     * should be used instead of [schedulePrecomposition] if you also want to premeasure the item.
     * This function should only be called once per item. If the item has already been composed /
     * measured at the time this request executes, either from a previous call to this function or
     * because the item is already visible, this request should have no meaningful effect.
     *
     * @param index item index to prefetch.
     * @param constraints [Constraints] to use for premeasuring.
     * @param isHighPriority If this request is high priority. High priority requests are executed
     *   in the order they're scheduled, but will take precedence over low priority requests.
     * @param onItemPremeasured This callback is called when the item premeasuring is finished. If
     *   the request is canceled or no measuring is performed this callback won't be called. Use
     *   [PrefetchResultScope.getSize] to get the item's size.
     */
    @OptIn(ExperimentalFoundationApi::class)
    internal fun schedulePrecompositionAndPremeasure(
        index: Int,
        constraints: Constraints,
        isHighPriority: Boolean,
        onItemPremeasured: (PrefetchResultScope.() -> Unit)? = null,
    ): PrefetchHandle {
        return prefetchHandleProvider?.schedulePremeasure(
            index,
            constraints,
            prefetchMetrics,
            isHighPriority,
            onItemPremeasured,
        ) ?: DummyHandle
    }

    @OptIn(ExperimentalFoundationApi::class)
    internal fun scheduleLookahead(index: Int, constraints: Constraints): PrefetchHandle =
        prefetchHandleProvider?.scheduleLookahead(index, constraints, prefetchMetrics) ?: DummyHandle

    @OptIn(ExperimentalFoundationApi::class)
    internal fun collectNestedPrefetchRequests(): List<PrefetchRequest> {
        val onNestedPrefetch = onNestedPrefetch ?: return emptyList()

        return NestedPrefetchScopeImpl(realizedNestedPrefetchCount)
            .run {
                onNestedPrefetch()
                requests
            }
            .also {
                // save the number of nested prefetch items we used
                lastNumberOfNestedPrefetchItems = it.size
            }
    }

    /** A handle to control some aspects of the prefetch request. */
    sealed interface PrefetchHandle {
        /**
         * Notifies the prefetcher that previously scheduled item is no longer needed. If the item
         * was precomposed already it will be disposed.
         */
        fun cancel()

        /**
         * Marks this prefetch request as urgent, which is a way to communicate that the requested
         * item is expected to be needed during the next frame.
         *
         * For urgent requests we can proceed with doing the prefetch even if the available time in
         * the frame is less than we spend on similar prefetch requests on average.
         */
        fun markAsUrgent()
    }

    /**
     * A scope for [schedulePrecompositionAndPremeasure] callbacks. The scope provides additional
     * information about a prefetched item.
     */
    sealed interface PrefetchResultScope {

        /** The amount of placeables composed into this item. */
        val placeablesCount: Int

        /** The index of the prefetched item. */
        val index: Int

        /** Retrieves the latest measured size for a given placeable [placeableIndex] in pixels. */
        fun getSize(@IntRange(from = 0) placeableIndex: Int): IntSize
    }

    @OptIn(ExperimentalFoundationApi::class)
    private inner class NestedPrefetchScopeImpl(override val nestedPrefetchItemCount: Int) :
        NestedPrefetchScope {

        val requests: List<PrefetchRequest>
            get() = _requests

        private val _requests: MutableList<PrefetchRequest> = mutableListOf()

        override fun schedulePrecomposition(index: Int) {
            val prefetchHandleProvider = prefetchHandleProvider ?: return
            _requests.add(
                prefetchHandleProvider.createNestedPrefetchRequest(index, prefetchMetrics)
            )
        }

        override fun schedulePrecompositionAndPremeasure(index: Int, constraints: Constraints) {
            val prefetchHandleProvider = prefetchHandleProvider ?: return
            _requests.add(
                prefetchHandleProvider.createNestedPrefetchRequest(
                    index,
                    constraints,
                    prefetchMetrics,
                )
            )
        }
    }
}

internal object LazyLayoutPrefetchFrameState {
    var textBatchScheduled: Boolean = false

    fun reset() {
        textBatchScheduled = false
    }
}

internal const val UnspecifiedNestedPrefetchCount = -1

/**
 * A scope which allows nested prefetches to be requested for the precomposition of a LazyLayout.
 */
@ExperimentalFoundationApi
sealed interface NestedPrefetchScope {

    /**
     * The projected number of nested items that should be prefetched during a Nested Prefetching of
     * an internal LazyLayout. This will return -1 if a projection isn't available yet. The parent
     * Lazy Layout will use information about an item's content type and number of visible items to
     * calculate the necessary number of items that a child layout will need to prefetch.
     */
    val nestedPrefetchItemCount: Int
        get() = UnspecifiedNestedPrefetchCount

    /**
     * Requests a child index to be prefetched as part of the prefetch of a parent LazyLayout.
     *
     * The prefetch will only do the precomposition for the new item. If you also want to premeasure
     * please use a second overload accepting a [Constraints] param.
     *
     * @param index item index to prefetch.
     */
    @Deprecated(
        "Please use schedulePrecomposition(index) instead",
        level = DeprecationLevel.WARNING,
    )
    fun schedulePrefetch(index: Int) = schedulePrecomposition(index)

    /**
     * Requests a child index to be precomposed as part of the prefetch of a parent LazyLayout.
     *
     * The prefetch will only do the precomposition for the new item. If you also want to premeasure
     * please use [schedulePrecompositionAndPremeasure].
     *
     * @param index item index to prefetch.
     */
    fun schedulePrecomposition(index: Int)

    /**
     * Requests a child index to be prefetched as part of the prefetch of a parent LazyLayout.
     *
     * @param index the index of the child to prefetch.
     * @param constraints [Constraints] to use for premeasuring.
     */
    @Deprecated(
        "Please use schedulePremeasure(index, constraints) instead",
        level = DeprecationLevel.WARNING,
    )
    fun schedulePrefetch(index: Int, constraints: Constraints) =
        schedulePrecompositionAndPremeasure(index, constraints)

    /**
     * Requests a child index to be precomposed and premeasured as part of the prefetch of a parent
     * LazyLayout. If you just want to precompose an item use [schedulePrecomposition] instead.
     *
     * @param index the index of the child to prefetch.
     * @param constraints [Constraints] to use for premeasuring.
     */
    fun schedulePrecompositionAndPremeasure(index: Int, constraints: Constraints)
}

/**
 * [PrefetchMetrics] tracks timings for subcompositions so that they can be used to estimate whether
 * we can fit prefetch work into idle time without delaying the start of the next frame.
 */
internal class PrefetchMetrics {

    /**
     * We keep the overall average numbers and averages for each content type separately. the idea
     * is once we encounter a new content type we don't want to start with no averages, instead we
     * use the overall averages initially until we collected more data.
     */
    fun getAverage(contentType: Any?): Averages {
        val lastUsedAverage = this@PrefetchMetrics.lastUsedAverage
        return if (lastUsedContentType === contentType && lastUsedAverage != null) {
            lastUsedAverage
        } else {
            averagesByContentType
                .getOrPut(contentType) { Averages() }
                .also {
                    this.lastUsedContentType = contentType
                    this.lastUsedAverage = it
                }
        }
    }

    private val averagesByContentType = mutableScatterMapOf<Any?, Averages>()

    private var lastUsedContentType: Any? = null
    private var lastUsedAverage: Averages? = null
}

internal class Averages {
    /** Average time the full composition phase has taken. */
    var compositionTimeNanos: Long = 0L
    /** Average time needed to resume the pausable composition until the next interruption. */
    var resumeTimeNanos: Long = 0L
    /** Average time needed to pause the pausable composition. */
    var pauseTimeNanos: Long = 0L
    /** Average time the apply phase has taken. */
    var applyTimeNanos: Long = 0L
    /** Average time the measure phase has taken. */
    var measureTimeNanos: Long = 0L
    /** Average time the text prefetch collection chunk has taken. */
    var textCollectTimeNanos: Long = 0L
    /** Average number of nested prefetch items. */
    var nestedPrefetchCount: Int = UnspecifiedNestedPrefetchCount

    fun saveCompositionTimeNanos(timeNanos: Long) {
        compositionTimeNanos = calculateAverageTime(timeNanos, compositionTimeNanos)
    }

    fun saveResumeTimeNanos(timeNanos: Long) {
        resumeTimeNanos = calculateAverageTime(timeNanos, resumeTimeNanos)
    }

    fun savePauseTimeNanos(timeNanos: Long) {
        pauseTimeNanos = calculateAverageTime(timeNanos, pauseTimeNanos)
    }

    fun saveApplyTimeNanos(timeNanos: Long) {
        applyTimeNanos = calculateAverageTime(timeNanos, applyTimeNanos)
    }

    fun saveMeasureTimeNanos(timeNanos: Long) {
        measureTimeNanos = calculateAverageTime(timeNanos, measureTimeNanos)
    }

    fun saveTextCollectTimeNanos(timeNanos: Long) {
        textCollectTimeNanos = calculateAverageTime(timeNanos, textCollectTimeNanos)
    }

    fun saveNestedPrefetchCount(count: Int) {
        nestedPrefetchCount = calculateAverageCount(count, nestedPrefetchCount)
    }

    private fun calculateAverageTime(new: Long, current: Long): Long {
        // Calculate a weighted moving average of time taken to compose an item. We use weighted
        // moving average to bias toward more recent measurements, and to minimize storage /
        // computation cost. (the idea is taken from RecycledViewPool)
        return if (current == 0L) {
            new
        } else {
            // dividing first to avoid a potential overflow
            current / 4 * 3 + new / 4
        }
    }

    private fun calculateAverageCount(new: Int, current: Int): Int {
        return if (current == UnspecifiedNestedPrefetchCount) {
            new
        } else {
            (current * 3 + new) / 4
        }
    }

    fun clearMeasureTime() {
        measureTimeNanos = 0L
    }
}

@OptIn(ExperimentalFoundationApi::class)
internal interface PromotablePrefetchHandle : PrefetchHandle {
    fun promote()
}

// The low-priority queue entry becomes a no-op after promotion. The high-priority entry
// resumes the same request, including any paused composition and its BTM owner.
@Suppress("DEPRECATION")
@OptIn(ExperimentalFoundationApi::class)
internal class LookaheadPrefetchRequest(
    private val request: PrefetchRequest,
    private val handle: PrefetchHandle,
    private val scheduler: PriorityPrefetchScheduler,
) : PrefetchRequest, PromotablePrefetchHandle {
    private var pendingLowPriority = true

    override fun PrefetchRequestScope.execute(): Boolean {
        if (!pendingLowPriority) return false
        val more = with(request) { execute() }
        if (!more) pendingLowPriority = false
        return more
    }

    override fun markAsUrgent() = handle.markAsUrgent()

    override fun promote() {
        if (pendingLowPriority) {
            pendingLowPriority = false
            scheduler.scheduleHighPriorityPrefetch(request)
        }
    }

    override fun cancel() {
        pendingLowPriority = false
        handle.cancel()
    }
}

private object DummyHandle : PrefetchHandle {
    override fun cancel() {}

    override fun markAsUrgent() {}
}

/**
 * PrefetchHandleProvider is used to connect the [LazyLayoutPrefetchState], which provides the API
 * to schedule prefetches, to a [LazyLayoutItemContentFactory] which resolves key and content from
 * an index, [SubcomposeLayoutState] which knows how to precompose/premeasure, and a specific
 * [PrefetchScheduler] used to execute a request.
 */
@Suppress("DEPRECATION") // b/420551535
@ExperimentalFoundationApi
internal class PrefetchHandleProvider(
    private val itemContentFactory: LazyLayoutItemContentFactory,
    private val subcomposeLayoutState: SubcomposeLayoutState,
    private val executor: PrefetchScheduler,
    private val shouldRetainTextStringSimple: ((Int) -> Boolean)? = null,
) {
    private var lazyPrefetchTraceOwnerId = 0L

    private fun traceOwnerId(): Long {
        if (lazyPrefetchTraceOwnerId == 0L) {
            lazyPrefetchTraceOwnerId = LazyPrefetchTrace.nextId()
        }
        return lazyPrefetchTraceOwnerId
    }

    // Prefetch and disposal run on the UI thread. Only tokens created by this provider are released here.
    private var activeBtmOwners: MutableSet<OwnerToken>? = null

    // cleared during onDisposed.
    private var isStateActive: Boolean = true

    // when true we will pause the request with "has more work to do" before doing premeasure
    // if we performed precomposed within the same execution.
    @VisibleForTesting
    internal var shouldPauseBetweenPrecompositionAndPremeasure =
        btmEnabled && ComposeFoundationFlags.isPausableCompositionInPrefetchEnabled

    fun itemKey(index: Int): Any? {
        val provider = itemContentFactory.itemProvider()
        return if (index in 0 until provider.itemCount) provider.getKey(index) else null
    }

    fun schedulePrecomposition(
        index: Int,
        isHighPriority: Boolean,
        prefetchMetrics: PrefetchMetrics,
    ): PrefetchHandle =
        if (!ComposeFoundationFlags.isLazyLayoutPrefetchEnabled) {
            DummyHandle
        } else {
            HandleAndRequestImpl(index, prefetchMetrics, executor as? PriorityPrefetchScheduler, null)
                .also {
                    executor.executeWithPriority(it, isHighPriority)
                    traceValue("compose:lazy:schedule_prefetch:index", index.toLong())
                }
        }

    fun onDisposed() {
        isStateActive = false
        activeBtmOwners?.forEach(TextPreparationCoordinator.requests::release)
        activeBtmOwners = null
    }

    fun schedulePremeasure(
        index: Int,
        constraints: Constraints,
        prefetchMetrics: PrefetchMetrics,
        isHighPriority: Boolean,
        onItemPremeasured: (PrefetchResultScope.() -> Unit)?,
    ): PrefetchHandle =
        if (!ComposeFoundationFlags.isLazyLayoutPrefetchEnabled) {
            DummyHandle
        } else {
            HandleAndRequestImpl(
                    index,
                    constraints,
                    prefetchMetrics,
                    executor as? PriorityPrefetchScheduler,
                    onItemPremeasured,
                )
                .also {
                    executor.executeWithPriority(it, isHighPriority)
                    traceValue("compose:lazy:schedule_prefetch:index", index.toLong())
                }
        }

    fun scheduleLookahead(
        index: Int,
        constraints: Constraints,
        metrics: PrefetchMetrics,
    ): PrefetchHandle {
        if (!ComposeFoundationFlags.isLazyLayoutPrefetchEnabled) return DummyHandle
        val priorityScheduler = executor as? PriorityPrefetchScheduler
            ?: return schedulePremeasure(index, constraints, metrics, false, null)
        val request = HandleAndRequestImpl(index, constraints, metrics, priorityScheduler, null)
        val queued = LookaheadPrefetchRequest(request, request, priorityScheduler)
        priorityScheduler.scheduleLowPriorityPrefetch(queued)
        traceValue("compose:lazy:schedule_prefetch:index", index.toLong())
        return queued
    }

    fun PrefetchScheduler.executeWithPriority(request: PrefetchRequest, isHighPriority: Boolean) {
        if (this is PriorityPrefetchScheduler) {
            if (isHighPriority) {
                scheduleHighPriorityPrefetch(request)
            } else {
                scheduleLowPriorityPrefetch(request)
            }
        } else {
            schedulePrefetch(request)
        }
    }

    fun createNestedPrefetchRequest(
        index: Int,
        constraints: Constraints,
        prefetchMetrics: PrefetchMetrics,
    ): PrefetchRequest =
        HandleAndRequestImpl(
            index,
            constraints = constraints,
            prefetchMetrics,
            executor as? PriorityPrefetchScheduler,
            null,
        )

    fun createNestedPrefetchRequest(index: Int, prefetchMetrics: PrefetchMetrics): PrefetchRequest =
        HandleAndRequestImpl(index, prefetchMetrics, executor as? PriorityPrefetchScheduler, null)

    @ExperimentalFoundationApi
    private inner class HandleAndRequestImpl(
        override val index: Int,
        private val prefetchMetrics: PrefetchMetrics,
        private val priorityPrefetchScheduler: PriorityPrefetchScheduler?,
        private val onItemPremeasured: (PrefetchResultScope.() -> Unit)?,
    ) : PrefetchHandle, PrefetchRequest, PrefetchResultScope {

        constructor(
            index: Int,
            constraints: Constraints,
            prefetchMetrics: PrefetchMetrics,
            priorityPrefetchScheduler: PriorityPrefetchScheduler?,
            onItemPremeasured: (PrefetchResultScope.() -> Unit)?,
        ) : this(index, prefetchMetrics, priorityPrefetchScheduler, onItemPremeasured) {
            premeasureConstraints = constraints
        }

        private var premeasureConstraints: Constraints? = null
        private var precomposeHandle: SubcomposeLayoutState.PrecomposedSlotHandle? = null
        private var pausedPrecomposition: SubcomposeLayoutState.PausedPrecomposition? = null
        private var isMeasured = false
        private var isCanceled = false
        private var isApplied = false
        private var keyUsedForComposition: Any? = null

        private var traceRequestId = 0L
        private var tracePrecomposeId = 0L
        private var traceItemKeyId = 0L
        private var traceCurrentStageAttemptId = 0L
        private var traceCurrentStage = "none"
        private var tracePrecomposeWaitingApplyEmitted = false
        private var traceContextValue: LazyPrefetchTraceContext? = null

        private fun ensureTraceRequest(key: Any? = null) {
            if (!LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) return
            if (traceRequestId == 0L) traceRequestId = LazyPrefetchTrace.shortId(this)
            if (key != null && traceItemKeyId == 0L) {
                traceItemKeyId = LazyPrefetchTrace.shortId(key)
            }
        }

        private fun ensureTracePrecompose(key: Any): LazyPrefetchTraceContext? {
            if (!LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) return null
            ensureTraceRequest(key)
            if (tracePrecomposeId == 0L) {
                tracePrecomposeId = LazyPrefetchTrace.nextId()
                LazyPrefetchTrace.point("precompose_created") {
                    "o=${traceOwnerId()}|r=$traceRequestId|p=$tracePrecomposeId|" +
                        "i=$index|k=$traceItemKeyId"
                }
            }
            return traceContext()
        }

        private fun traceContext(): LazyPrefetchTraceContext =
            traceContextValue
                ?: LazyPrefetchTraceContext(
                        ownerId = traceOwnerId(),
                        requestId = traceRequestId,
                        precomposeId = tracePrecomposeId,
                        itemIndex = index,
                        itemKeyId = traceItemKeyId,
                    )
                    .also { traceContextValue = it }

        private var hasResolvedNestedPrefetches = false
        private var nestedPrefetchController: NestedPrefetchController? = null
        private var isUrgent = false

        private val isComposed
            get() = isApplied || pausedPrecomposition?.isComplete == true

        override fun cancel() {
            if (!isCanceled) {
                ensureTraceRequest()
                LazyPrefetchTrace.markCancelled(traceContextValue)
                LazyPrefetchTrace.point("request_cancelled") {
                    "o=${traceOwnerId()}|r=$traceRequestId|p=$tracePrecomposeId|" +
                        "s=$traceCurrentStage|reason=explicit_cancel|k=$traceItemKeyId"
                }
                isCanceled = true
                cleanUp()
            }
        }

        override fun markAsUrgent() {
            isUrgent = true
        }

        override val placeablesCount: Int
            get() = (precomposeHandle?.placeablesCount ?: 0)

        override fun getSize(placeableIndex: Int): IntSize {
            return (precomposeHandle?.getSize(placeableIndex) ?: IntSize.Zero)
        }

        private fun shouldExecute(stage: String, available: Long, average: Long): Boolean {
            // Each step execution is prioritized as follows:
            // 1) If it is urgent, we always execute if we have time in the frame.
            // 2) In regular circumstances, we look at the average time this step took and execute
            // only if we have time.
            val required = if (isUrgent) 0 else average
            val admitted = available > required
            if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) {
                ensureTraceRequest()
                traceCurrentStageAttemptId = LazyPrefetchTrace.nextId()
                traceCurrentStage = stage
                val decisionTimestamp = LazyPrefetchTrace.timestampNanos()
                LazyPrefetchTrace.point("stage_admission") {
                    "frame=${LazyPrefetchTrace.currentFrameId()}|r=$traceRequestId|" +
                        "a=$traceCurrentStageAttemptId|p=$tracePrecomposeId|" +
                        "s=$stage|before=$available|predicted=$average|urgent=${isUrgent.asInt()}|" +
                        "admitted=${admitted.asInt()}|decision_ts=$decisionTimestamp|" +
                        "last_update_ts=$traceLastBudgetUpdateTimestamp"
                }
            }
            return admitted
        }

        private var availableTimeNanos = 0L
        private var elapsedTimeNanos = 0L
        private var startTime = markNow()
        private var traceLastBudgetUpdateTimestamp = 0L

        private fun resetAvailableTimeTo(availableTimeNanos: Long) {
            this.availableTimeNanos = availableTimeNanos
            startTime = markNow()
            elapsedTimeNanos = 0L
            if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) {
                traceLastBudgetUpdateTimestamp = LazyPrefetchTrace.timestampNanos()
            }
            traceValue("compose:lazy:prefetch:available_time_nanos", availableTimeNanos)
        }

        private fun updateElapsedAndAvailableTime() {
            val now = markNow()
            elapsedTimeNanos = (now - startTime).inWholeNanoseconds
            availableTimeNanos -= elapsedTimeNanos
            startTime = now
            if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) {
                traceLastBudgetUpdateTimestamp = LazyPrefetchTrace.timestampNanos()
            }
            traceValue("compose:lazy:prefetch:available_time_nanos", availableTimeNanos)
            if (traceCurrentStageAttemptId != 0L) {
                LazyPrefetchTrace.point("stage_budget_after") {
                    "frame=${LazyPrefetchTrace.currentFrameId()}|r=$traceRequestId|" +
                        "a=$traceCurrentStageAttemptId|p=$tracePrecomposeId|" +
                        "s=$traceCurrentStage|elapsed=$elapsedTimeNanos|after=$availableTimeNanos"
                }
            }
        }

        private inline fun <T> traceRequestEvent(event: String, block: () -> T): T =
            trace("compose:lazy:prefetch:$event:index=$index") { block() }

        private var ownedBtmOwner: OwnerToken? = null
        private var btmWaitCount = 0

        private fun releaseBtmOwner() {
            val owner = ownedBtmOwner ?: return
            ownedBtmOwner = null
            activeBtmOwners?.remove(owner)
            TextPreparationCoordinator.requests.release(owner)
        }

        private inline fun <T> composeWithOwner(owner: OwnerToken?, block: () -> T): T {
            if (!btmEnabled) return block()
            val budgetOwner = owner?.takeIf { it == ownedBtmOwner }
            if (budgetOwner != null) TextPreparationCoordinator.requests.beginPass(budgetOwner, availableTimeNanos)
            return try {
                withBtmOwner(owner, block).also {
                    if (owner != null && budgetOwner == null && isComposed) {
                        trace("btm:nested_composition_end:item=$index:owner=${owner.id}") {}
                    }
                }
            } finally {
                if (budgetOwner != null) TextPreparationCoordinator.requests.endPass(budgetOwner)
            }
        }

        override fun PrefetchRequestScope.execute(): Boolean = executeWithOwner(null)

        private fun PrefetchRequestScope.executeWithOwner(inherited: OwnerToken?): Boolean {
            // check if the state that generated this request is still active.
            if (!isStateActive) {
                releaseBtmOwner()
                return false
            }
            try {
                val more = if (isUrgent) {
                    trace("compose:lazy:prefetch:execute:urgent") { executeRequest(inherited) }
                } else {
                    executeRequest(inherited)
                }
                if (!more) releaseBtmOwner()
                traceValue("compose:lazy:prefetch:execute:item", -1)
                return more
            } catch (failure: Throwable) {
                releaseBtmOwner()
                throw failure
            }
        }

        private fun cleanUp() {
            releaseBtmOwner()
            pausedPrecomposition?.cancel()
            pausedPrecomposition = null
            precomposeHandle?.dispose()
            precomposeHandle = null
            nestedPrefetchController = null
            textPrefetchKeys = null
            textPrefetchCandidateNodes = null
            textPrefetchCandidateCursor = 0
            textPrefetchProcessedNodes = null
            textPrefetchCollectionComplete = false
            textPrefetchWaitCount = 0
            shouldSkipItemPremeasureForTextPrefetch = false
        }

        private fun PrefetchRequestScope.executeRequest(inherited: OwnerToken?): Boolean {
            traceValue("compose:lazy:prefetch:execute:item", index.toLong())
            val itemProvider = itemContentFactory.itemProvider()
            val isValid = !isCanceled && index in 0 until itemProvider.itemCount
            if (!isValid) {
                ensureTraceRequest()
                LazyPrefetchTrace.markCancelled(traceContextValue)
                LazyPrefetchTrace.point("request_cancelled") {
                    "o=${traceOwnerId()}|r=$traceRequestId|p=$tracePrecomposeId|" +
                        "s=$traceCurrentStage|reason=invalid_index|k=$traceItemKeyId"
                }
                cleanUp()
                return false
            }

            val key = itemProvider.getKey(index)
            ensureTraceRequest(key)
            if (keyUsedForComposition != null && key != keyUsedForComposition) {
                // key for the requested index changed, the request is now invalid
                LazyPrefetchTrace.markCancelled(traceContextValue)
                LazyPrefetchTrace.point("request_cancelled") {
                    "o=${traceOwnerId()}|r=$traceRequestId|p=$tracePrecomposeId|" +
                        "s=$traceCurrentStage|reason=data_changed|k=$traceItemKeyId"
                }
                cleanUp()
                return false
            }

            val contentType = itemProvider.getContentType(index)
            val average = prefetchMetrics.getAverage(contentType)
            val owner = when {
                !btmEnabled || isUrgent -> null
                premeasureConstraints == null -> inherited?.takeIf(TextPreparationCoordinator.requests::isActive)
                else -> ownedBtmOwner ?: TextPreparationCoordinator.requests.open(index).also {
                    ownedBtmOwner = it
                    val owners = activeBtmOwners ?: mutableSetOf<OwnerToken>().also { activeBtmOwners = it }
                    owners.add(it)
                }
            }
            val wasComposedAtStart = isComposed

            // we save the value we get from availableTimeNanos() into a local variable once
            // and manually update it later by calling updateElapsedAndAvailableTime()
            resetAvailableTimeTo(availableTimeNanos())
            if (!isComposed) {
                if (ComposeFoundationFlags.isPausableCompositionInPrefetchEnabled) {
                    if (
                        shouldExecute(
                            "compose",
                            availableTimeNanos,
                            average.resumeTimeNanos + average.pauseTimeNanos,
                        )
                    ) {
                        trace("compose:lazy:prefetch:compose") {
                            composeWithOwner(owner) { performPausableComposition(key, contentType, average) }
                        }
                    }
                } else {
                    if (
                        shouldExecute("compose", availableTimeNanos, average.compositionTimeNanos)
                    ) {
                        trace("compose:lazy:prefetch:compose") {
                            LazyPrefetchTrace.section(
                                "compose_full_work",
                                fields = {
                                    "r=$traceRequestId|a=$traceCurrentStageAttemptId|p=$tracePrecomposeId"
                                },
                            ) {
                                composeWithOwner(owner) { performFullComposition(key, contentType) }
                            }
                        }
                        updateElapsedAndAvailableTime()
                        average.saveCompositionTimeNanos(elapsedTimeNanos)
                    }
                }
                if (!isComposed) {
                    traceRequestEvent("defer_compose") {
                        return true
                    }
                }
            }

            if (pausedPrecomposition != null) {
                if (shouldExecute("apply", availableTimeNanos, average.applyTimeNanos)) {
                    trace("compose:lazy:prefetch:apply") { performApply() }
                    updateElapsedAndAvailableTime()
                    average.saveApplyTimeNanos(elapsedTimeNanos)
                } else {
                    traceRequestEvent("defer_apply") {
                        return true
                    }
                }
            }

            val constraints = premeasureConstraints
            if (!btmEnabled && ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled &&
                constraints != null && !textPrefetchCollectionComplete) {
                if (!shouldExecute("text_collect", availableTimeNanos, average.textCollectTimeNanos)) {
                    traceRequestEvent("defer_text_collect_window") {
                        return true
                    }
                }
                val hasMoreTextCollectionWork =
                    if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Full)) {
                        LazyPrefetchTrace.withContext(traceContext()) {
                            scheduleNextTextPrefetchChunk(maxBudgetNanos = availableTimeNanos)
                        }
                    } else {
                        scheduleNextTextPrefetchChunk(maxBudgetNanos = availableTimeNanos)
                    }
                updateElapsedAndAvailableTime()
                average.saveTextCollectTimeNanos(elapsedTimeNanos)
                if (hasMoreTextCollectionWork) {
                    traceRequestEvent("defer_text_collect") {
                        return true
                    }
                }
            }

            // Nested prefetch logic is best-effort: if nested LazyLayout children are
            // added/removed/updated after we've resolved nested prefetch states here or
            // resolved nestedPrefetchRequests below, those changes won't be taken into account.
            if (!hasResolvedNestedPrefetches) {
                if (availableTimeNanos > 0) {
                    trace("compose:lazy:prefetch:resolve-nested") {
                        nestedPrefetchController = resolveNestedPrefetchStates()
                        hasResolvedNestedPrefetches = true
                    }
                } else {
                    traceRequestEvent("defer_resolve_nested") {
                        return true
                    }
                }
            }
            val hasMoreWork =
                nestedPrefetchController?.run {
                    val budgetOwner = owner?.takeIf { it == ownedBtmOwner }
                    if (budgetOwner != null) TextPreparationCoordinator.requests.beginPass(budgetOwner, availableTimeNanos())
                    try {
                        executeNestedPrefetches(average.nestedPrefetchCount, isUrgent, owner)
                    } finally {
                        if (budgetOwner != null) TextPreparationCoordinator.requests.endPass(budgetOwner)
                    }
                } ?: false
            if (hasMoreWork) {
                traceRequestEvent("defer_nested_children") {
                    return true
                }
            }

            // only update the time and traces if we actually executed a nested prefetch request
            if (nestedPrefetchController?.executedNestedPrefetch == true) {
                updateElapsedAndAvailableTime()
                // set the item value again since it will have changed in the nested block.
                traceValue("compose:lazy:prefetch:execute:item", index.toLong())
                // re-enable it next time we execute a nested prefetch request
                nestedPrefetchController?.executedNestedPrefetch = false
            }

            if (!isMeasured && constraints != null) {
                if (shouldPauseBetweenPrecompositionAndPremeasure && !wasComposedAtStart) {
                    traceRequestEvent("defer_pause_after_compose") { return true }
                }
                if (owner != null && owner == ownedBtmOwner) {
                    TextPreparationCoordinator.requests.retry(owner, availableTimeNanos)
                    updateElapsedAndAvailableTime()
                }
                if (shouldSkipItemPremeasureForTextPrefetch && !isUrgent) {
                    val keys = textPrefetchKeys
                    if (!keys.isNullOrEmpty() && !TextPrefetchSupport.areReady(keys)) {
                        traceRequestEvent("defer_text_not_ready") { return true }
                    }
                }
                if (shouldExecute("measure", availableTimeNanos, average.measureTimeNanos)) {
                    if (owner != null && btmWaitCount < 4) {
                        if (!trace("btm:check_ready:item=$index") { TextPreparationCoordinator.requests.isReady(owner) }) {
                            btmWaitCount++
                            traceRequestEvent("defer_btm_ready") { return true }
                        }
                        updateElapsedAndAvailableTime()
                        if (!shouldExecute("measure", availableTimeNanos, average.measureTimeNanos)) {
                            traceRequestEvent("defer_measure") { return true }
                        }
                    }
                    trace("compose:lazy:prefetch:measure") {
                        if (btmEnabled && shouldRetainTextStringSimple?.invoke(index) == true) {
                            trace("btm:warm_text_string_simple:eligible:item=$index") {}
                            withRetainedTextStringSimple { performMeasure(constraints) }
                        } else {
                            performMeasure(constraints)
                        }
                    }
                    updateElapsedAndAvailableTime()
                    average.saveMeasureTimeNanos(elapsedTimeNanos)
                    onItemPremeasured?.invoke(this@HandleAndRequestImpl)
                } else {
                    traceRequestEvent("defer_measure") { return true }
                }
            }

            // once we've measured this item we now have the up to date "ideal" number of
            // nested prefetches we'd like to perform, save that to the average.
            val controller = nestedPrefetchController
            if (isMeasured && hasResolvedNestedPrefetches && controller != null) {
                val idealNestedPrefetchCount = controller.collectIdealNestedPrefetchCount()
                average.saveNestedPrefetchCount(idealNestedPrefetchCount)
                val lastNumberOfNestedPrefetchItems = controller.collectNestedPrefetchedItemsCount()
                // if in the last pass we nested prefetched less items than we will in the next
                // pass,
                // this means our measure time for this item will be wrong, let's reset it and
                // collect it again the next time.
                if (lastNumberOfNestedPrefetchItems < idealNestedPrefetchCount) {
                    average.clearMeasureTime()
                }
            }

            // All our work is done.
            return false
        }

        private var pauseRequested = false
        private var textPrefetchKeys: MutableList<TextPrefetchKey>? = null
        private var textPrefetchCandidateNodes: MutableList<PrefetchTextNode>? = null
        private var textPrefetchCandidateCursor = 0
        private var textPrefetchProcessedNodes: MutableSet<PrefetchTextNode>? = null
        private var textPrefetchCollectionComplete = false
        private var textPrefetchWaitCount = 0
        private var shouldSkipItemPremeasureForTextPrefetch = false

        private fun PrefetchRequestScope.performPausableComposition(
            key: Any,
            contentType: Any?,
            averages: Averages,
        ) {
            val composition =
                pausedPrecomposition
                    ?: run {
                        val content = itemContentFactory.getContent(index, key, contentType)
                        val context = ensureTracePrecompose(key)
                        (context?.let {
                                LazyPrefetchTrace.withContext(it) {
                                    subcomposeLayoutState.createPausedPrecomposition(key, content)
                                }
                            } ?: subcomposeLayoutState.createPausedPrecomposition(key, content))
                            .also {
                                pausedPrecomposition = it
                                keyUsedForComposition = key
                            }
                    }

            pauseRequested = false

            while (!composition.isComplete && !pauseRequested) {
                LazyPrefetchTrace.section(
                    "compose_resume_chunk",
                    fields = {
                        "r=$traceRequestId|a=$traceCurrentStageAttemptId|p=$tracePrecomposeId"
                    },
                ) {
                    composition.resume {
                        if (!pauseRequested) {
                            updateElapsedAndAvailableTime()
                            averages.saveResumeTimeNanos(elapsedTimeNanos)
                            pauseRequested =
                                !shouldExecute(
                                    "compose",
                                    availableTimeNanos,
                                    averages.resumeTimeNanos + averages.pauseTimeNanos,
                                )
                        }
                        pauseRequested
                    }
                }
            }

            updateElapsedAndAvailableTime()
            if (pauseRequested) {
                averages.savePauseTimeNanos(elapsedTimeNanos)
            } else {
                averages.saveResumeTimeNanos(elapsedTimeNanos)
                if (!tracePrecomposeWaitingApplyEmitted) {
                    tracePrecomposeWaitingApplyEmitted = true
                    LazyPrefetchTrace.point("precompose_complete_waiting_apply") {
                        "o=${traceOwnerId()}|r=$traceRequestId|p=$tracePrecomposeId"
                    }
                }
            }
        }

        private fun performFullComposition(key: Any, contentType: Any?) {
            requirePrecondition(precomposeHandle == null) { "Request was already composed!" }
            val content = itemContentFactory.getContent(index, key, contentType)
            keyUsedForComposition = key
            val context = ensureTracePrecompose(key)
            precomposeHandle =
                context?.let {
                    LazyPrefetchTrace.withContext(it) {
                        subcomposeLayoutState.precompose(key, content)
                    }
                } ?: subcomposeLayoutState.precompose(key, content)
            isApplied = true
            LazyPrefetchTrace.point("precompose_ready") {
                "o=${traceOwnerId()}|r=$traceRequestId|p=$tracePrecomposeId|" +
                    "placeables=${precomposeHandle?.placeablesCount ?: 0}"
            }
            scheduleTextPrefetchAfterApply()
        }

        private fun performApply() {
            val precomposition = requireNotNull(pausedPrecomposition) { "Nothing to apply!" }
            precomposeHandle = precomposition.apply()
            pausedPrecomposition = null
            isApplied = true
            LazyPrefetchTrace.point("precompose_ready") {
                "o=${traceOwnerId()}|r=$traceRequestId|p=$tracePrecomposeId|" +
                    "placeables=${precomposeHandle?.placeablesCount ?: 0}"
            }
            scheduleTextPrefetchAfterApply()
        }

        private fun performMeasure(constraints: Constraints) {
            requirePrecondition(!isCanceled) {
                "Callers should check whether the request is still valid before calling " +
                    "performMeasure()"
            }
            requirePrecondition(!isMeasured) { "Request was already measured!" }
            isMeasured = true
            val handle =
                requirePreconditionNotNull(precomposeHandle) {
                    "performComposition() must be called before performMeasure()"
                }
            repeat(handle.placeablesCount) { placeableIndex ->
                if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Core)) {
                    val attemptId = LazyPrefetchTrace.nextId()
                    val context =
                        LazyPrefetchPremeasureTraceContext(
                            ownerId = traceOwnerId(),
                            precomposeId = tracePrecomposeId,
                            placeableIndex = placeableIndex,
                            premeasureAttemptId = attemptId,
                        )
                    LazyPrefetchTrace.withPremeasureContext(context) {
                        handle.premeasure(placeableIndex, constraints)
                    }
                    LazyPrefetchTrace.point("premeasure_ready") {
                        "o=${traceOwnerId()}|p=$tracePrecomposeId|x=$placeableIndex|" +
                            "m=$attemptId|c=${constraints.hashCode().toUInt().toLong()}"
                    }
                } else {
                    handle.premeasure(placeableIndex, constraints)
                }
            }
        }

        private fun scheduleTextPrefetchAfterApply() {
            if (btmEnabled) return
            if (!ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled) return
            textPrefetchKeys = null
            textPrefetchCandidateNodes = null
            textPrefetchCandidateCursor = 0
            textPrefetchProcessedNodes = mutableSetOf()
            textPrefetchCollectionComplete = false
            textPrefetchWaitCount = 0
            shouldSkipItemPremeasureForTextPrefetch = false
        }

        private fun scheduleNextTextPrefetchChunk(
            maxBudgetNanos: Long
        ): Boolean = trace("scheduleNextTextPrefetchChunk") {
            if (textPrefetchCollectionComplete) return false
            if (LazyLayoutPrefetchFrameState.textBatchScheduled) {
                return true
            }
            val constraints = premeasureConstraints ?: return false
            val handle = precomposeHandle ?: return false
            val processedNodes = textPrefetchProcessedNodes ?: mutableSetOf<PrefetchTextNode>().also {
                textPrefetchProcessedNodes = it
            }
            val candidateNodes =
                textPrefetchCandidateNodes
                    ?: mutableListOf<PrefetchTextNode>().also { candidates ->
                        handle.traverseDescendants(TraversablePrefetchTextNodeKey) {
                            val node =
                                it as? PrefetchTextNode
                                    ?: return@traverseDescendants TraverseDescendantsAction.ContinueTraversal
                            if (node.collectPrefetchCandidateHint() != null) {
                                candidates.add(node)
                            }
                            TraverseDescendantsAction.ContinueTraversal
                        }
                        textPrefetchCandidateNodes = candidates
                        LazyPrefetchTrace.recordExpectedTextNodes(
                            traceContextValue,
                            candidates.size,
                        )
                        LazyPrefetchTrace.textPoint("text_nodes_collected") {
                            "o=${traceOwnerId()}|p=$tracePrecomposeId|count=${candidates.size}"
                        }
                    }

            val nodesToSchedule = mutableListOf<PrefetchTextNode>()
            val collectionStart = markNow()
            var collectedCount = 0
            while (
                textPrefetchCandidateCursor < candidateNodes.size &&
                    collectedCount < TEXT_PREFETCH_CHUNK_SIZE &&
                    (markNow() - collectionStart).inWholeNanoseconds < maxBudgetNanos
            ) {
                val node = candidateNodes[textPrefetchCandidateCursor]
                textPrefetchCandidateCursor++
                if (processedNodes.add(node)) {
                    nodesToSchedule.add(node)
                    collectedCount++
                }
            }
            val newKeys =
                trace("compose:text:prefetch:collect_after_apply:schedule_batch") {
                    schedulePrefetchLayoutBatch(nodesToSchedule, constraints)
                }
            if (nodesToSchedule.isNotEmpty()) {
                LazyLayoutPrefetchFrameState.textBatchScheduled = true
            }

            val hasMoreCandidates = textPrefetchCandidateCursor < candidateNodes.size
            val allKeys = (textPrefetchKeys ?: mutableListOf()).apply {
                newKeys.fastForEach { key ->
                    if (!contains(key)) add(key)
                }
            }
            textPrefetchKeys = allKeys.takeIf { it.isNotEmpty() }?.toMutableList()
            textPrefetchWaitCount = 0
            shouldSkipItemPremeasureForTextPrefetch = !textPrefetchKeys.isNullOrEmpty()
            textPrefetchCollectionComplete = !hasMoreCandidates
            return hasMoreCandidates
        }

        private fun resolveNestedPrefetchStates(): NestedPrefetchController? {
            val precomposedSlotHandle =
                requirePreconditionNotNull(precomposeHandle) {
                    "Should precompose before resolving nested prefetch states"
                }

            var nestedStates: MutableList<LazyLayoutPrefetchState>? = null
            precomposedSlotHandle.traverseDescendants(TraversablePrefetchStateNodeKey) {
                val prefetchState = (it as TraversablePrefetchStateNode).prefetchState
                nestedStates =
                    nestedStates?.apply { add(prefetchState) } ?: mutableListOf(prefetchState)
                TraverseDescendantsAction.SkipSubtreeAndContinueTraversal
            }
            return nestedStates?.let { NestedPrefetchController(it) }
        }

        override fun toString(): String =
            "HandleAndRequestImpl { index = $index, constraints = $premeasureConstraints, " +
                "isComposed = $isComposed, isMeasured = $isMeasured, isCanceled = $isCanceled }"

        private inner class NestedPrefetchController(
            private val states: List<LazyLayoutPrefetchState>
        ) {

            // This array is parallel to nestedPrefetchStates, so index 0 in nestedPrefetchStates
            // corresponds to index 0 in this array, etc.
            private val requestsByState: Array<List<PrefetchRequest>?> = arrayOfNulls(states.size)
            private var stateIndex: Int = 0
            private var requestIndex: Int = 0
            var executedNestedPrefetch: Boolean = false

            init {
                requirePrecondition(states.isNotEmpty()) {
                    "NestedPrefetchController shouldn't be created with no states"
                }
            }

            fun PrefetchRequestScope.executeNestedPrefetches(
                nestedPrefetchCount: Int,
                isUrgent: Boolean,
                inherited: OwnerToken?,
            ): Boolean {
                if (stateIndex >= states.size) {
                    return false
                }
                checkPrecondition(!isCanceled) {
                    "Should not execute nested prefetch on canceled request"
                }

                // If we have automatic nested prefetch enabled, it means we can update the
                // nested prefetch count for some of the layouts in this item.
                trace("compose:lazy:prefetch:update_nested_prefetch_count") {
                    states.fastForEach { it.realizedNestedPrefetchCount = nestedPrefetchCount }
                }
                trace("compose:lazy:prefetch:nested") {
                    while (stateIndex < states.size) {
                        if (requestsByState[stateIndex] == null) {
                            if (availableTimeNanos() <= 0) {
                                // When we have time again, we'll resolve nested requests for this
                                // state
                                return true
                            }

                            requestsByState[stateIndex] =
                                states[stateIndex].collectNestedPrefetchRequests()
                        }

                        val nestedRequests = requestsByState[stateIndex]!!
                        while (requestIndex < nestedRequests.size) {
                            val hasMoreWork =
                                with(nestedRequests[requestIndex]) {
                                    // mark this nested request as urgent, because its parent
                                    // request is
                                    // urgent
                                    if (isUrgent) {
                                        (this as? HandleAndRequestImpl)?.markAsUrgent()
                                    }
                                    executedNestedPrefetch = true
                                    if (inherited != null && this is HandleAndRequestImpl) {
                                        executeWithOwner(inherited)
                                    } else {
                                        execute()
                                    }
                                }
                            if (hasMoreWork) {
                                return true
                            } else {
                                requestIndex++
                            }
                        }

                        requestIndex = 0
                        stateIndex++
                    }
                }

                return false
            }

            fun collectIdealNestedPrefetchCount(): Int {
                var count = Int.MAX_VALUE
                states.fastForEach {
                    // use the minimum ideal counts provided by all nested layouts in this item.
                    count = minOf(count, it.idealNestedPrefetchCount)
                }
                return if (count == Int.MAX_VALUE) 0 else count
            }

            fun collectNestedPrefetchedItemsCount(): Int {
                var count = Int.MAX_VALUE
                states.fastForEach {
                    // use the minimum ideal counts provided by all nested layouts in this item.
                    count = minOf(count, it.lastNumberOfNestedPrefetchItems)
                }
                return if (count == Int.MAX_VALUE) 0 else count
            }
        }
    }
}

private fun Boolean.asInt(): Int = if (this) 1 else 0

private const val TraversablePrefetchStateNodeKey =
    "androidx.compose.foundation.lazy.layout.TraversablePrefetchStateNode"

/**
 * A modifier which lets the [LazyLayoutPrefetchState] for a [LazyLayout] to be discoverable via
 * [TraversableNode] traversal.
 */
@ExperimentalFoundationApi
internal fun Modifier.traversablePrefetchState(
    lazyLayoutPrefetchState: LazyLayoutPrefetchState?
): Modifier {
    return lazyLayoutPrefetchState?.let { this then TraversablePrefetchStateModifierElement(it) }
        ?: this
}

@ExperimentalFoundationApi
private class TraversablePrefetchStateNode(var prefetchState: LazyLayoutPrefetchState) :
    Modifier.Node(), TraversableNode {

    override val traverseKey: String = TraversablePrefetchStateNodeKey
}

@ExperimentalFoundationApi
private data class TraversablePrefetchStateModifierElement(
    private val prefetchState: LazyLayoutPrefetchState
) : ModifierNodeElement<TraversablePrefetchStateNode>() {
    override fun create() = TraversablePrefetchStateNode(prefetchState)

    override fun update(node: TraversablePrefetchStateNode) {
        node.prefetchState = prefetchState
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "traversablePrefetchState"
        value = prefetchState
    }
}

private val ZeroConstraints = Constraints(maxWidth = 0, maxHeight = 0)
