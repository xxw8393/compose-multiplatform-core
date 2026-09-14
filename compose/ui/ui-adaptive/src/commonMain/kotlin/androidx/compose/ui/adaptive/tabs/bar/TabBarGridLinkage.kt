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
/** Helpers to align tab bar width with outer grid column layout. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.adaptive.tabs.model.BarGridAlign
import androidx.compose.ui.adaptive.tabs.model.BarGridColumnOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Single grid column width (dp) using the same formula as [GridRow].
 *
 * @param containerWidth Reference width matching the grid container.
 * @param columnCount Column count for the current breakpoint.
 * @param gutter Column gutter matching outer [GridGutter].
 * @param contentPaddingHorizontal Total horizontal content padding.
 */
fun computeGridColumnWidth(
    containerWidth: Dp,
    columnCount: Int,
    gutter: Dp = 0.dp,
    contentPaddingHorizontal: Dp = 0.dp,
): Dp {
    if (columnCount <= 0) return 0.dp
    val inner = (containerWidth - contentPaddingHorizontal).coerceAtLeast(0.dp)
    val totalGutter = gutter * (columnCount - 1).coerceAtLeast(0)
    val available = inner - totalGutter
    return (available / columnCount).coerceAtLeast(0.dp)
}

/** Total tab bar width for a `columnSpan` (same as GridCol span placement). */
fun computeTabBarStripWidthFromGrid(
    containerWidth: Dp,
    columnCount: Int,
    columnSpan: Int,
    gutter: Dp = 0.dp,
    contentPaddingHorizontal: Dp = 0.dp,
): Dp {
    if (columnCount <= 0 || columnSpan <= 0) return 0.dp
    val colW = computeGridColumnWidth(containerWidth, columnCount, gutter, contentPaddingHorizontal)
    val span = columnSpan.coerceIn(1, columnCount)
    return colW * span + gutter * (span - 1).coerceAtLeast(0)
}

/**
 * Builds [TabBarParams] from outer grid context.
 *
 * Sets [TabBarParams.barGridStripWidth] and supplies [BarGridColumnOptions] as breakpoint fallback.
 */
fun tabBarParamsAlignedToGrid(
    containerWidthDp: Float,
    columnCount: Int,
    columnSpan: Int,
    gutter: Dp,
    barGridAlign: BarGridAlign = BarGridAlign.Center,
    contentPaddingHorizontal: Dp = 0.dp,
    margin: Dp = 0.dp,
    base: TabBarParams = TabBarParams(),
): TabBarParams {
    val stripWidth =
        computeTabBarStripWidthFromGrid(
            containerWidth = containerWidthDp.dp,
            columnCount = columnCount,
            columnSpan = columnSpan,
            gutter = gutter,
            contentPaddingHorizontal = contentPaddingHorizontal,
        )
    return base.copy(
        barGridAlignMode = barGridAlign,
        barGridColumn =
            BarGridColumnOptions(
                sm = columnCount,
                md = columnCount,
                lg = columnCount,
                gutter = gutter,
                margin = margin,
                columnSpan = columnSpan,
            ),
        barGridStripWidth = stripWidth,
        barGridMarginStart = margin,
        barGridMarginEnd = margin,
    )
}

/** Remembers grid-aligned tab bar params; recomputes when container width or breakpoint changes. */
@Composable
fun rememberTabBarParamsForGrid(
    containerWidthDp: Float,
    columnCount: Int,
    columnSpan: Int,
    gutter: Dp,
    barGridAlign: BarGridAlign = BarGridAlign.Center,
    contentPaddingHorizontal: Dp = 0.dp,
    margin: Dp = 12.dp,
    base: TabBarParams = TabBarParams(),
): TabBarParams =
    remember(
        containerWidthDp,
        columnCount,
        columnSpan,
        gutter,
        barGridAlign,
        contentPaddingHorizontal,
        margin,
        base,
    ) {
        tabBarParamsAlignedToGrid(
            containerWidthDp = containerWidthDp,
            columnCount = columnCount,
            columnSpan = columnSpan,
            gutter = gutter,
            barGridAlign = barGridAlign,
            contentPaddingHorizontal = contentPaddingHorizontal,
            margin = margin,
            base = base,
        )
    }
