/*
 * Copyright 2026 Eazytec Co., Ltd.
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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Regression for Inspect UI Viewer FindById: after structure-only soft-invalidate, the same
 * semantics id must not keep serving the previous ContentDescription (play→pause).
 * Content-dirty → prefer live and refresh that map entry only (not full-table warm).
 *
 * Bulk visual/DFS order must not live-walk per id (THREAD_BLOCK_6S after soft-invalidate).
 */
class SemanticsIdQueryCachePolicyTest {

    @Test
    fun contentInvalidated_singleIdQuery_allowsLiveResolve() {
        assertTrue(
            shouldLiveResolveSemanticsId(
                contentInvalidated = true,
                inBulkTraversal = false,
            ),
        )
    }

    @Test
    fun contentInvalidated_bulkTraversal_forbidsLiveResolve() {
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = true,
                inBulkTraversal = true,
            ),
        )
    }

    @Test
    fun contentValid_neverLiveResolvesForPolicyGate() {
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = false,
                inBulkTraversal = false,
            ),
        )
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = false,
                inBulkTraversal = true,
            ),
        )
    }

    /**
     * APP_INPUT_BLOCK: onLayoutChange must not live-walk; ancestry comes from Owner/map /
     * already-resolved nodes only.
     */
    @Test
    fun layoutChange_refreshBounds_noLiveWalkPolicy() {
        assertFalse(
            shouldRefreshAccessibilityBoundsOnLayoutChange(
                focusedId = -1,
                layoutSemanticsId = 10,
                layoutIsAncestorOfFocused = true,
                focusedIsAncestorOfLayout = true,
            ),
        )
        assertTrue(
            shouldRefreshAccessibilityBoundsOnLayoutChange(
                focusedId = 42,
                layoutSemanticsId = 42,
                layoutIsAncestorOfFocused = false,
                focusedIsAncestorOfLayout = false,
            ),
        )
        assertTrue(
            shouldRefreshAccessibilityBoundsOnLayoutChange(
                focusedId = 42,
                layoutSemanticsId = 7,
                layoutIsAncestorOfFocused = true,
                focusedIsAncestorOfLayout = false,
            ),
        )
        assertTrue(
            shouldRefreshAccessibilityBoundsOnLayoutChange(
                focusedId = 42,
                layoutSemanticsId = 99,
                layoutIsAncestorOfFocused = false,
                focusedIsAncestorOfLayout = true,
            ),
        )
        // Focus map miss → both ancestor flags false → skip sync refresh; coalesce instead
        assertFalse(
            shouldRefreshAccessibilityBoundsOnLayoutChange(
                focusedId = 42,
                layoutSemanticsId = 7,
                layoutIsAncestorOfFocused = false,
                focusedIsAncestorOfLayout = false,
            ),
        )
        // Over-cap layout miss: unrelated Spacer must not refresh focus.
        assertFalse(
            shouldRefreshFocusBoundsOnLayoutMapMiss(
                focusedId = 42,
                layoutSemanticsId = 99,
                layoutIsAncestorOfFocused = false,
                focusedIsAncestorOfLayout = false,
            ),
        )
        assertTrue(
            shouldRefreshFocusBoundsOnLayoutMapMiss(
                focusedId = 42,
                layoutSemanticsId = 7,
                layoutIsAncestorOfFocused = true,
                focusedIsAncestorOfLayout = false,
            ),
        )
        assertTrue(
            shouldEmitFocusBoundsPageContent(
                previousBounds = null,
                nextBounds = androidx.compose.ui.geometry.Rect(0f, 0f, 10f, 10f),
            ),
        )
        assertFalse(
            shouldEmitFocusBoundsPageContent(
                previousBounds = androidx.compose.ui.geometry.Rect(0f, 0f, 10f, 10f),
                nextBounds = androidx.compose.ui.geometry.Rect(0.5f, 0f, 10.5f, 10f),
            ),
        )
        assertTrue(
            shouldEmitFocusBoundsPageContent(
                previousBounds = androidx.compose.ui.geometry.Rect(0f, 0f, 10f, 10f),
                nextBounds = androidx.compose.ui.geometry.Rect(20f, 0f, 30f, 10f),
            ),
        )
        assertTrue(
            shouldScheduleCoalescedFocusBoundsRefresh(
                focusedId = 42,
                focusedPresentInMap = false,
            ),
        )
        assertFalse(
            shouldScheduleCoalescedFocusBoundsRefresh(
                focusedId = 42,
                focusedPresentInMap = true,
            ),
        )
        assertFalse(
            shouldScheduleCoalescedFocusBoundsRefresh(
                focusedId = -1,
                focusedPresentInMap = false,
            ),
        )
        // Owner LayoutNode parent chain: layout(7) ancestor of focus(42)
        val parents = mapOf(42 to 10, 10 to 7, 7 to 1)
        assertTrue(
            isSemanticsIdOnAncestorChain(
                ancestorId = 7,
                startId = 42,
                parentOf = { parents[it] },
            ),
        )
        assertFalse(
            isSemanticsIdOnAncestorChain(
                ancestorId = 99,
                startId = 42,
                parentOf = { parents[it] },
            ),
        )
        // Coalesce: skip full warm when over-cap sticky or map already valid
        assertFalse(
            shouldWarmBeforeCoalescedFocusLiveResolve(
                mapPresent = true,
                contentInvalidated = false,
                overCapAlreadySyncedThisEpoch = false,
            ),
        )
        assertFalse(
            shouldWarmBeforeCoalescedFocusLiveResolve(
                mapPresent = false,
                contentInvalidated = true,
                overCapAlreadySyncedThisEpoch = true,
            ),
        )
        assertTrue(
            shouldWarmBeforeCoalescedFocusLiveResolve(
                mapPresent = false,
                contentInvalidated = true,
                overCapAlreadySyncedThisEpoch = false,
            ),
        )
        assertEquals(50L, LAYOUT_FOCUS_BOUNDS_COALESCE_MS)
    }

    /**
     * P2: After UI Viewer soft-invalidate, once an id was live-refreshed, repeat queries of the
     * same tail id must not walk from the root again.
     */
    @Test
    fun contentInvalidated_sameIdAlreadyRefreshed_skipsLiveResolve() {
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = true,
                inBulkTraversal = false,
                idAlreadyRefreshedSinceInvalidate = true,
            ),
        )
        assertTrue(
            isSemanticsIdRefreshedAtStructureEpoch(
                refreshedAtEpoch = 7,
                structureEpoch = 7,
            ),
        )
        assertFalse(
            isSemanticsIdRefreshedAtStructureEpoch(
                refreshedAtEpoch = 6,
                structureEpoch = 7,
            ),
        )
        assertFalse(
            isSemanticsIdRefreshedAtStructureEpoch(
                refreshedAtEpoch = null,
                structureEpoch = 7,
            ),
        )
    }

    /**
     * P2: UI Viewer with no durable node table must still reuse the first live FindById via a
     * sparse cache — marking only the structure epoch leaves the next same-id query walking
     * from root again (_allSemanticsNodes?.put is a no-op when the map is null).
     */
    @Test
    fun noDurableMap_sameIdRefresh_reusesSparseLiveCacheNotRootWalk() {
        assertEquals(
            SemanticsIdQueryStoreTarget.SparseLiveCache,
            semanticsIdQueryStoreTarget(durableMapPresent = false),
        )
        assertEquals(
            SemanticsIdQueryStoreTarget.DurableMap,
            semanticsIdQueryStoreTarget(durableMapPresent = true),
        )
        val sparse = "live-tail"
        assertSame(
            sparse,
            reusedSemanticsNodeAfterIdRefresh(
                durableMapEntry = null,
                sparseLiveEntry = sparse,
            ),
        )
        assertSame(
            "map-hit",
            reusedSemanticsNodeAfterIdRefresh(
                durableMapEntry = "map-hit",
                sparseLiveEntry = sparse,
            ),
        )
        assertNull(
            reusedSemanticsNodeAfterIdRefresh<String>(
                durableMapEntry = null,
                sparseLiveEntry = null,
            ),
        )
        // Epoch alone without a reusable entry → policy still says skip live only when an
        // entry exists; callers must store into sparse when durable map is absent.
        assertTrue(
            isSemanticsIdRefreshedAtStructureEpoch(refreshedAtEpoch = 3, structureEpoch = 3),
        )
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = true,
                inBulkTraversal = false,
                idAlreadyRefreshedSinceInvalidate = true,
            ),
        )
    }

    @Test
    fun contentInvalidated_prefersLiveDescriptionForSameId() {
        val cachedPlay = "Play"
        val livePause = "Pause"
        assertSame(
            livePause,
            selectSemanticsNodeForIdQuery(
                contentInvalidated = true,
                cached = cachedPlay,
                live = livePause,
            ),
        )
    }

    @Test
    fun contentInvalidated_doesNotFallBackToStaleCachedDescription() {
        assertNull(
            selectSemanticsNodeForIdQuery(
                contentInvalidated = true,
                cached = "Play",
                live = null,
            ),
        )
    }

    @Test
    fun contentValid_reusesCachedForGeometryOnlyPath() {
        val cached = "Play"
        assertSame(
            cached,
            selectSemanticsNodeForIdQuery(
                contentInvalidated = false,
                cached = cached,
                live = "Pause",
            ),
        )
    }

    @Test
    fun contentValid_fallsBackToLiveWhenCacheMiss() {
        assertEquals(
            "Pause",
            selectSemanticsNodeForIdQuery(
                contentInvalidated = false,
                cached = null,
                live = "Pause",
            ),
        )
    }


    @Test
    fun navigationOrderCache_requiresMatchingRootId() {
        assertTrue(navigationOrderCacheHit(cachedRootId = 10, hasCache = true, requestRootId = 10))
        assertFalse(navigationOrderCacheHit(cachedRootId = 10, hasCache = true, requestRootId = 99))
        assertFalse(navigationOrderCacheHit(cachedRootId = 10, hasCache = false, requestRootId = 10))
    }

    /**
     * P2: At stable-scan landing, same tree size with A→B replacement can still hit the stale
     * pool and pick removed A; flush first, then emit only if the id is still in the current tree.
     */
    @Test
    fun stableLanding_skipsRemovedId_afterDeferredOrderInvalidate() {
        val staleFromPool = 101 // A — replaced by B during scan, same tree size
        val freshAfterFlush = 202 // B
        assertEquals(
            -1,
            confirmStableLandingFocusIdForHost(
                resolvedLandingId = staleFromPool,
                presentInCurrentTree = false,
            ),
        )
        assertEquals(
            freshAfterFlush,
            confirmStableLandingFocusIdForHost(
                resolvedLandingId = freshAfterFlush,
                presentInCurrentTree = true,
            ),
        )
        assertEquals(
            -1,
            confirmStableLandingFocusIdForHost(
                resolvedLandingId = -1,
                presentInCurrentTree = true,
            ),
        )
        // Same rootId still cache-hits the stale pool — must clear before re-selecting landing.
        assertTrue(navigationOrderCacheHit(cachedRootId = 10, hasCache = true, requestRootId = 10))
        assertFalse(navigationOrderCacheHit(cachedRootId = 10, hasCache = false, requestRootId = 10))
    }

    /**
     * P1: Fixed ids A/B/C in one container; swapping only B/C coordinates still cache-hits the
     * rootId-keyed visual pool as A→B→C, so forward from A would land on B. Geometry change must
     * invalidate order; after re-sort, forward from A is C.
     */
    @Test
    fun fixedIdButtons_swapBcCoordinates_forwardFromAIsC_andGeometryInvalidatesOrderCache() {
        data class Button(val id: Int, val left: Float, val top: Float = 0f, val width: Float = 80f)

        fun visualOrder(buttons: List<Button>): List<Int> =
            buttons
                .sortedWith { a, b ->
                    compareVisualReadingOrder(
                        aLeft = a.left,
                        aTop = a.top,
                        aRight = a.left + a.width,
                        bLeft = b.left,
                        bTop = b.top,
                        bRight = b.left + b.width,
                    )
                }
                .map { it.id }

        val a = Button(id = 101, left = 0f)
        val b = Button(id = 102, left = 100f)
        val c = Button(id = 103, left = 200f)
        val before = visualOrder(listOf(a, b, c))
        assertEquals(listOf(101, 102, 103), before)
        assertEquals(102, nextFocusableIdInOrder(before, fromId = 101))

        // Swap only B/C coordinates; semantics and ids unchanged.
        val after = visualOrder(listOf(a, b.copy(left = 200f), c.copy(left = 100f)))
        assertEquals(listOf(101, 103, 102), after)
        assertEquals(103, nextFocusableIdInOrder(after, fromId = 101))

        // Same rootId still cache-hits — geometry invalidation must clear the pool.
        assertTrue(navigationOrderCacheHit(cachedRootId = 10, hasCache = true, requestRootId = 10))
        assertTrue(
            shouldInvalidateNavigationOrderOnBoundsChange(
                previous = androidx.compose.ui.geometry.Rect(100f, 0f, 180f, 40f),
                next = androidx.compose.ui.geometry.Rect(200f, 0f, 280f, 40f),
            ),
        )
        assertFalse(
            shouldInvalidateNavigationOrderOnBoundsChange(
                previous = androidx.compose.ui.geometry.Rect(100f, 0f, 180f, 40f),
                next = androidx.compose.ui.geometry.Rect(100.5f, 0f, 180.5f, 40f),
            ),
        )
        // After clear, same rootId no longer hits.
        assertFalse(navigationOrderCacheHit(cachedRootId = 10, hasCache = false, requestRootId = 10))
    }

    /**
     * P1: Slow 1px steps must not use last-layout rect as baseline — compare against bounds at
     * sort time. B walks 20→40 across C@30; pairwise last-step never exceeds epsilon, but
     * cumulative vs sort-time does, and re-sort makes forward from A land on C.
     */
    @Test
    fun fixedIdButtons_slowOnePxStepsAcrossNeighbor_usesSortTimeBaselineToInvalidate() {
        data class Button(val id: Int, val left: Float, val top: Float = 0f, val width: Float = 10f)

        fun visualOrder(buttons: List<Button>): List<Int> =
            buttons
                .sortedWith { a, b ->
                    compareVisualReadingOrder(
                        aLeft = a.left,
                        aTop = a.top,
                        aRight = a.left + a.width,
                        bLeft = b.left,
                        bTop = b.top,
                        bRight = b.left + b.width,
                    )
                }
                .map { it.id }

        val a = Button(id = 101, left = 0f)
        val c = Button(id = 103, left = 30f)
        var bLeft = 20f
        val sortedAt = androidx.compose.ui.geometry.Rect(bLeft, 0f, bLeft + 10f, 40f)
        var lastLayout = sortedAt
        var invalidateCount = 0

        while (bLeft < 40f) {
            bLeft += 1f
            val next = androidx.compose.ui.geometry.Rect(bLeft, 0f, bLeft + 10f, 40f)
            // Wrong baseline (last layout): each step ≤1px → never invalidates.
            assertFalse(
                shouldInvalidateNavigationOrderOnBoundsChange(previous = lastLayout, next = next),
            )
            if (
                shouldInvalidateNavigationOrderOnLayoutBounds(
                    sortTimeBounds = sortedAt,
                    lastLayoutBounds = lastLayout,
                    next = next,
                )
            ) {
                invalidateCount++
            }
            lastLayout = next
        }

        assertTrue(invalidateCount > 0, "sort-time baseline must invalidate across slow crawl")
        val after = visualOrder(listOf(a, Button(id = 102, left = bLeft), c))
        assertEquals(listOf(101, 103, 102), after)
        assertEquals(103, nextFocusableIdInOrder(after, fromId = 101))
    }

    /**
     * P1: Over-cap / no durable map → layout miss cannot compare rects; must still drop order
     * pools (null previous / explicit miss policy).
     */
    @Test
    fun layoutMapMiss_withoutDurableTable_mustInvalidateNavigationOrder() {
        assertTrue(
            shouldInvalidateNavigationOrderOnLayoutBounds(
                sortTimeBounds = null,
                lastLayoutBounds = null,
                next = androidx.compose.ui.geometry.Rect(0f, 0f, 10f, 10f),
            ),
        )
        assertTrue(shouldInvalidateNavigationOrderOnMapMiss(hasNavigationOrderCache = true))
        assertFalse(shouldInvalidateNavigationOrderOnMapMiss(hasNavigationOrderCache = false))
    }

}
