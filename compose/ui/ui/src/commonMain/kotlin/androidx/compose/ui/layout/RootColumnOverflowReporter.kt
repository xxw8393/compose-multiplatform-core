/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.layout

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.node.Nodes
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.requireLayoutNode
import androidx.compose.ui.node.visitAncestors
import kotlin.math.abs
import kotlin.math.min

/**
 * Internal bridge used by foundation-layout to report page-level Column overflow.
 *
 * The default common implementation is inert. OHOS installs callbacks from its view controller,
 * keeping the platform-specific DPI scaling behavior out of foundation-layout.
 */
@InternalComposeUiApi
object RootColumnOverflowReporter {
    // Sync with RowColumnMeasurePolicy.MinRootColumnOverflowScale,
    // DensityManager.kt.MinDensityScale, and DensityManager.ets.MIN_DPI_SCALE.
    private const val MinScaleFactor = 0.85f
    private const val MaxScaleFactor = 1f
    private const val ScaleEpsilon = 0.001f
    private const val PageViewportRatioThreshold = 0.6f
    private const val ResolveHysteresisRatio = 0.05f

    // All access is on the main thread (composition + layout phases are single-threaded
    // in Compose). No synchronization needed. If Compose ever supports parallel layout,
    // this object's mutable state needs synchronization.
    private val scaleRequests = mutableMapOf<Any, Float>()
    // Forward index: Column → set of Scroll nodes that are structurally nested under it.
    private val verticalScrollableColumns =
        mutableMapOf<RootColumnOverflowColumnNode, MutableSet<Modifier.Node>>()
    // Reverse index: Scroll → set of Column nodes that structurally contain it.
    // Enables O(associated Columns) deactivation/detach instead of scanning every Column.
    private val scrollToColumns =
        mutableMapOf<Modifier.Node, MutableSet<RootColumnOverflowColumnNode>>()
    private val activeVerticalScrollables = mutableSetOf<Modifier.Node>()
    // All currently attached Column scope nodes, used for the bounded cross-check that
    // replaces visitSubtree. Iterating this set is O(C×D), bounded by tree depth D, far
    // below the previous O(N²) subtree scan.
    private val attachedColumns = mutableSetOf<RootColumnOverflowColumnNode>()
    // Nodes awaiting a single batched reconciliation sideEffect. Deduplicates same-round
    // attach/activate events so applyTargetScale runs at most once per composition round.
    private val pendingConnectionNodes = mutableSetOf<Modifier.Node>()
    private var callbackOwner: Any? = null
    private var onScaleRequest: ((Float) -> Unit)? = null
    private var onResetRequest: (() -> Unit)? = null
    private var currentScaleFactor = MaxScaleFactor
    private var viewportHeight = 0

    fun setCallbacks(
        owner: Any,
        onScaleRequest: (Float) -> Unit,
        onResetRequest: () -> Unit,
    ) {
        if (callbackOwner !== owner) {
            // Restore density to 1.0 through the old callbacks before switching owners,
            // otherwise a residue scale could leak into the new owner's page.
            reset()
            viewportHeight = 0
        }
        callbackOwner = owner
        this.onScaleRequest = onScaleRequest
        this.onResetRequest = onResetRequest
    }

    fun clearCallbacks(owner: Any) {
        if (callbackOwner !== owner) {
            return
        }
        // reset() is called before nulling callbacks to restore density to 1.0 if
        // currently scaled. detachRootColumnOverflowReporter() is the first call in
        // aboutToDisappear/disposeAnything, so densityManager is still valid here.
        // Skipping reset() would leave dpiScale at 0.85 (density residue).
        // Only scaleRequests is cleared here; the attached scrollable relationships and
        // the active set describe the live tree and must survive an owner switch.
        reset()
        callbackOwner = null
        onScaleRequest = null
        onResetRequest = null
        viewportHeight = 0
    }

    fun updateViewportHeight(height: Int) {
        if (height <= 0 || height == viewportHeight) {
            return
        }
        viewportHeight = height
    }

