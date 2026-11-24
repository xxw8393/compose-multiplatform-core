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

package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull

internal class SemanticsNodeWithAdjustedBounds(
    val semanticsNode: SemanticsNode,
    val adjustedBounds: Rect
)

/**
 * Inspect / FindById cache policy for a single semantics id (local entry refresh, not full rebuild).
 *
 * When [contentInvalidated] (structure-query soft invalidate after onSemanticsChange), the cached
 * wrapper for that id may still hold the previous ContentDescription / actions (e.g. play→pause with
 * a stable id). Prefer [live] from the current tree; never fall back to [cached] for semantic
 * payload. Caller should `put(id, live)` to refresh only that map entry. When content is still
 * valid, [cached] may be reused for geometry-only refresh.
 */
internal fun <T> selectSemanticsNodeForIdQuery(
    contentInvalidated: Boolean,
    cached: T?,
    live: T?,
): T? {
    if (contentInvalidated) return live
    return cached ?: live
}

/**
 * Whether [androidx.compose.ui.platform.accessibility] id lookup may run an O(n) live tree walk.
 *
 * Soft-invalidate correctness (play→pause) needs live resolve for **single-id** FindById.
 * After that id is refreshed for the current invalidate generation, repeat queries must reuse
 * the map entry (UI Viewer re-queries the same tail id without walking from root each time).
 * Bulk builders (visual / DFS order, initial-focus scan) must warm once and use the map —
 * never N× live walks on the main thread (THREAD_BLOCK_6S).
 */
internal fun shouldLiveResolveSemanticsId(
    contentInvalidated: Boolean,
    inBulkTraversal: Boolean,
    idAlreadyRefreshedSinceInvalidate: Boolean = false,
): Boolean = contentInvalidated && !inBulkTraversal && !idAlreadyRefreshedSinceInvalidate

/** Shared window for layout-driven focus-rect PAGE_CONTENT + coalesced catch-up. */
internal const val LAYOUT_FOCUS_BOUNDS_COALESCE_MS: Long = 50L

/**
 * Layout hot path ([AccessibilityMediator.onLayoutChange]) must decide PAGE_CONTENT
 * refresh **without** live tree walks. Prefer [isSemanticsIdOnAncestorChain] via
 * [SemanticsOwner.get] (LayoutNode parentInfo, O(depth)); a11y map / changedNode are
 * fallbacks only — never [resolveLiveSemanticsNodeById] on the sync path.
 */
internal fun shouldRefreshAccessibilityBoundsOnLayoutChange(
    focusedId: Int,
    layoutSemanticsId: Int,
    layoutIsAncestorOfFocused: Boolean,
    focusedIsAncestorOfLayout: Boolean,
): Boolean {
    if (focusedId == -1) return false
    if (layoutSemanticsId == focusedId) return true
    return layoutIsAncestorOfFocused || focusedIsAncestorOfLayout
}

/**
 * Walk [parentOf] from [startId] toward root. Used with Owner LayoutNode.semanticsId
 * chains (O(depth), no semantics-map / hierarchicalTraversal).
 */
internal fun isSemanticsIdOnAncestorChain(
    ancestorId: Int,
    startId: Int,
    parentOf: (Int) -> Int?,
): Boolean {
    if (ancestorId == startId) return true
    var id = parentOf(startId)
    var guard = 0
    while (id != null && guard++ < 256) {
        if (id == ancestorId) return true
        id = parentOf(id)
    }
    return false
}

/**
 * Focus id absent from the a11y snapshot map: coalesce one catch-up so later layout
 * frames can O(1) refresh bounds. Does not restore per-callback live walks.
 */
internal fun shouldScheduleCoalescedFocusBoundsRefresh(
    focusedId: Int,
    focusedPresentInMap: Boolean,
): Boolean = focusedId > 0 && !focusedPresentInMap

/**
 * Over-cap / no durable map: layout miss must still gate on Owner ancestor relation to focus.
 * Unrelated Spacer / sibling geometry must not schedule focus catch-up or PAGE_CONTENT.
 * Same predicate as [shouldRefreshAccessibilityBoundsOnLayoutChange].
 */
