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
/** Extended tab types: edge effects, cache modes, scrollable bar options, and bar background effects. */

package androidx.compose.ui.adaptive.tabs.model

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Content viewport overscroll behavior. */
enum class EdgeEffect {
    /** Rubber-band overscroll with release snap-back. */
    Spring,
    /** Hard boundary; edge arc shadow fades instead of translating content. */
    Fade,
    /** Hard boundary with no overscroll. */
    None,
}

/** Mouse wheel page-flip mode. */
enum class PageFlipMode {
    SINGLE,
    CONTINUOUS,
}

/** Tab content composition cache strategy. */
enum class TabsCacheMode {
    /** Current page ±N ([cachedCount]; -1 caches all pages). */
    CACHE_BOTH_SIDE,
    /** Current page plus recently switched pages. */
    CACHE_LATEST_SWITCHED,
}

/** Tab bar layout when scrollable content is narrower than the bar. */
enum class LayoutStyle {
    ALWAYS_CENTER,
    ALWAYS_AVERAGE_SPLIT,
}

/**
 * Options for scrollable horizontal tab bars.
 *
 * Applies only when `barMode=Scrollable` and `vertical=false`.
 */
@Immutable
data class ScrollableBarModeOptions(
    val margin: Dp = 0.dp,
    val nonScrollableLayoutStyle: LayoutStyle = LayoutStyle.ALWAYS_CENTER,
)

/** Advanced tab bar background (gradient, shadow, border). */
@Immutable
data class BarBackgroundEffect(
    val gradient: Brush? = null,
    val shadow: ShadowEffect? = null,
    val border: BorderEffect? = null,
)

@Immutable
data class ShadowEffect(
    val color: Color = Color.Black.copy(alpha = 0.1f),
    val offsetX: Dp = 0.dp,
    val offsetY: Dp = 4.dp,
    val blurRadius: Dp = 8.dp,
    val spreadRadius: Dp = 0.dp,
)

@Immutable
data class BorderEffect(
    val width: Dp = 1.dp,
    val color: Color = Color(0xFFE0E0E0),
    val style: BorderStyle = BorderStyle.SOLID,
)

enum class BorderStyle {
    SOLID,
    DASHED,
    DOTTED,
}
