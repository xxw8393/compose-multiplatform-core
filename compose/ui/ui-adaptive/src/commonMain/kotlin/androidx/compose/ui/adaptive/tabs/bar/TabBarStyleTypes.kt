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
/** Tab bar indicator, label, icon styles and default values. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Underline indicator style. */
@Immutable
data class IndicatorStyle(
    val color: Color = TabBarDefaults.IndicatorColor,
    val height: Dp = 2.dp,
    /** `0.dp` matches label width. */
    val width: Dp = 0.dp,
    val borderRadius: Dp = 0.dp,
    val marginTop: Dp = 8.dp,
)

/** Background board indicator style. */
@Immutable
data class BoardStyle(
    val borderRadius: Dp = 8.dp,
    val backgroundColor: Color? = null,
    val padding: PaddingValues? = null,
)

/** Tab label text style. */
@Immutable
data class LabelStyle(
    val overflow: TextOverflow = TextOverflow.Ellipsis,
    val maxLines: Int = 1,
    val fontSize: TextUnit = 16.sp,
    val fontWeight: FontWeight = FontWeight.Normal,
    val selectedFontWeight: FontWeight = FontWeight.Medium,
    val unselectedColor: Color = TabBarDefaults.LabelUnselectedColor,
    val selectedColor: Color = TabBarDefaults.LabelSelectedColor,
)

/** Bottom tab icon tint and size. */
@Immutable
data class TabBarIconStyle(
    val unselectedColor: Color = TabBarDefaults.IconUnselectedColor,
    val selectedColor: Color = TabBarDefaults.IconSelectedColor,
    val size: Dp = 24.dp,
)

/**
 * When true, horizontal sub-tabs fill equal cells; when false, size to content (scrollable bar).
 */
internal val LocalTabBarFillCellWidth = staticCompositionLocalOf { false }

/** Default colors, padding, and spacing for sub-tabs and bottom tabs. */
object TabBarDefaults {
    val IndicatorColor = Color(0xFF007DFF)
    val LabelUnselectedColor = Color(0x99182431)
    val LabelSelectedColor = Color(0xFF007DFF)
    val IconUnselectedColor = Color(0x33182431)
    val IconSelectedColor = Color(0xFF007DFF)

    val SubTabPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    /** Tighter horizontal padding for vertical sub-tab sidebars. */
    val VerticalSubTabPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
    val BottomTabPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
    val BottomIconTextSpacingVertical = 4.dp
    val BottomIconTextSpacingHorizontal = 4.dp
    /** Extra horizontal padding for [BottomTabBarStyle.symmetricExtensible] selected items. */
    val SymmetricExtensibleExtraPadding = 6.dp
}
