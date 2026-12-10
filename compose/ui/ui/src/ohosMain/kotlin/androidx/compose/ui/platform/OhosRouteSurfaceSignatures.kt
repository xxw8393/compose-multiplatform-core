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

import androidx.compose.ui.platform.accessibility.SemanticsNodeWithAdjustedBounds
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull

/** Shared IsRouteNode signature logic for memory trim and accessibility navigation detection. */
internal object OhosRouteSurfaceSignatures {
    fun fromSemanticsOwner(owner: SemanticsOwner): Set<String> =
        fromSemanticsNodes(owner.getAllSemanticsNodes(mergingEnabled = false))

    fun fromSemanticsNodes(nodes: Iterable<androidx.compose.ui.semantics.SemanticsNode>): Set<String> =
        nodes
            .filter { it.config.contains(SemanticsProperties.IsRouteNode) }
            .map { node ->
                node.config.getOrNull(SemanticsProperties.NavigationBackStackEntryId)?.let { "entry:$it" }
                    ?: "id:${node.id}"
            }
            .toSet()

    fun fromAccessibilityTree(
        nodes: Map<Int, SemanticsNodeWithAdjustedBounds>,
    ): Set<String> =
        nodes.values
            .filter { it.semanticsNode.unmergedConfig.contains(SemanticsProperties.IsRouteNode) }
            .map { wrapper ->
                wrapper.semanticsNode.unmergedConfig
                    .getOrNull(SemanticsProperties.NavigationBackStackEntryId)
                    ?.let { "entry:$it" }
                    ?: "id:${wrapper.semanticsNode.id}"
            }
            .toSet()

    fun hasRouteChanged(oldSignatures: Set<String>, newSignatures: Set<String>): Boolean =
        oldSignatures != newSignatures &&
            (oldSignatures.isNotEmpty() || newSignatures.isNotEmpty())

    /** True when at least one route surface left the back stack (safe to reclaim its memory). */
    fun hasRouteLeft(oldSignatures: Set<String>, newSignatures: Set<String>): Boolean =
        (oldSignatures - newSignatures).isNotEmpty()
}

/**
 * Infers back vs forward from semantics route signatures alone (no app route strings).
 *
 * - **AnimatedContent / single [IsRouteNode]**: maintains a route stack; pop to the previous
 *   signature is back (reclaim leaving screen memory).
 * - **AnimatedContent dual frame**: both routes can appear briefly; size shrink alone is **not**
 *   back (forward settle must push the new top so the real Back can reclaim).
 * - **NavHost**: growth pushes new entries; shrink that restores a prior stack entry is back.
 */
internal class OhosRouteNavigationTracker {
    private val routeStack = ArrayDeque<String>()

    /**
     * @return true when the transition left a route and the user navigated **back** (or stack
     *   shrank) so post-transition L2 invalidate will not blank the newly visible forward screen.
     */
    fun shouldReclaimLeavingRouteMemory(
        oldSignatures: Set<String>,
        newSignatures: Set<String>,
    ): Boolean {
        if (!OhosRouteSurfaceSignatures.hasRouteLeft(oldSignatures, newSignatures)) {
            // Forward growth (e.g. main → {main, detail}): keep stack aligned so Back can reclaim.
            noteForwardGrowth(oldSignatures, newSignatures)
            return false
        }

        if (oldSignatures.size == 1 && newSignatures.size == 1) {
            return handleSingleToSingle(oldSignatures.first(), newSignatures.first())
        }

        // Settle to one surface: AnimatedContent dual frame or NavHost pop to a single entry.
        if (newSignatures.size == 1) {
            val newTop = newSignatures.first()
            val left = oldSignatures - newSignatures
            ensureSeedFrom(oldSignatures)
            // Back: stack top was among the routes that left, and newTop is the previous entry.
            if (
                routeStack.size >= 2 &&
                    newTop in routeStack &&
                    routeStack.last() in left
            ) {
                while (routeStack.isNotEmpty() && routeStack.last() != newTop) {
                    routeStack.removeLast()
                }
                return true
            }
            // Forward settle (both → detail): push/clip to detail; do not reclaim as back.
            ensureStackTop(newTop)
            return false
        }

        if (newSignatures.size < oldSignatures.size) {
            reconcileStackAfterPop(newSignatures)
            return true
        }

        reconcileStackAfterPop(newSignatures)
        return true
    }

    fun seedIfEmpty(signatures: Set<String>) {
        if (routeStack.isNotEmpty() || signatures.size != 1) return
        routeStack.addLast(signatures.first())
    }

    private fun handleSingleToSingle(oldTop: String, newTop: String): Boolean {
        ensureSeedFrom(setOf(oldTop))
        val isBack =
            routeStack.size >= 2 &&
                routeStack[routeStack.size - 2] == newTop &&
                routeStack.last() == oldTop
        if (isBack) {
            routeStack.removeLast()
            return true
        }
        ensureStackTop(newTop)
        return false
    }

    private fun noteForwardGrowth(oldSignatures: Set<String>, newSignatures: Set<String>) {
        if (routeStack.isEmpty()) {
            when {
                oldSignatures.size == 1 -> routeStack.addLast(oldSignatures.first())
                newSignatures.size == 1 -> routeStack.addLast(newSignatures.first())
            }
        }
        for (added in newSignatures - oldSignatures) {
            if (routeStack.lastOrNull() != added) {
                routeStack.addLast(added)
            }
        }
    }

    private fun ensureSeedFrom(signatures: Set<String>) {
        if (routeStack.isNotEmpty()) return
        if (signatures.size == 1) {
            routeStack.addLast(signatures.first())
        }
    }

    private fun ensureStackTop(top: String) {
        if (routeStack.lastOrNull() == top) return
        if (top in routeStack) {
            while (routeStack.isNotEmpty() && routeStack.last() != top) {
                routeStack.removeLast()
            }
        } else {
            routeStack.addLast(top)
        }
    }

    private fun reconcileStackAfterPop(currentSignatures: Set<String>) {
        if (currentSignatures.size != 1) return
        ensureStackTop(currentSignatures.first())
        if (routeStack.isEmpty()) {
            routeStack.addLast(currentSignatures.first())
        }
    }
}
