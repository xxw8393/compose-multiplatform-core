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
package androidx.compose.ui.adaptive.tabs

import androidx.compose.ui.adaptive.tabs.content.resolveTabsCachedPageRange
import androidx.compose.ui.adaptive.tabs.content.resolveTabsComposePageRange
import androidx.compose.ui.adaptive.tabs.model.EdgeEffect
import androidx.compose.ui.adaptive.tabs.model.TabsCacheMode
import androidx.compose.ui.adaptive.tabs.overscroll.OverscrollEdge
import androidx.compose.ui.adaptive.tabs.overscroll.applyParallaxDragDelta
import androidx.compose.ui.adaptive.tabs.overscroll.clampParallaxOffsetWithEdgeEffect
import androidx.compose.ui.adaptive.tabs.overscroll.parallaxOverscrollFadeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TabsCacheTest {

    @Test
    fun cachedPageRange_negativeCount_cachesAll() {
        assertEquals(0..5, resolveTabsCachedPageRange(2, 5, cachedCount = -1, cacheMode = TabsCacheMode.CACHE_BOTH_SIDE))
    }

    @Test
    fun cachedPageRange_bothSide_window() {
        assertEquals(1..3, resolveTabsCachedPageRange(2, 5, cachedCount = 1, cacheMode = TabsCacheMode.CACHE_BOTH_SIDE))
    }

    @Test
    fun cachedPageRange_latestSwitched_includesHistory() {
        val range =
            resolveTabsCachedPageRange(
                selectedIndex = 4,
                lastIndex = 5,
                cachedCount = 2,
                cacheMode = TabsCacheMode.CACHE_LATEST_SWITCHED,
                latestSwitchedIndices = listOf(1, 0),
            )
        assertEquals(0..4, range)
    }

    @Test
    fun composePageRange_unionsPreloadAndCache() {
        val range =
            resolveTabsComposePageRange(
                focusIndex = 3,
                selectedIndex = 3,
                lastIndex = 8,
                preloadRadius = 1,
                cachedCount = 1,
                cacheMode = TabsCacheMode.CACHE_BOTH_SIDE,
            )
        assertEquals(2..4, range)
    }

    @Test
    fun edgeClamp_spring_allowsRubberBand() {
        val clamped = clampParallaxOffsetWithEdgeEffect(0.2f, pageCount = 3, edgeEffect = EdgeEffect.Spring)
        assertTrue(clamped > 0f)
    }

    @Test
    fun edgeClamp_none_hardStops() {
        assertEquals(0f, clampParallaxOffsetWithEdgeEffect(0.5f, pageCount = 3, edgeEffect = EdgeEffect.None))
        assertEquals(-2f, clampParallaxOffsetWithEdgeEffect(-3f, pageCount = 3, edgeEffect = EdgeEffect.None))
    }

    @Test
    fun edgeClamp_fade_layoutHardStops() {
        assertEquals(0f, clampParallaxOffsetWithEdgeEffect(0.5f, pageCount = 3, edgeEffect = EdgeEffect.Fade))
        assertEquals(-2f, clampParallaxOffsetWithEdgeEffect(-3f, pageCount = 3, edgeEffect = EdgeEffect.Fade))
    }

    @Test
    fun fadeDrag_atFirstPage_keepsLayoutAccumulatesGlow() {
        val result =
            applyParallaxDragDelta(
                currentOffset = 0f,
                delta = 0.2f,
                pageCount = 3,
                edgeEffect = EdgeEffect.Fade,
                currentFadeOverflow = 0f,
                vertical = false,
            )
        assertEquals(0f, result.offsetPages)
        assertTrue(result.fadeOverflowPages > 0f)
        assertEquals(OverscrollEdge.Start, result.fadeEdge)
    }

    @Test
    fun fadeDrag_inRange_movesLayoutNoGlow() {
        val result =
            applyParallaxDragDelta(
                currentOffset = 0f,
                delta = -0.15f,
                pageCount = 3,
                edgeEffect = EdgeEffect.Fade,
                currentFadeOverflow = 0f,
                vertical = false,
            )
        assertEquals(-0.15f, result.offsetPages)
        assertEquals(0f, result.fadeOverflowPages)
        assertEquals(null, result.fadeEdge)
    }

    @Test
    fun fadeState_fromOverflow_isStartEdge() {
        val state =
            parallaxOverscrollFadeState(
                fadeOverflowPages = 0.2f,
                fadeEdge = OverscrollEdge.Start,
                edgeEffect = EdgeEffect.Fade,
                edgeDisplacement = 0.5f,
            )
        assertEquals(OverscrollEdge.Start, state.edge)
        assertEquals(0.2f, state.overflowPages)
    }

    @Test
    fun fadeState_spring_hasNoEdgeOverlay() {
        val state =
            parallaxOverscrollFadeState(
                fadeOverflowPages = 0.2f,
                fadeEdge = OverscrollEdge.Start,
                edgeEffect = EdgeEffect.Spring,
                edgeDisplacement = 0.5f,
            )
        assertEquals(null, state.edge)
        assertEquals(0f, state.overflowPages)
    }

    @Test
    fun springDrag_inRange_movesLinearly() {
        val result =
            applyParallaxDragDelta(
                currentOffset = -0.5f,
                delta = -0.1f,
                pageCount = 3,
                edgeEffect = EdgeEffect.Spring,
                currentFadeOverflow = 0f,
                vertical = false,
            )
        assertEquals(-0.6f, result.offsetPages)
    }

    @Test
    fun springDrag_atMaxBoundary_rubberBands() {
        val result =
            applyParallaxDragDelta(
                currentOffset = 0f,
                delta = 0.2f,
                pageCount = 3,
                edgeEffect = EdgeEffect.Spring,
                currentFadeOverflow = 0f,
                vertical = false,
            )
        assertTrue(result.offsetPages > 0f, "should rubber-band past maxOffset=0")
        assertTrue(result.offsetPages < 0.2f, "rubber-band should be damped")
    }

    @Test
    fun springDrag_repeatedSmallDelta_isMonotonic() {
        var current = 0f
        var prev = current
        for (i in 1..20) {
            val result =
                applyParallaxDragDelta(
                    currentOffset = current,
                    delta = 0.005f,
                    pageCount = 3,
                    edgeEffect = EdgeEffect.Spring,
                    currentFadeOverflow = 0f,
                    vertical = false,
                )
            assertTrue(
                result.offsetPages >= prev - 1e-6f,
                "frame $i: offset ${result.offsetPages} should not decrease from prev $prev",
            )
            prev = result.offsetPages
            current = result.offsetPages
        }
        assertTrue(current > 0f, "after 20 frames should have accumulated overscroll")
    }

    @Test
    fun springDrag_reversingFromOverscroll_followsFinger() {
        var current = 0.05f
        val result =
            applyParallaxDragDelta(
                currentOffset = current,
                delta = -0.02f,
                pageCount = 3,
                edgeEffect = EdgeEffect.Spring,
                currentFadeOverflow = 0f,
                vertical = false,
            )
        assertEquals(0.03f, result.offsetPages, 1e-6f)
    }

    @Test
    fun springDrag_atMinBoundary_rubberBands() {
        val result =
            applyParallaxDragDelta(
                currentOffset = -2f,
                delta = -0.2f,
                pageCount = 3,
                edgeEffect = EdgeEffect.Spring,
                currentFadeOverflow = 0f,
                vertical = false,
            )
        assertTrue(result.offsetPages < -2f, "should rubber-band past minOffset=-2")
        assertTrue(result.offsetPages > -2.2f, "rubber-band should be damped")
    }

    @Test
    fun springDrag_cappedAtMaxOverscroll() {
        val result =
            applyParallaxDragDelta(
                currentOffset = 0.49f,
                delta = 0.5f,
                pageCount = 3,
                edgeEffect = EdgeEffect.Spring,
                currentFadeOverflow = 0f,
                vertical = false,
            )
        assertEquals(0.5f, result.offsetPages, 1e-6f)
    }
}