internal fun shouldRefreshFocusBoundsOnLayoutMapMiss(
    focusedId: Int,
    layoutSemanticsId: Int,
    layoutIsAncestorOfFocused: Boolean,
    focusedIsAncestorOfLayout: Boolean,
): Boolean =
    shouldRefreshAccessibilityBoundsOnLayoutChange(
        focusedId = focusedId,
        layoutSemanticsId = layoutSemanticsId,
        layoutIsAncestorOfFocused = layoutIsAncestorOfFocused,
        focusedIsAncestorOfLayout = focusedIsAncestorOfLayout,
    )

/**
 * After refreshing the focused entry, emit PAGE_CONTENT only when the clipped rect meaningfully
 * changed (or there was no prior rect). Avoids spam from coalesced catch-up that re-resolved the
 * same geometry.
 */
internal fun shouldEmitFocusBoundsPageContent(
    previousBounds: androidx.compose.ui.geometry.Rect?,
    nextBounds: androidx.compose.ui.geometry.Rect?,
): Boolean {
    if (nextBounds == null) return false
    if (previousBounds == null) return true
    return shouldInvalidateNavigationOrderOnBoundsChange(previous = previousBounds, next = nextBounds)
}

/**
 * Coalesce catch-up: full warm only when it can rebuild an under-cap table.
 * Over-cap sticky / already-valid map → skip warm, go straight to single-id live.
 */
internal fun shouldWarmBeforeCoalescedFocusLiveResolve(
    mapPresent: Boolean,
    contentInvalidated: Boolean,
    overCapAlreadySyncedThisEpoch: Boolean,
): Boolean {
    if (overCapAlreadySyncedThisEpoch) return false
    if (mapPresent && !contentInvalidated) return false
    return true
}

/**
 * Soft-invalidate per-id refresh bookkeeping: [refreshedAtEpoch] matches [structureEpoch] only
 * when this id was live-resolved since the last content invalidate (cleared on each mark).
 */
internal fun isSemanticsIdRefreshedAtStructureEpoch(
    refreshedAtEpoch: Int?,
    structureEpoch: Int,
): Boolean = refreshedAtEpoch != null && refreshedAtEpoch == structureEpoch

/**
 * Where to store a single-id live refresh when soft-invalidate FindById succeeds.
 *
 * Must **not** fabricate a sparse [_allSemanticsNodes]: map presence means "durable full
 * table" for warm / UseCachedMap. UI Viewer with no table yet uses a separate per-id cache
 * cleared with the structure-epoch refresh marks.
 */
internal enum class SemanticsIdQueryStoreTarget {
    DurableMap,
    SparseLiveCache,
}

internal fun semanticsIdQueryStoreTarget(
    durableMapPresent: Boolean,
): SemanticsIdQueryStoreTarget =
    if (durableMapPresent) {
        SemanticsIdQueryStoreTarget.DurableMap
    } else {
        SemanticsIdQueryStoreTarget.SparseLiveCache
    }

/**
 * Reuse after this id was live-refreshed for the current structure epoch: durable map entry
 * first, else sparse live cache (map-absent UI Viewer / over-cap). Null → caller may live once.
 */
internal fun <T> reusedSemanticsNodeAfterIdRefresh(
    durableMapEntry: T?,
    sparseLiveEntry: T?,
): T? = durableMapEntry ?: sparseLiveEntry

/**
 * Visual/DFS navigation pools are keyed by [requestRootId]. A cache hit requires both a present
 * list and matching root — subtree searches must not reuse / poison the page-root pool.
 */
internal fun navigationOrderCacheHit(
    cachedRootId: Int,
    hasCache: Boolean,
    requestRootId: Int,
): Boolean = hasCache && cachedRootId == requestRootId

/**
 * Layout-only geometry updates must drop visual/DFS order pools: they are keyed only by rootId,
 * so a same-id B↔C coordinate swap would still cache-hit A→B→C after rects move.
 *
 * [previous] null (no prior map entry) always invalidates — cannot prove order is still valid.
 *
 * Prefer [shouldInvalidateNavigationOrderOnLayoutBounds] on the layout path: compare against
 * **sort-time** rects (pool), not the last per-callback map put — otherwise 1px steps never
 * cross [epsilon] while still swapping neighbors.
 */
