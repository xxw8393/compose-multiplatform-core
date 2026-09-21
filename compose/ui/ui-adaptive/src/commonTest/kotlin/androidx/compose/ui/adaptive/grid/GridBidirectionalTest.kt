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
package androidx.compose.ui.adaptive.grid

import androidx.compose.ui.adaptive.breakpoint.AdaptiveBreakpointDefaults
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class GridBidirectionalResolveTest {

    @Test
    fun api20DefaultColumnsWhenAllUnset() {
        assertContentEquals(
            API_20_DEFAULT_COLUMNS.toList(),
            GridColumns().let { cols ->
                GridBreakpoint.entries.map { cols.valueFor(it) }
            },
        )
    }

    @Test
    fun md4Lg8ExpandsBidirectionally() {
        val resolved =
            resolveBidirectionalInt(
                defaults = API_20_DEFAULT_COLUMNS,
                md = 4,
                lg = 8,
            )
        assertContentEquals(listOf(4, 4, 4, 8, 8, 8), resolved.toList())
    }

    @Test
    fun md8Lg12ExpandsBidirectionally() {
        val resolved =
            resolveBidirectionalInt(
                defaults = API_20_DEFAULT_COLUMNS,
                md = 8,
                lg = 12,
            )
        assertContentEquals(listOf(8, 8, 8, 12, 12, 12), resolved.toList())
    }

    @Test
    fun defaultSpanIsOne() {
        assertEquals(1, GridSpan().valueFor(GridBreakpoint.MD))
        assertEquals(1, GridSpan.fromInt(6).valueFor(GridBreakpoint.XL))
    }

    @Test
    fun negativeColumnsCoercedToAtLeastOne() {
        assertEquals(1, GridColumns(xs = -3).valueFor(GridBreakpoint.XS))
    }

    @Test
    fun negativeSpanCoercedToZero() {
        assertEquals(0, GridSpan(xs = -1).valueFor(GridBreakpoint.XS))
    }
}

class GridBreakpointResolveTest {

    @Test
    fun xxlStartsAt1920() {
        assertEquals(GridBreakpoint.XL, resolveGridBreakpoint(1919f))
        assertEquals(GridBreakpoint.XXL, resolveGridBreakpoint(1920f))
        assertEquals(
            AdaptiveBreakpointDefaults.GRID_XXL_THRESHOLD_DP,
            DEFAULT_GRID_BREAKPOINT_THRESHOLDS.last(),
        )
    }

    @Test
    fun nonMonotonicThresholdsFallBackToDefaults() {
        assertEquals(
            GridBreakpoint.MD,
            resolveGridBreakpoint(700f, thresholds = listOf(320f, 500f, 400f)),
        )
    }

    @Test
    fun gridColumnsFromIntAppliesToAllBreakpoints() {
        val cols = GridColumns.fromInt(12)
        GridBreakpoint.entries.forEach { bp ->
            assertEquals(12, cols.valueFor(bp))
        }
    }
}

class GridColumnWidthFormulaTest {

    @Test
    fun proportionalSpanWidthMatchesFormula() {
        val available = 1000
        val columns = 12
        val gutter = 8
        val span = 4
        val expected = (available * span) / columns + (span - 1) * gutter
        assertEquals(expected, proportionalSpanWidth(available, span, columns, gutter))
    }
}
