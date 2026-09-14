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
/** Tab configuration types: animation modes, grid alignment, dividers, and defaults. */

package androidx.compose.ui.adaptive.tabs.model

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Content switch animation mode. */
enum class AnimationMode {
    CONTENT_FIRST,
    ACTION_FIRST,
    NO_ANIMATION,
    CONTENT_FIRST_WITH_JUMP,
    ACTION_FIRST_WITH_JUMP,
}

/** Horizontal alignment of the tab bar within an outer grid. */
enum class BarGridAlign {
    Start,
    Center,
    End,
}

/** Tab bar divider appearance. */
@Immutable
data class DividerStyle(
    val strokeWidth: Dp = 1.dp,
    val color: Color = Color(0x33182431),
    val startMargin: Dp = 0.dp,
    val endMargin: Dp = 0.dp,
)

/**
 * Grid column options for tab bar width; computed by the outer [GridRow] and consumed by Tabs.
 */
@Immutable
data class BarGridColumnOptions(
    val xs: Int = -1,
    val sm: Int = -1,
    val md: Int = -1,
    val lg: Int = -1,
    val gutter: Dp = 0.dp,
    val margin: Dp = 0.dp,
    /** Tab bar column span combined with [barGridAlign]; `<=0` uses full grid width. */
    val columnSpan: Int = -1,
) {
    fun resolveColumnCount(containerWidthDp: Float): Int {
        val w = containerWidthDp
        return when {
            lg > 0 && w >= GridBreakpointThresholdLg -> lg
            md > 0 && w >= GridBreakpointThresholdMd -> md
            sm > 0 && w >= GridBreakpointThresholdSm -> sm
            xs > 0 && w < GridBreakpointThresholdSm -> xs
            else -> -1
        }
    }

    fun columnWidth(containerWidth: Dp, columnCount: Int): Dp {
        if (columnCount <= 0) return 0.dp
        val available = containerWidth - margin * 2 - gutter * (columnCount - 1).coerceAtLeast(0)
        return (available / columnCount).coerceAtLeast(0.dp)
    }

    fun stripWidth(containerWidth: Dp, columnCount: Int, span: Int): Dp {
        if (columnCount <= 0) return 0.dp
        val colW = columnWidth(containerWidth, columnCount)
        val effectiveSpan = if (span > 0) span.coerceAtMost(columnCount) else columnCount
        return colW * effectiveSpan + gutter * (effectiveSpan - 1).coerceAtLeast(0)
    }
}

internal val GridBreakpointThresholdSm = 320f
internal val GridBreakpointThresholdMd = 520f
internal val GridBreakpointThresholdLg = 840f

internal fun BarGridAlign.toComposeHorizontalAlignment(): Alignment.Horizontal =
    when (this) {
        BarGridAlign.Start -> Alignment.Start
        BarGridAlign.Center -> Alignment.CenterHorizontally
        BarGridAlign.End -> Alignment.End
    }

/** Recommended maximum tab count (documented, not enforced). */
const val TabsRecommendedMaxCount = 20

/** Default preload radius (current page ±N). */
const val TabsDefaultPreloadRadius = 2

/** Recommended maximum preload window size in pages. */
const val TabsRecommendedMaxPreloadCount = 5

/** Default tab switch animation duration in milliseconds. */
const val TabsDefaultAnimationDurationMs = 300
