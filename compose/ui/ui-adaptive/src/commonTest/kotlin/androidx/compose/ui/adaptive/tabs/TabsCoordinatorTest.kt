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

import androidx.compose.ui.Alignment
import androidx.compose.ui.adaptive.tabs.bar.BlurStyle
import androidx.compose.ui.adaptive.tabs.bar.DefaultVerticalSubTabBarWidth
import androidx.compose.ui.adaptive.tabs.bar.TabBarMode
import androidx.compose.ui.adaptive.tabs.bar.TabBarOverlapDefaultEffectiveAlpha
import androidx.compose.ui.adaptive.tabs.bar.TabBarOverlapElevation
import androidx.compose.ui.adaptive.tabs.bar.TabBarParams
import androidx.compose.ui.adaptive.tabs.bar.TabBarPosition
import androidx.compose.ui.adaptive.tabs.bar.getEffectiveScrollableBarModeOptions
import androidx.compose.ui.adaptive.tabs.bar.resolveLayoutBarPosition
import androidx.compose.ui.adaptive.tabs.bar.resolveTabBarParams
import androidx.compose.ui.adaptive.tabs.model.BarGridAlign
import androidx.compose.ui.adaptive.tabs.model.BarGridColumnOptions
import androidx.compose.ui.adaptive.tabs.model.ScrollableBarModeOptions
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TabsCoordinatorTest {

    @Test
    fun vertical_clearsGridAlignAndColumn() {
        val r =
            resolveTabBarParams(
                vertical = true,
                params =
                    TabBarParams(
                        barGridAlign = Alignment.CenterHorizontally,
                        barGridColumn = BarGridColumnOptions(md = 3),
                    ),
            )
        assertNull(r.effectiveBarGridAlign)
        assertNull(r.effectiveBarGridColumn)
    }

    @Test
    fun scrollable_clearsGridAlignAndColumn() {
        val r =
            resolveTabBarParams(
                vertical = false,
                params =
                    TabBarParams(
                        barMode = TabBarMode.Scrollable,
                        barGridAlign = Alignment.Start,
                        barGridColumn = BarGridColumnOptions(sm = 1),
                    ),
            )
        assertNull(r.effectiveBarGridAlign)
        assertNull(r.effectiveBarGridColumn)
    }

    @Test
    fun horizontal_zeroBarHeight_uses56dp() {
        val r =
            resolveTabBarParams(
                vertical = false,
                params = TabBarParams(barHeight = 0.dp),
            )
        assertEquals(56.dp, r.effectiveBarHeight)
    }

    @Test
    fun vertical_zeroBarWidth_usesDefaultVerticalSubTabBarWidth() {
        val r =
            resolveTabBarParams(
                vertical = true,
                params = TabBarParams(barWidth = 0.dp),
            )
        assertEquals(DefaultVerticalSubTabBarWidth, r.effectiveBarWidth)
    }

    @Test
    fun barOverlap_appliesSemiTransparentBackgroundAndElevation() {
        val r =
            resolveTabBarParams(
                vertical = false,
                params = TabBarParams(barOverlap = true),
            )
        assertEquals(true, r.barOverlap)
        assertEquals(TabBarOverlapElevation, r.barElevation)
        assertEquals(BlurStyle.COMPONENT_THICK, r.barBackgroundBlurStyle)
        assertEquals(TabBarOverlapDefaultEffectiveAlpha, r.barBackgroundColor.alpha, 0.01f)
    }

    @Test
    fun barOverlap_respectsExplicitBackgroundColor() {
        val custom = Color.Red
        val r =
            resolveTabBarParams(
                vertical = false,
                params = TabBarParams(barOverlap = true, barBackgroundColor = custom),
            )
        assertEquals(custom, r.barBackgroundColor)
    }

    @Test
    fun resolveLayoutBarPosition_horizontalStartIsTop() {
        assertEquals(
            TabBarPosition.Top,
            resolveLayoutBarPosition(false, TabBarPosition.Start),
        )
        assertEquals(
            TabBarPosition.Bottom,
            resolveLayoutBarPosition(false, TabBarPosition.End),
        )
    }

    @Test
    fun barGridAlignMode_mapsToHorizontalAlignment() {
        val r =
            resolveTabBarParams(
                vertical = false,
                params =
                    TabBarParams(
                        barGridAlignMode = BarGridAlign.End,
                        barGridColumn =
                            BarGridColumnOptions(sm = 4, md = 8, lg = 12, gutter = 8.dp),
                    ),
            )
        assertEquals(Alignment.End, r.effectiveBarGridAlign)
        assertEquals(8, r.effectiveBarGridColumn?.md)
    }

    @Test
    fun scrollableBarModeOptions_effectiveOnlyWhenScrollableHorizontal() {
        val opts = ScrollableBarModeOptions(margin = 12.dp)
        assertEquals(
            opts,
            getEffectiveScrollableBarModeOptions(false, TabBarMode.Scrollable, opts),
        )
        assertNull(getEffectiveScrollableBarModeOptions(true, TabBarMode.Scrollable, opts))
        assertNull(getEffectiveScrollableBarModeOptions(false, TabBarMode.Fixed, opts))
        val resolved =
            resolveTabBarParams(
                vertical = false,
                params = TabBarParams(barMode = TabBarMode.Scrollable, scrollableBarModeOptions = opts),
            )
        assertEquals(12.dp, resolved.scrollableBarModeOptions?.margin)
    }

    @Test
    fun barGridColumnOptions_stripWidth() {
        val opts = BarGridColumnOptions(sm = 4, gutter = 8.dp, margin = 16.dp, columnSpan = 2)
        val w = opts.stripWidth(400.dp, columnCount = 4, span = 2)
        assertEquals(180.dp, w)
    }
}