internal fun shouldInvalidateNavigationOrderOnBoundsChange(
    previous: Rect?,
    next: Rect,
    epsilon: Float = 1f,
): Boolean {
    if (previous == null) return true
    return kotlin.math.abs(previous.left - next.left) > epsilon ||
        kotlin.math.abs(previous.top - next.top) > epsilon ||
        kotlin.math.abs(previous.width - next.width) > epsilon ||
        kotlin.math.abs(previous.height - next.height) > epsilon
}

/**
 * Layout hot-path order-cache policy: baseline is bounds captured when the visual/DFS pool was
 * built ([sortTimeBounds]); fall back to last map put only when the id is absent from pools.
 * Both null (map miss / over-cap, no durable table) → invalidate.
 */
internal fun shouldInvalidateNavigationOrderOnLayoutBounds(
    sortTimeBounds: Rect?,
    lastLayoutBounds: Rect?,
    next: Rect,
    epsilon: Float = 1f,
): Boolean =
    shouldInvalidateNavigationOrderOnBoundsChange(
        previous = sortTimeBounds ?: lastLayoutBounds,
        next = next,
        epsilon = epsilon,
    )

/**
 * Over-cap sticky / map miss: cannot compare rects. Drop order pools only when one is present
 * (clear is cheap; avoids forcing a full map rebuild).
 */
internal fun shouldInvalidateNavigationOrderOnMapMiss(
    hasNavigationOrderCache: Boolean,
): Boolean = hasNavigationOrderCache

/**
 * Sibling reading-order compare for visual navigation (TraversalIndex, then same-row LTR/RTL).
 * [rowTolerance] matches [AccessibilityMediator.getNodesInVisualOrder] (10px).
 */
internal fun compareVisualReadingOrder(
    aLeft: Float,
    aTop: Float,
    aRight: Float,
    bLeft: Float,
    bTop: Float,
    bRight: Float,
    traversalIndexA: Float = 0f,
    traversalIndexB: Float = 0f,
    rtl: Boolean = false,
    rowTolerance: Float = 10f,
): Int {
    if (traversalIndexA != traversalIndexB) return traversalIndexA.compareTo(traversalIndexB)
    val topDiff = aTop - bTop
    if (kotlin.math.abs(topDiff) > rowTolerance) return topDiff.compareTo(0f)
    return if (rtl) bRight.compareTo(aRight) else aLeft.compareTo(bLeft)
}

/** Linear forward step in a visual-order id list (e.g. A→ next after fixed-id button swap). */
internal fun nextFocusableIdInOrder(orderedIds: List<Int>, fromId: Int): Int? {
    val index = orderedIds.indexOf(fromId)
    if (index < 0 || index + 1 >= orderedIds.size) return null
    return orderedIds[index + 1]
}

/**
 * Stable-scan host landing id after deferred navigation-order flush + re-resolve.
 *
 * Same-count A→B replacements during the scan only set [pendingInvalidate]; a stale order
 * pool can still yield removed id A. Emit to the host only when [presentInCurrentTree].
 */
internal fun confirmStableLandingFocusIdForHost(
    resolvedLandingId: Int,
    presentInCurrentTree: Boolean,
): Int {
    if (resolvedLandingId <= 0 || !presentInCurrentTree) return -1
    return resolvedLandingId
}

/**
 * Warm / allSemanticsNodes policy when the tree may exceed [TREE_SIZE_CAP]-style limits.
 *
 * Over-cap deliberately leaves the full map unset; without sticky epoch tracking, every layout
 * warm would rebuild an ephemeral map. [SkipOverCapAlreadySynced] avoids that when structure is
 * unchanged since the last over-cap ExportTree sync.
 *
 * **Preferred callers (warm / allSemanticsNodes):**
 * 1. Early probe with a dummy [nodeCount] (e.g. `0`): only act on [UseCachedMap] /
 *    [SkipOverCapAlreadySynced] (those branches ignore [nodeCount]).
 * 2. Build **one** hierarchical snapshot, then call again with `snapshot.size` and honor
 *    [RebuildUnderCap] / [SyncExportOnlyOverCap] — avoid a prior `countSemanticsNodesInHierarchy()`
 *    walk that would double-traverse the tree.
 */
internal enum class SemanticsWarmCapDecision {
    UseCachedMap,
    SkipOverCapAlreadySynced,
    RebuildUnderCap,
    SyncExportOnlyOverCap,
}

