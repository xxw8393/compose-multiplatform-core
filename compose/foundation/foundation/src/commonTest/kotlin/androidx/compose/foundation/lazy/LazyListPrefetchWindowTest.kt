/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

@file:Suppress("DEPRECATION") // b/420551535

package androidx.compose.foundation.lazy

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState.PrefetchHandle
import androidx.compose.foundation.lazy.layout.PromotablePrefetchHandle
import androidx.compose.ui.unit.Constraints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalFoundationApi::class)
class LazyListPrefetchWindowTest {
    private class Handle(val index: Int, val adjacent: Boolean) : PromotablePrefetchHandle {
        var cancelled = false
        var promoted = false

        override fun cancel() {
            check(!cancelled)
            cancelled = true
        }
        override fun promote() { promoted = true }
        override fun markAsUrgent() {}
    }

    private class Scope : LazyListWindowScope {
        override var prefetchConstraints = Constraints(maxWidth = 100)
        val handles = mutableListOf<Handle>()
        val keys = mutableMapOf<Int, Any>()
        override fun itemKey(index: Int) = keys[index] ?: index
        override fun scheduleLookahead(index: Int) = Handle(index, false).also { handles.add(it) }
        override fun schedulePrefetch(
            index: Int,
            onPrefetchFinished: (LazyListPrefetchResultScope.() -> Unit)?,
        ) = Handle(index, true).also { handles.add(it) }
        val active get() = handles.filterNot { it.cancelled }
    }

    private val scope = Scope()
    private val window = LazyListPrefetchWindow()

    private fun move(
        first: Int,
        last: Int,
        total: Int,
        forward: Boolean = true,
        refresh: Boolean = true,
    ): PrefetchHandle? {
        val info = object : LazyListLayoutInfo {
            override val totalItemsCount = total
            override val viewportStartOffset = 0
            override val viewportEndOffset = 100
            override val visibleItemsInfo = (first..last).map { i ->
                object : LazyListItemInfo {
                    override val index = i
                    override val key = i
                    override val offset = 0
                    override val size = 50
                }
            }
        }
        return window.update(scope, info, if (forward) -1f else 1f, refresh)
    }

    @Test
    fun fourPositionsOverlapAndPromoteWithoutRestarting() {
        move(8, 10, 30)
        assertEquals(listOf(11, 12, 13, 14), scope.active.map { it.index })
        assertEquals(listOf(11), scope.active.filter { it.adjacent }.map { it.index })
        val answer = scope.active[1]
        move(8, 10, 30, refresh = false)
        assertSame(answer, move(9, 11, 30))
        assertTrue(answer.promoted)
        assertEquals(listOf(12, 13, 14, 15), scope.active.map { it.index })
        assertEquals(5, scope.handles.size)
    }

    @Test
    fun reverseJumpAndBothListEndsDiscardOldWork() {
        move(8, 10, 30)
        move(8, 10, 30, forward = false)
        assertEquals(listOf(7, 6, 5, 4), scope.active.map { it.index })
        move(1, 3, 30, forward = false)
        assertEquals(listOf(0), scope.active.map { it.index })
        move(0, 2, 30, forward = false)
        assertTrue(scope.active.isEmpty())
        move(26, 28, 30)
        assertEquals(listOf(29), scope.active.map { it.index })
        move(27, 29, 30)
        assertTrue(scope.active.isEmpty())
    }

    @Test
    fun sameCountReplacementConstraintsAndDisposalReleaseInvalidHandles() {
        move(8, 10, 30)
        val original = scope.active.toList()
        scope.keys[13] = "replacement"
        move(8, 10, 30)
        assertTrue(original[2].cancelled)
        assertEquals(listOf(11, 12, 14), original.filterNot { it.cancelled }.map { it.index })
        val beforeResize = scope.active.toList()
        scope.prefetchConstraints = Constraints(maxWidth = 80)
        move(8, 10, 30, refresh = false)
        assertTrue(beforeResize.all { it.cancelled })
        move(8, 10, 12)
        assertEquals(listOf(11), scope.active.map { it.index })
        move(0, -1, 0)
        assertTrue(scope.active.isEmpty())
        move(1, 2, 12)
        window.clear()
        window.clear()
        assertTrue(scope.active.isEmpty())
    }

    @Test
    fun stationaryEdgeNearEndSurvivesCountGrowThenShrinkWithoutRefresh() {
        // Stationary forward visible edge (8..10) near the old end of a 12-item
        // list: only the adjacent nearest slot (11) is in range.
        move(8, 10, 12)
        assertEquals(listOf(11), scope.active.map { it.index })
        val nearestHandle = scope.active.single()

        // totalItemsCount grows to 16 with refresh=false; the stationary edge
        // keeps nearest==11 while the changed count bypasses the early-return,
        // so the previously-missing positions 12..14 get scheduled up to the
        // four-position cap and the still-valid nearest handle is reused.
        move(8, 10, 16, refresh = false)
        assertEquals(listOf(11, 12, 13, 14), scope.active.map { it.index })
        assertEquals(4, scope.active.size)
        assertSame(nearestHandle, scope.active.first { it.index == 11 })
        assertTrue(nearestHandle.promoted)
        val twelve = scope.active.first { it.index == 12 }
        val thirteen = scope.active.first { it.index == 13 }
        val fourteen = scope.active.first { it.index == 14 }

        // totalItemsCount shrinks to 13 with refresh=false; out-of-range handles
        // (13, 14) are cancelled while still-valid handles (11, 12) are reused
        // by identity and no new handles are allocated.
        move(8, 10, 13, refresh = false)
        assertEquals(listOf(11, 12), scope.active.map { it.index })
        assertSame(nearestHandle, scope.active.first { it.index == 11 })
        assertSame(twelve, scope.active.first { it.index == 12 })
        assertTrue(thirteen.cancelled)
        assertTrue(fourteen.cancelled)
        assertEquals(4, scope.handles.size)
    }
}
