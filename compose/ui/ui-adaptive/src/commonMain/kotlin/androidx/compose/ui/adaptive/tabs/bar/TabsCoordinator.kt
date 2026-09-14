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
/** Tab bar parameter types and resolution into effective layout values. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.adaptive.tabs.model.BarBackgroundEffect
import androidx.compose.ui.adaptive.tabs.model.BarGridAlign
import androidx.compose.ui.adaptive.tabs.model.BarGridColumnOptions
import androidx.compose.ui.adaptive.tabs.model.DividerStyle
import androidx.compose.ui.adaptive.tabs.model.ScrollableBarModeOptions
import androidx.compose.ui.adaptive.tabs.model.toComposeHorizontalAlignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class TabBarMode {
    Fixed,
    Scrollable,
}

enum class TabBarPosition {
    Top,
    Bottom,
    Start,
    End,
}

@Immutable
data class TabBarParams(
    val barMode: TabBarMode = TabBarMode.Fixed,
    val barPosition: TabBarPosition = TabBarPosition.Top,
    val barWidth: Dp = 0.dp,
    val barHeight: Dp = 0.dp,
    /** Alternative to [Alignment.Horizontal]; [barGridAlignMode] takes precedence. */
    val barGridAlign: Alignment.Horizontal? = null,
    val barGridAlignMode: BarGridAlign? = null,
    /** Grid column options computed by the outer grid. */
    val barGridColumn: BarGridColumnOptions? = null,
    val barOverlap: Boolean = false,
    val barBackgroundColor: Color = Color.Unspecified,
    val barBackgroundBlurStyle: BlurStyle? = null,
    val divider: DividerStyle? = null,
    /** Precomputed tab bar strip width from outer [GridRow]; overrides [barGridColumn] formula when set. */
    val barGridStripWidth: Dp? = null,
    val barGridMarginStart: Dp = 0.dp,
    val barGridMarginEnd: Dp = 0.dp,
    val scrollableBarModeOptions: ScrollableBarModeOptions? = null,
    val barBackgroundEffect: BarBackgroundEffect? = null,
)

@Immutable
data class ResolvedTabBarParams(
    val barMode: TabBarMode,
    val barPosition: TabBarPosition,
    val effectiveBarWidth: Dp,
    val effectiveBarHeight: Dp,
    val effectiveBarGridAlign: Alignment.Horizontal?,
    val effectiveBarGridColumn: BarGridColumnOptions?,
    val barOverlap: Boolean,
    val barBackgroundColor: Color,
    val barElevation: Dp,
    val barBackgroundBlurStyle: BlurStyle?,
    val divider: DividerStyle?,
    val barGridStripWidth: Dp?,
    val barGridMarginStart: Dp,
    val barGridMarginEnd: Dp,
    val scrollableBarModeOptions: ScrollableBarModeOptions?,
    val barBackgroundEffect: BarBackgroundEffect?,
)

val DefaultTabBarHeight: Dp = 56.dp
/** Default horizontal tab bar width (vertical layout uses [DefaultVerticalSubTabBarWidth]). */
val DefaultTabBarWidth: Dp = 56.dp
/** Default vertical sub-tab sidebar width. */
val DefaultVerticalSubTabBarWidth: Dp = 72.dp
val TabBarOverlapElevation: Dp = 4.dp

/** Effective alpha for overlap + [BlurStyle.COMPONENT_THICK] with transparent default background. */
val TabBarOverlapDefaultEffectiveAlpha: Float =
    BlurStyle.COMPONENT_THICK.materialAlpha() * TabBarBlurDefaults.OverlapBlurAttenuation

fun resolveTabBarParams(
    vertical: Boolean,
    params: TabBarParams,
): ResolvedTabBarParams {
    val gridAlign =
        params.barGridAlignMode?.toComposeHorizontalAlignment() ?: params.barGridAlign
    var align = gridAlign
    var columnOptions = params.barGridColumn
    if (vertical || params.barMode == TabBarMode.Scrollable) {
        align = null
        columnOptions = null
    }

    val effHeight =
        if (vertical) {
            params.barHeight
        } else if (params.barHeight == 0.dp) {
            DefaultTabBarHeight
        } else {
            params.barHeight
        }

    val effWidth =
        if (vertical) {
            if (params.barWidth == 0.dp) DefaultVerticalSubTabBarWidth else params.barWidth
        } else {
            params.barWidth
        }

    val overlap = params.barOverlap
    val elevation = if (overlap) TabBarOverlapElevation else 0.dp

    val blurStyle =
        when {
            params.barBackgroundBlurStyle != null -> params.barBackgroundBlurStyle
            overlap -> BlurStyle.COMPONENT_THICK
            else -> null
        }

    val rawBarBackground =
        if (params.barBackgroundColor != Color.Unspecified) {
            params.barBackgroundColor
        } else {
            Color.Unspecified
        }
    val barBg =
        calculateEffectiveBarBackgroundColor(
            barBackgroundColor = rawBarBackground,
            barBackgroundBlurStyle = blurStyle,
            barOverlap = overlap,
        )

    return ResolvedTabBarParams(
        barMode = params.barMode,
        barPosition = params.barPosition,
        effectiveBarWidth = effWidth,
        effectiveBarHeight = effHeight,
        effectiveBarGridAlign = align,
        effectiveBarGridColumn = columnOptions,
        barOverlap = overlap,
        barBackgroundColor = barBg,
        barElevation = elevation,
        barBackgroundBlurStyle = blurStyle,
        divider = params.divider,
        barGridStripWidth = params.barGridStripWidth,
        barGridMarginStart = params.barGridMarginStart,
        barGridMarginEnd = params.barGridMarginEnd,
        scrollableBarModeOptions =
            getEffectiveScrollableBarModeOptions(vertical, params.barMode, params.scrollableBarModeOptions),
        barBackgroundEffect = params.barBackgroundEffect,
    )
}

/** Returns [ScrollableBarModeOptions] only for horizontal scrollable tab bars. */
fun getEffectiveScrollableBarModeOptions(
    vertical: Boolean,
    barMode: TabBarMode,
    options: ScrollableBarModeOptions?,
): ScrollableBarModeOptions? {
    if (options == null) return null
    if (vertical || barMode != TabBarMode.Scrollable) return null
    return options
}

internal fun resolveLayoutBarPosition(
    vertical: Boolean,
    barPosition: TabBarPosition,
): TabBarPosition =
    if (vertical) {
        when (barPosition) {
            TabBarPosition.End -> TabBarPosition.End
            else -> TabBarPosition.Start
        }
    } else {
        when (barPosition) {
            TabBarPosition.Bottom, TabBarPosition.End -> TabBarPosition.Bottom
            else -> TabBarPosition.Top
        }
    }
