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

import androidx.compose.ui.adaptive.tabs.bar.computeGridColumnWidth
import androidx.compose.ui.adaptive.tabs.bar.computeTabBarStripWidthFromGrid
import androidx.compose.ui.adaptive.tabs.bar.tabBarParamsAlignedToGrid
import androidx.compose.ui.adaptive.tabs.model.BarGridAlign
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class TabBarGridLinkageTest {

    @Test
    fun computeGridColumnWidth_matchesGridFormula() {
        // (400 - 3*8) / 4 = 94
        assertEquals(94.dp, computeGridColumnWidth(400.dp, columnCount = 4, gutter = 8.dp))
    }

    @Test
    fun computeTabBarStripWidthFromGrid_span4() {
        // 94*4 + 3*8 = 376 + 24 = 400? 94*4=376, +24=400
        val w = computeTabBarStripWidthFromGrid(400.dp, columnCount = 4, columnSpan = 4, gutter = 8.dp)
        assertEquals(400.dp, w)
    }

    @Test
    fun tabBarParamsAlignedToGrid_setsStripWidth() {
        val p =
            tabBarParamsAlignedToGrid(
                containerWidthDp = 400f,
                columnCount = 4,
                columnSpan = 2,
                gutter = 8.dp,
            )
        assertEquals(196.dp, p.barGridStripWidth)
    }
}