    fun checkOverflowResolved(
        columnHandle: Any,
        contentSizeAtCurrentScale: Int,
        viewportMainAxisSize: Int,
    ) {
        // Only a column that actually reported overflow may resolve anything; an
        // unrelated Column must never clear a sibling's scale request.
        if (!scaleRequests.containsKey(columnHandle)) {
            return
        }
        if (contentSizeAtCurrentScale <= 0) {
            scaleRequests.remove(columnHandle)
            applyTargetScale()
            return
        }
        if (viewportMainAxisSize <= 0 || currentScaleFactor == MaxScaleFactor) {
            return
        }
        val estimatedSizeAtFullScale =
            (contentSizeAtCurrentScale.toFloat() / currentScaleFactor).toInt()
        val hysteresisPixels =
            (estimatedSizeAtFullScale * ResolveHysteresisRatio).toInt().coerceAtLeast(1)
        val resolveThreshold = estimatedSizeAtFullScale + hysteresisPixels
        if (resolveThreshold <= viewportMainAxisSize) {
            kLog.d(
                "OverflowScale:checkOverflowResolved resolve estimated=$estimatedSizeAtFullScale " +
                    "viewport=$viewportMainAxisSize threshold=$resolveThreshold " +
                    "currentScale=$currentScaleFactor"
            )
            scaleRequests.remove(columnHandle)
            applyTargetScale()
        }
    }

    fun reportOverflow(
        columnHandle: Any,
        contentMainAxisSize: Int,
        viewportMainAxisSize: Int,
    ) {
        val scaleCallback = onScaleRequest
        if (scaleCallback == null) {
            return
        }
        if (contentMainAxisSize <= viewportMainAxisSize || viewportMainAxisSize <= 0) {
            return
        }
        if (viewportHeight <= 0) {
            kLog.d("OverflowScale:reportOverflow skip=noViewportHeight")
            return
        }
        if (viewportMainAxisSize < (viewportHeight * PageViewportRatioThreshold).toInt()) {
            return
        }
        val requestedScale =
            (viewportMainAxisSize.toFloat() / contentMainAxisSize.toFloat())
                .coerceIn(MinScaleFactor, MaxScaleFactor)
        // Always record the newest request for this column, whether it is smaller or
        // larger than the previous one; applyTargetScale() suppresses callbacks when
        // the resulting global scale changes by less than the epsilon.
        scaleRequests[columnHandle] = requestedScale
        applyTargetScale()
    }

    fun hasVerticalScrollableContainer(columnHandle: Any): Boolean {
        val column = columnHandle as? RootColumnOverflowColumnNode ?: return false
        return verticalScrollableColumns[column]?.isNotEmpty() == true
    }

    fun disposeColumn(columnHandle: Any) {
        scaleRequests.remove(columnHandle)
        // Only a real Column node owns an association entry; scale requests are keyed
        // by Any and are always cleared regardless of the handle type.
        if (columnHandle is RootColumnOverflowColumnNode) {
            attachedColumns.remove(columnHandle)
            pendingConnectionNodes.remove(columnHandle)
            // Use the forward index to find associated scrolls, then clean the reverse
            // index from each scroll's side. O(scrolls associated with this Column).
            verticalScrollableColumns.remove(columnHandle)?.let { scrolls ->
                for (scroll in scrolls) {
                    scrollToColumns[scroll]?.remove(columnHandle)
                }
            }
        }
        applyTargetScale()
    }

    fun reset() {
        scaleRequests.clear()
        // Attached scrollable relationships and the active set survive a reset; they
        // describe the live tree, not the scale state.
        applyTargetScale()
    }

    /**
     * Sole cross-module factory for the private root Column overflow scope node.
     * foundation-layout installs the returned node so that vertical scrollables can be
     * paired to their owning root Column via typed node-tree traversal.
     */
    fun createRootColumnOverflowColumnNode(): Modifier.Node = RootColumnOverflowColumnNode()

