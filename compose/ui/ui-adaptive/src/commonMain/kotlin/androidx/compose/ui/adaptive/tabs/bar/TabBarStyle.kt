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
/** Tab bar cell styles and convenience constructors. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.sp

/**
 * Tab bar cell style rendered by [TabStrip] via [TabBarCell].
 */
sealed interface TabBarStyle {
    @Composable
    fun TabBarCell(
        selected: Boolean,
        vertical: Boolean,
        onClick: () -> Unit,
        onFocus: () -> Unit = {},
        modifier: Modifier = Modifier,
    )
}

/** Top/sub-tab bar cell style. */
@Immutable
data class SubTabBarStyle(
    val text: String,
    val selectedMode: SelectedMode = SelectedMode.INDICATOR,
    val indicator: IndicatorStyle = IndicatorStyle(),
    val board: BoardStyle = BoardStyle(),
    val labelStyle: LabelStyle = LabelStyle(),
    val padding: PaddingValues = TabBarDefaults.SubTabPadding,
    val id: String? = null,
) : TabBarStyle {
    @Composable
    override fun TabBarCell(
        selected: Boolean,
        vertical: Boolean,
        onClick: () -> Unit,
        onFocus: () -> Unit,
        modifier: Modifier,
    ) {
        SubTabBarCell(
            style = this,
            selected = selected,
            vertical = vertical,
            onClick = onClick,
            onFocus = onFocus,
            modifier = modifier,
        )
    }
}

/**
 * Bottom/side tab bar cell style.
 *
 * Use either [icon] or [iconPainter]; shows [text] only when both are absent.
 */
@Immutable
data class BottomTabBarStyle(
    val text: String,
    val icon: (@Composable () -> Unit)? = null,
    val iconPainter: Painter? = null,
    val layoutMode: LayoutMode = LayoutMode.VERTICAL,
    val verticalAlign: Alignment.Vertical = Alignment.CenterVertically,
    val iconStyle: TabBarIconStyle = TabBarIconStyle(),
    val labelStyle: LabelStyle = LabelStyle(fontSize = 10.sp),
    val padding: PaddingValues = TabBarDefaults.BottomTabPadding,
    val id: String? = null,
    /** Whether the selected bottom tab symmetrically expands its horizontal slot. */
    val symmetricExtensible: Boolean = false,
) : TabBarStyle {
    @Composable
    override fun TabBarCell(
        selected: Boolean,
        vertical: Boolean,
        onClick: () -> Unit,
        onFocus: () -> Unit,
        modifier: Modifier,
    ) {
        BottomTabBarCell(
            style = this,
            selected = selected,
            vertical = vertical,
            onClick = onClick,
            onFocus = onFocus,
            modifier = modifier,
        )
    }
}

/** Convenience constructor for a sub-tab. */
fun SubTabBar(
    text: String,
    selectedMode: SelectedMode = SelectedMode.INDICATOR,
    indicator: IndicatorStyle = IndicatorStyle(),
    board: BoardStyle = BoardStyle(),
    labelStyle: LabelStyle = LabelStyle(),
    padding: PaddingValues = TabBarDefaults.SubTabPadding,
    id: String? = null,
): SubTabBarStyle =
    SubTabBarStyle(
        text = text,
        selectedMode = selectedMode,
        indicator = indicator,
        board = board,
        labelStyle = labelStyle,
        padding = padding,
        id = id,
    )

/** Convenience constructor for a bottom tab with a composable icon. */
fun BottomTabBar(
    text: String,
    icon: @Composable () -> Unit,
    layoutMode: LayoutMode = LayoutMode.VERTICAL,
    verticalAlign: Alignment.Vertical = Alignment.CenterVertically,
    iconStyle: TabBarIconStyle = TabBarIconStyle(),
    labelStyle: LabelStyle = LabelStyle(fontSize = 10.sp),
    padding: PaddingValues = TabBarDefaults.BottomTabPadding,
    id: String? = null,
    symmetricExtensible: Boolean = false,
): BottomTabBarStyle =
    BottomTabBarStyle(
        text = text,
        icon = icon,
        layoutMode = layoutMode,
        verticalAlign = verticalAlign,
        iconStyle = iconStyle,
        labelStyle = labelStyle,
        padding = padding,
        id = id,
        symmetricExtensible = symmetricExtensible,
    )

/** Convenience constructor for a bottom tab with a [Painter] icon. */
fun BottomTabBar(
    text: String,
    iconPainter: Painter,
    layoutMode: LayoutMode = LayoutMode.VERTICAL,
    verticalAlign: Alignment.Vertical = Alignment.CenterVertically,
    iconStyle: TabBarIconStyle = TabBarIconStyle(),
    labelStyle: LabelStyle = LabelStyle(fontSize = 10.sp),
    padding: PaddingValues = TabBarDefaults.BottomTabPadding,
    id: String? = null,
    symmetricExtensible: Boolean = false,
): BottomTabBarStyle =
    BottomTabBarStyle(
        text = text,
        iconPainter = iconPainter,
        layoutMode = layoutMode,
        verticalAlign = verticalAlign,
        iconStyle = iconStyle,
        labelStyle = labelStyle,
        padding = padding,
        id = id,
        symmetricExtensible = symmetricExtensible,
    )

/** Legacy style using a raw Composable title. */
@Deprecated("Use SubTabBarStyle / BottomTabBarStyle instead of raw title Composable")
@Immutable
internal data class TitleTabBarStyle(
    val title: @Composable () -> Unit,
) : TabBarStyle {
    @Composable
    override fun TabBarCell(
        selected: Boolean,
        vertical: Boolean,
        onClick: () -> Unit,
        onFocus: () -> Unit,
        modifier: Modifier,
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = modifier,
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            title()
        }
    }
}