internal fun decideSemanticsWarmCap(
    mapPresent: Boolean,
    contentInvalidated: Boolean,
    nodeCount: Int,
    cap: Int,
    structureEpoch: Int,
    overCapSyncedEpoch: Int,
): SemanticsWarmCapDecision {
    if (mapPresent && !contentInvalidated) return SemanticsWarmCapDecision.UseCachedMap
    if (!contentInvalidated &&
        !mapPresent &&
        overCapSyncedEpoch == structureEpoch
    ) {
        return SemanticsWarmCapDecision.SkipOverCapAlreadySynced
    }
    return if (nodeCount > cap) {
        SemanticsWarmCapDecision.SyncExportOnlyOverCap
    } else {
        SemanticsWarmCapDecision.RebuildUnderCap
    }
}

/**
 * Durable map presence after applying a warm decision.
 *
 * [SemanticsWarmCapDecision.SyncExportOnlyOverCap] must clear any prior under-cap table: leaving
 * it would make the next early probe return [SemanticsWarmCapDecision.UseCachedMap] and miss
 * nodes that only exist in the over-cap snapshot (e.g. button X added as the tree crossed the
 * cap).
 */
internal fun mapPresentAfterSemanticsWarmCap(
    decision: SemanticsWarmCapDecision,
    mapPresentBefore: Boolean,
): Boolean =
    when (decision) {
        SemanticsWarmCapDecision.SyncExportOnlyOverCap,
        SemanticsWarmCapDecision.SkipOverCapAlreadySynced -> false
        SemanticsWarmCapDecision.RebuildUnderCap -> true
        SemanticsWarmCapDecision.UseCachedMap -> mapPresentBefore
    }

internal val DefaultFakeNodeBounds = Rect(0f, 0f, 10f, 10f)

/**
 * Counts semantics nodes without computing bounds (cheap). Prefer a single
 * [getAllHierarchicalTraversalSemanticsNodesToMap] + `size` for warm/allSemanticsNodes;
 * keep this for size-stability probes (e.g. stable scan) that must not build adjusted bounds.
 */
