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
 * - **NavHost depth shrink** ([new].size < [old].size): back.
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
            seedIfEmpty(newSignatures)
            return false
        }

        if (newSignatures.size < oldSignatures.size) {
            reconcileStackAfterPop(newSignatures)
            return true
        }

        if (oldSignatures.size == 1 && newSignatures.size == 1) {
            val oldTop = oldSignatures.first()
            val newTop = newSignatures.first()
            val isBack =
                routeStack.size >= 2 &&
                    routeStack[routeStack.size - 2] == newTop &&
                    routeStack.last() == oldTop
            if (isBack) {
                routeStack.removeLast()
                return true
            }
            if (routeStack.lastOrNull() != newTop) {
                routeStack.addLast(newTop)
            }
            return false
        }

        reconcileStackAfterPop(newSignatures)
        return true
    }

    fun seedIfEmpty(signatures: Set<String>) {
        if (routeStack.isNotEmpty() || signatures.size != 1) return
        routeStack.addLast(signatures.first())
    }

    private fun reconcileStackAfterPop(currentSignatures: Set<String>) {
        if (currentSignatures.size != 1) return
        val top = currentSignatures.first()
        while (routeStack.size > 1 && routeStack.last() != top) {
            routeStack.removeLast()
        }
        if (routeStack.isEmpty()) {
            routeStack.addLast(top)
        }
    }
}
