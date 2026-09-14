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

import androidx.compose.ui.adaptive.tabs.bar.BlurStyle
import androidx.compose.ui.adaptive.tabs.bar.TabBarParams
import androidx.compose.ui.adaptive.tabs.bar.resolveTabBarParams
import androidx.compose.ui.adaptive.tabs.content.clampParallaxOffsetForContentWillChange
import androidx.compose.ui.adaptive.tabs.content.deferTargetContentUntilAnimationEnds
import androidx.compose.ui.adaptive.tabs.content.parallaxJumpIntermediateOffset
import androidx.compose.ui.adaptive.tabs.content.parallaxVisiblePageRange
import androidx.compose.ui.adaptive.tabs.content.resolveParallaxSnapIndex
import androidx.compose.ui.adaptive.tabs.content.resolveParallaxSnapIndexWithFling
import androidx.compose.ui.adaptive.tabs.model.AnimationMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TabsParallaxTest {

    @Test
    fun clampParallaxOffsetForContentWillChange_blocksNextPage() {
        val clamped =
            clampParallaxOffsetForContentWillChange(
                offsetPages = -2.4f,
                selectedIndex = 2,
                pageCount = 4,
                canChangeTo = { from, to -> !(from == 2 && to == 3) },
            )
        assertEquals(-2f, clamped)
    }

    @Test
    fun clampParallaxOffsetForContentWillChange_blocksPreviousPage() {
        val clamped =
            clampParallaxOffsetForContentWillChange(
                offsetPages = -1.6f,
                selectedIndex = 2,
                pageCount = 4,
                canChangeTo = { from, to -> !(from == 2 && to == 1) },
            )
        assertEquals(-2f, clamped)
    }

    @Test
    fun clampParallaxOffsetForContentWillChange_allowsWhenNotBlocked() {
        val clamped =
            clampParallaxOffsetForContentWillChange(
                offsetPages = -2.4f,
                selectedIndex = 2,
                pageCount = 4,
                canChangeTo = { _, _ -> true },
            )
        assertEquals(-2.4f, clamped)
    }

    @Test
    fun clampParallaxOffsetForContentWillChange_preservesSpringRubberBand() {
        val clamped =
            clampParallaxOffsetForContentWillChange(
                offsetPages = 0.3f,
                selectedIndex = 0,
                pageCount = 3,
                canChangeTo = { _, _ -> true },
            )
        assertEquals(0.3f, clamped)
    }

    @Test
    fun resolveParallaxSnapIndex_staysOnNearest() {
        assertEquals(1, resolveParallaxSnapIndex(-1.1f, 5))
    }

    @Test
    fun resolveParallaxSnapIndex_swipesToNext() {
        assertEquals(2, resolveParallaxSnapIndex(-1.4f, 5, threshold = 0.3f))
    }

    @Test
    fun resolveParallaxSnapIndex_swipesToPrevious() {
        assertEquals(0, resolveParallaxSnapIndex(-0.6f, 5, threshold = 0.3f))
    }

    @Test
    fun parallaxJumpIntermediateOffset_whenFar() {
        assertEquals(-2f, parallaxJumpIntermediateOffset(0f, -5f))
        assertEquals(4f, parallaxJumpIntermediateOffset(-5f, -2f))
    }

    @Test
    fun parallaxJumpIntermediateOffset_nullWhenClose() {
        assertNull(parallaxJumpIntermediateOffset(-1f, -2f))
    }

    @Test
    fun parallaxVisiblePageRange_clamps() {
        assertEquals(0..2, parallaxVisiblePageRange(centerIndex = 1, lastIndex = 5, preloadRadius = 1))
        assertEquals(0..1, parallaxVisiblePageRange(centerIndex = 0, lastIndex = 1, preloadRadius = 3))
    }

    @Test
    fun animationMode_deferTargetContent_onlyActionFirst() {
        assertEquals(false, AnimationMode.CONTENT_FIRST.deferTargetContentUntilAnimationEnds())
        assertEquals(true, AnimationMode.ACTION_FIRST.deferTargetContentUntilAnimationEnds())
        assertEquals(true, AnimationMode.ACTION_FIRST_WITH_JUMP.deferTargetContentUntilAnimationEnds())
    }

    @Test
    fun barOverlap_setsDefaultBlurStyle() {
        val r =
            resolveTabBarParams(
                vertical = false,
                params = TabBarParams(barOverlap = true),
            )
        assertEquals(BlurStyle.COMPONENT_THICK, r.barBackgroundBlurStyle)
    }

    @Test
    fun snapIndexWithFling_fastFlingNext_advances() {
        // From Page1 (selectedIndex=1), fling toward next with only 10% drag → Page2
        assertEquals(
            2,
            resolveParallaxSnapIndexWithFling(
                offsetPages = -1.1f, selectedIndex = 1, pageCount = 5,
                velocityPagesPerSec = -1.0f,
            ),
        )
    }

    @Test
    fun snapIndexWithFling_fastFlingPrev_advances() {
        // From Page2 (selectedIndex=2), fling toward prev with 10% drag → Page1
        assertEquals(
            1,
            resolveParallaxSnapIndexWithFling(
                offsetPages = -1.9f, selectedIndex = 2, pageCount = 5,
                velocityPagesPerSec = 1.0f,
            ),
        )
    }

    @Test
    fun snapIndexWithFling_slowDrag_positionBased() {
        assertEquals(
            1,
            resolveParallaxSnapIndexWithFling(
                offsetPages = -1.1f, selectedIndex = 1, pageCount = 5,
                velocityPagesPerSec = -0.3f,
            ),
        )
    }

    @Test
    fun snapIndexWithFling_atFirstPage_flingPrev_clamped() {
        assertEquals(
            0,
            resolveParallaxSnapIndexWithFling(
                offsetPages = 0.1f, selectedIndex = 0, pageCount = 5,
                velocityPagesPerSec = 1.0f,
            ),
        )
    }

    @Test
    fun snapIndexWithFling_atLastPage_flingNext_clamped() {
        assertEquals(
            3,
            resolveParallaxSnapIndexWithFling(
                offsetPages = -3.9f, selectedIndex = 3, pageCount = 4,
                velocityPagesPerSec = -1.0f,
            ),
        )
    }

    @Test
    fun snapIndexWithFling_zeroVelocity_positionBased() {
        assertEquals(
            2,
            resolveParallaxSnapIndexWithFling(
                offsetPages = -1.4f, selectedIndex = 1, pageCount = 5,
                velocityPagesPerSec = 0f,
            ),
        )
    }

    @Test
    fun snapIndexWithFling_page3ToPage2_goesToPage2NotPage1() {
        // From Page3, drag slightly toward Page2, fling toward prev → Page2 (not Page1)
        assertEquals(
            2,
            resolveParallaxSnapIndexWithFling(
                offsetPages = -2.9f, selectedIndex = 3, pageCount = 4,
                velocityPagesPerSec = 1.0f,
            ),
        )
    }

    @Test
    fun snapIndexWithFling_page2ToPage1_goesToPage1() {
        // From Page2, drag slightly toward Page1, fling toward prev → Page1
        assertEquals(
            1,
            resolveParallaxSnapIndexWithFling(
                offsetPages = -1.9f, selectedIndex = 2, pageCount = 5,
                velocityPagesPerSec = 1.0f,
            ),
        )
    }
}