internal fun SemanticsOwner.countSemanticsNodesInHierarchy(): Int =
    unmergedRootSemanticsNode
        .hierarchicalTraversal {
            (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake
        }
        .count()

internal fun SemanticsOwner.getAllHierarchicalTraversalSemanticsNodesToMap(): Map<Int, SemanticsNodeWithAdjustedBounds> =
    unmergedRootSemanticsNode
        .hierarchicalTraversal {
            (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake
        }
        .associateBy(
            keySelector = { it.id },
            valueTransform = { node ->
                node.toSemanticsNodeWithAdjustedBounds()
            }
        )

/**
 * Returns whether the semantics node with [SemanticsProperties.Focused] is an editable text input
 * (e.g. TextField), by checking [SemanticsProperties.EditableText] or [SemanticsActions.SetText].
 *
 * Used by IME keyboard-hide handling ([androidx.compose.ui.scene.ComposeSceneFocusManager.hasFocusedNonTextInput])
 * when a [SemanticsOwner] is available. When it is null (fusion before provider registration),
 * the same decision uses [androidx.compose.ui.scene.isActiveFocusOnTextInput] on [FocusOwner].
 * Distinguishes "TextField lost focus" from "focus moved to a non-text control" (e.g. Tab to Button):
 * only the former should trigger [androidx.compose.ui.platform.InteropContentWrappingDelegate.onKeyboardHide].
 * Does not compute bounds; for accessibility input focus with screen coordinates use
 * [findFocusedInputSemanticsNodeWithAdjustedBounds].
 */
internal fun SemanticsOwner.isFocusedSemanticsNodeEditableText(): Boolean {
    val focused = unmergedRootSemanticsNode
        .hierarchicalTraversal {
            (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake
        }
        .firstOrNull { it.unmergedConfig.getOrNull(SemanticsProperties.Focused) == true }
        ?: return false
    val config = focused.config
    val unmergedConfig = focused.unmergedConfig
    return config.contains(SemanticsProperties.EditableText) ||
        unmergedConfig.contains(SemanticsProperties.EditableText) ||
        config.contains(SemanticsActions.SetText) ||
        unmergedConfig.contains(SemanticsActions.SetText)
}

/**
 * Finds the node with [SemanticsProperties.Focused] == true without computing adjusted bounds for every
 * traversed node (stops at first match).
 */
internal fun SemanticsOwner.findFocusedInputSemanticsNodeWithAdjustedBounds(): SemanticsNodeWithAdjustedBounds? {
    val node = unmergedRootSemanticsNode
        .hierarchicalTraversal {
            (it.layoutNode.isPlaced && it.layoutNode.isAttached) || it.isFake
        }
        .firstOrNull { it.unmergedConfig.getOrNull(SemanticsProperties.Focused) == true }
    return node?.toSemanticsNodeWithAdjustedBounds()
}

internal fun SemanticsOwner.findSemanticsNodeWithAdjustedBoundsById(
    id: Int,
    allowUnplaced: Boolean = false
): SemanticsNodeWithAdjustedBounds? {
    if (unmergedRootSemanticsNode.id == id) {
        return unmergedRootSemanticsNode.toSemanticsNodeWithAdjustedBounds()
    }
    val sequence = unmergedRootSemanticsNode.hierarchicalTraversal {
        (it.layoutNode.isAttached && (allowUnplaced || it.layoutNode.isPlaced)) || it.isFake
    }
    val node = sequence.firstOrNull { it.id == id }
    return node?.toSemanticsNodeWithAdjustedBounds()
}

/** Returns host-local bounds, clipped to the Compose root's viewport. */
internal fun SemanticsNode.accessibilityBoundsInRoot(): Rect {
    val coordinates = layoutInfo.coordinates
    if (!coordinates.isAttached) return Rect.Zero
    val rootSize = coordinates.findRootCoordinates().size
    val rootBounds = Rect(0f, 0f, rootSize.width.toFloat(), rootSize.height.toFloat())
    val bounds = boundsInRoot.intersect(rootBounds)
    return if (bounds.isEmpty) Rect.Zero else bounds
}

internal fun SemanticsNode.toSemanticsNodeWithAdjustedBounds(): SemanticsNodeWithAdjustedBounds {
    // P0 Fix: If the node itself is not placed, it's invisible.
    // This happens for recycled items in LazyRow/LazyColumn.
    if (!isFake && !layoutNode.isPlaced) {
        return SemanticsNodeWithAdjustedBounds(this, Rect.Zero)
    }

    val bounds = if (isFake) {
        val parentNode = parent
        // use parent bounds for fake node
        if (parentNode?.layoutInfo?.isPlaced == true) {
            parentNode.accessibilityBoundsInRoot()
        } else {
            DefaultFakeNodeBounds
        }
    } else {
        // Keep the existing parent-bound clipping in the same host-local coordinate space.
        var currentBounds = accessibilityBoundsInRoot()
        var p = parent
        while (p != null) {
            if (p.layoutNode.isPlaced) {
                val pr = p.accessibilityBoundsInRoot()
                val newL = maxOf(currentBounds.left, pr.left)
                val newT = maxOf(currentBounds.top, pr.top)
                val newR = minOf(currentBounds.right, pr.right)
                val newB = minOf(currentBounds.bottom, pr.bottom)
                
                if (newL >= newR || newT >= newB) {
                    currentBounds = Rect.Zero
                    break
                }
                currentBounds = Rect(newL, newT, newR, newB)
            } else {
                currentBounds = Rect.Zero
                break
            }
            p = p.parent
        }
        currentBounds
    }
    return SemanticsNodeWithAdjustedBounds(this, bounds)
}

internal fun SemanticsNode.hierarchicalTraversal(predicate: (SemanticsNode) -> Boolean) =
    hierarchicalTraversal(predicate) { replacedChildren }

// hierarchical traversal (ArrayDeque: avoid MutableList.removeFirst O(n) per pop → O(n²) BFS).
private fun <T> T.hierarchicalTraversal(
    predicate: (T) -> Boolean,
    children: T.() -> Collection<T>
) = sequence {
    val queue = ArrayDeque<T>()
    queue.add(this@hierarchicalTraversal)
    while (queue.isNotEmpty()) {
        val node = queue.removeFirst()
        if (predicate(node)) {
            yield(node)
            queue.addAll(node.children())
        }
    }
}
