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
 * Bulk builders (visual / DFS order, initial-focus scan) must warm once and use the map —
 * never N× live walks on the main thread (THREAD_BLOCK_6S).
 */
internal fun shouldLiveResolveSemanticsId(
    contentInvalidated: Boolean,
    inBulkTraversal: Boolean,
): Boolean = contentInvalidated && !inBulkTraversal

/**
 * Warm / allSemanticsNodes policy when the tree may exceed [TREE_SIZE_CAP]-style limits.
 *
 * Over-cap deliberately leaves the full map unset; without sticky epoch tracking, every layout
 * warm would recount + rebuild an ephemeral map. [SkipOverCapAlreadySynced] avoids that when
 * structure is unchanged since the last over-cap ExportTree sync.
 *
 * **Two-pass callers (warm / allSemanticsNodes):**
 * 1. Early probe with a dummy [nodeCount] (e.g. `0`): only act on [UseCachedMap] /
 *    [SkipOverCapAlreadySynced] (those branches ignore [nodeCount]). If the result is
 *    [RebuildUnderCap] or [SyncExportOnlyOverCap], that does **not** mean the tree is under/over
 *    cap — it only means a real [nodeCount] is required next.
 * 2. After `countSemanticsNodesInHierarchy()`, call again with the real count and honor
 *    [RebuildUnderCap] / [SyncExportOnlyOverCap].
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

internal val DefaultFakeNodeBounds = Rect(0f, 0f, 10f, 10f)

/**
 * Counts semantics nodes without computing bounds (cheap). Used to avoid calling
 * [getAllHierarchicalTraversalSemanticsNodesToMap] on huge trees when the count already exceeds our cap.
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