    /**
     * Activates or deactivates [scrollNode] as a vertical scrollable for root Column
     * overflow purposes. [scrollNode] must be the delegate node instance itself (never
     * `node`), and must still be attached when [active] is false.
     *
     * active = true: the delegate is added to the active set first; its connection to
     * owning Column(s) is scheduled through a batched sideEffect to run after the current
     * modifier tree diff completes, so traversal can discover its owning Column(s).
     *
     * active = false: the delegate is removed from the active set and batch-removed
     * from every Column association set via the reverse index. Columns whose set became
     * empty as a direct result are invalidated for a precise re-measure. No previous scale
     * request is restored; the next real measure will report or resolve again if needed.
     */
    fun setVerticalScrollableActive(scrollNode: Modifier.Node, active: Boolean) {
        if (active) {
            // Refuse unattached scrolls and dedupe: only a freshly added, attached
            // delegate is added so traversal preconditions hold.
            // Connection is deferred to a batched sideEffect so it runs after the
            // current modifier tree diff completes; the reconciliation re-checks
            // attached/active because the tree may have changed by the time it runs.
            if (!scrollNode.isAttached || !activeVerticalScrollables.add(scrollNode)) {
                return
            }
            scheduleConnection(scrollNode)
        } else {
            // Remove from pending first so a scroll that deactivates before the
            // batched sideEffect runs does not get processed as an active scroll.
            pendingConnectionNodes.remove(scrollNode)
            if (!activeVerticalScrollables.remove(scrollNode)) {
                return
            }
            // O(associated Columns) via the reverse index — no global Column scan.
            val columns = scrollToColumns.remove(scrollNode)
            val affectedColumns = mutableListOf<RootColumnOverflowColumnNode>()
            if (columns != null) {
                for (column in columns) {
                    val scrollables = verticalScrollableColumns[column]
                    if (scrollables != null && scrollables.remove(scrollNode)) {
                        if (scrollables.isEmpty()) {
                            verticalScrollableColumns.remove(column)
                            affectedColumns.add(column)
                        }
                    }
                }
            }
            // Do not restore any previous scale request here; the next real measure of
            // each affected column will report or resolve again if overflow still
            // exists. Avoid whole-subtree invalidation: only re-measure columns that
            // lost their last scrollable so the scroll's own subtree is not torn down.
            // The sideEffect is registered only when there is work to do and the
            // scroll is still attached.
            if (affectedColumns.isNotEmpty() && scrollNode.isAttached) {
                scrollNode.sideEffect {
                    affectedColumns.forEach {
                        if (it.isAttached && !hasVerticalScrollableContainer(it)) {
                            it.requireLayoutNode().invalidateMeasurements()
                        }
                    }
                }
            }
        }
    }

    /**
     * Enqueues [node] for a single batched reconciliation sideEffect. Multiple nodes
     * attaching or activating in the same composition round are processed together,
     * and [applyTargetScale] runs at most once after all connections are established.
     */
    private fun scheduleConnection(node: Modifier.Node) {
        pendingConnectionNodes.add(node)
        node.sideEffect { processPendingConnections() }
    }

    /**
     * Processes all pending connection nodes in one pass. The first sideEffect to run
     * drains the entire pending set; subsequent sideEffects in the same round find an
     * empty set and return immediately.
     */
    private fun processPendingConnections() {
        if (pendingConnectionNodes.isEmpty()) return
        val pending = pendingConnectionNodes.toList()
        pendingConnectionNodes.clear()
        var removed = false
        for (source in pending) {
            if (source.isAttached) {
                removed = connectAttachedNode(source) || removed
            }
        }
        if (removed) {
            applyTargetScale()
        }
    }

    /**
     * Discovers Column/Scroll relationships for [source] using only ancestor traversal
     * and a bounded cross-check against the active/attached counterpart set. Returns
     * true when a scale request was removed as a result of new pairings.
     *
     * Phase 1 fast path: a Column with no active vertical scrollables has nothing to
     * pair with and returns immediately — ordinary pages without scroll containers
     * never enter the ancestor scan.
     *
     * Phase 3: [visitSubtree] is no longer used, eliminating the previous O(N²)
     * worst-case subtree scan. The descendant side discovers the relationship via
     * [visitAncestors] (which crosses LayoutNode boundaries upward). For counterpart
     * nodes that are *descendants* (not reachable upward), a bounded cross-check
     * iterates the counterpart set and verifies ancestry with a single
     * [visitAncestors] call per counterpart — O(S×D) for a Column source or O(C×D)
     * for a Scroll source, both bounded by tree depth D and the small counterpart
     * count, far below the previous subtree size.
     */
    private fun connectAttachedNode(source: Modifier.Node): Boolean {
        // Phase 1: fast path — a Column with no active vertical scrollables has no
        // descendant to pair with, so skip the ancestor scan entirely.
        if (source is RootColumnOverflowColumnNode && activeVerticalScrollables.isEmpty()) {
            return false
        }
        var removed = false
        // Phase 3: only visitAncestors — the descendant side discovers the relationship.
        // visitSubtree is no longer used, eliminating O(N²) worst-case subtree scans.
        source.visitAncestors(Nodes.Traversable) { removed = connectPair(source, it) || removed }
        // Cross-check: find counterpart nodes that are descendants (not ancestors).
        // visitAncestors only goes upward, so a newly attached/activated node cannot
        // find counterpart nodes that are below it in the tree. For each counterpart
        // that was already attached/active, verify whether this node is its ancestor.
        if (source is RootColumnOverflowColumnNode) {
            for (scroll in activeVerticalScrollables) {
                if (!scroll.isAttached) continue
                if (verticalScrollableColumns[source]?.contains(scroll) == true) continue
                if (scroll is TraversableNode && isAncestorOf(source, scroll)) {
                    removed = connectPair(source, scroll) || removed
                }
            }
        } else {
            for (column in attachedColumns) {
                if (!column.isAttached) continue
                if (scrollToColumns[source]?.contains(column) == true) continue
                if (isAncestorOf(source, column)) {
                    removed = connectPair(source, column) || removed
                }
            }
        }
        return removed
    }

    /**
     * Returns true when [ancestor] appears in the [Nodes.Traversable] ancestor chain
     * of [descendant]. Uses [visitAncestors] which crosses LayoutNode boundaries
     * upward; cost is O(D) where D is the tree depth.
     */
    private fun isAncestorOf(ancestor: Modifier.Node, descendant: Modifier.Node): Boolean {
        var found = false
        descendant.visitAncestors(Nodes.Traversable) { if (it === ancestor) found = true }
        return found
    }

    private fun connectPair(source: Modifier.Node, target: TraversableNode): Boolean {
        val column: RootColumnOverflowColumnNode
        val scroll: Modifier.Node
        if (source is RootColumnOverflowColumnNode) {
            val targetNode = target as? Modifier.Node ?: return false
            if (targetNode !in activeVerticalScrollables) return false
            column = source
            scroll = targetNode
        } else {
            if (source !in activeVerticalScrollables) return false
            if (target !is RootColumnOverflowColumnNode) return false
            column = target
            scroll = source
        }
        val columnSet = verticalScrollableColumns.getOrPut(column) { mutableSetOf() }
        // A scrollable page can grow unbounded, so any pending scale request for this
        // column is dropped immediately and the page exits scaling.
        if (!columnSet.add(scroll)) return false
        // Maintain the reverse index so deactivation/detach can find associated Columns
        // in O(associated Columns) instead of scanning every Column entry.
        scrollToColumns.getOrPut(scroll) { mutableSetOf() }.add(column)
        return scaleRequests.remove(column) != null
    }

    private fun applyTargetScale() {
        var targetScale = MaxScaleFactor
        for (requestedScale in scaleRequests.values) {
            targetScale = min(targetScale, requestedScale)
        }
        if (abs(targetScale - currentScaleFactor) <= ScaleEpsilon) {
            return
        }
        val oldScale = currentScaleFactor
        currentScaleFactor = targetScale
        if (targetScale < MaxScaleFactor) {
            kLog.d(
                "OverflowScale:applyTargetScale scale oldScale=$oldScale targetScale=$targetScale"
            )
            onScaleRequest?.invoke(targetScale)
        } else {
            kLog.d("OverflowScale:applyTargetScale reset oldScale=$oldScale")
            onResetRequest?.invoke()
        }
    }

    /**
     * Private root Column overflow scope node. Its [traverseKey] is the reporter object
     * itself so that vertical scrollables can be paired to their owning root Column via
     * typed [Nodes.Traversable] traversal. On attach it registers itself and schedules a
     * batched connection; on detach it is disposed (scale request + association removed).
     */
    private class RootColumnOverflowColumnNode : Modifier.Node(), TraversableNode {
        override val traverseKey: Any = RootColumnOverflowReporter

        override fun onAttach() {
            // Register in the attached set so Scroll-side cross-checks can discover
            // this Column. Connection is deferred to a batched sideEffect so it runs
            // after the current modifier tree diff completes; the reconciliation
            // re-checks isAttached because the node may have detached by then.
            attachedColumns.add(this)
            scheduleConnection(this)
        }

        override fun onDetach() {
            disposeColumn(this)
        }
    }
}
