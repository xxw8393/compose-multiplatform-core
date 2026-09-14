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
/** Sub-tab bar cell UI (indicator or board selection styles). */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

@Composable
internal fun SubTabBarCell(
    style: SubTabBarStyle,
    selected: Boolean,
    vertical: Boolean,
    onClick: () -> Unit,
    onFocus: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val label = style.labelStyle
    val textColor = if (selected) label.selectedColor else label.unselectedColor
    val textWeight = if (selected) label.selectedFontWeight else label.fontWeight
    val effectivePadding =
        if (vertical) TabBarDefaults.VerticalSubTabPadding else style.padding
    val maxLines = if (vertical) maxOf(label.maxLines, 2) else label.maxLines
    val fillHorizontalCell = !vertical && LocalTabBarFillCellWidth.current

    val cellSizeModifier =
        if (vertical) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.fillMaxHeight()
        }

    Box(
        modifier =
            modifier
                .then(cellSizeModifier)
                .onFocusChanged { if (it.isFocused) onFocus() }
                .clickable(
                    onClick = onClick,
                    indication = null,
                    role = Role.Tab,
                    interactionSource = remember { MutableInteractionSource() },
                ),
    ) {
        when (style.selectedMode) {
            SelectedMode.BOARD -> {
                val boardBg =
                    style.board.backgroundColor
                        ?: style.indicator.color.copy(alpha = 0.1f)
                Column(
                    modifier =
                        Modifier
                            .then(
                                if (vertical) {
                                    Modifier.fillMaxWidth()
                                } else if (fillHorizontalCell) {
                                    Modifier.fillMaxWidth().fillMaxHeight()
                                } else {
                                    Modifier.wrapContentWidth().fillMaxHeight()
                                },
                            )
                            .padding(effectivePadding)
                            .then(
                                if (selected) {
                                    Modifier.background(
                                        boardBg,
                                        RoundedCornerShape(style.board.borderRadius),
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BasicText(
                        text = style.text,
                        style =
                            TextStyle(
                                color = textColor,
                                fontSize = label.fontSize,
                                fontWeight = textWeight,
                            ),
                        maxLines = maxLines,
                        overflow = label.overflow,
                    )
                }
            }
            SelectedMode.INDICATOR -> {
                val indicator = style.indicator
                if (vertical) {
                    VerticalIndicatorSubTabCell(
                        text = style.text,
                        selected = selected,
                        indicator = indicator,
                        padding = effectivePadding,
                        textColor = textColor,
                        fontSize = label.fontSize,
                        fontWeight = textWeight,
                        maxLines = maxLines,
                        overflow = label.overflow,
                    )
                } else {
                    HorizontalIndicatorSubTabCell(
                        text = style.text,
                        selected = selected,
                        indicator = indicator,
                        padding = effectivePadding,
                        textColor = textColor,
                        fontSize = label.fontSize,
                        fontWeight = textWeight,
                        maxLines = maxLines,
                        overflow = label.overflow,
                        fillCellWidth = fillHorizontalCell,
                    )
                }
            }
        }
    }
}

@Composable
private fun HorizontalIndicatorSubTabCell(
    text: String,
    selected: Boolean,
    indicator: IndicatorStyle,
    padding: PaddingValues,
    textColor: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    maxLines: Int,
    overflow: TextOverflow,
    fillCellWidth: Boolean,
) {
    var textWidth by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current

    Column(
        modifier =
            Modifier
                .then(
                    if (fillCellWidth) {
                        Modifier.fillMaxWidth().fillMaxHeight()
                    } else {
                        Modifier.wrapContentWidth().fillMaxHeight()
                    },
                )
                .padding(padding),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            text = text,
            modifier =
                Modifier
                    .then(if (fillCellWidth) Modifier.fillMaxWidth() else Modifier)
                    .onGloballyPositioned { coordinates ->
                        textWidth = with(density) { coordinates.size.width.toDp() }
                    },
            style =
                TextStyle(
                    color = textColor,
                    fontSize = fontSize,
                    fontWeight = fontWeight,
                ),
            maxLines = maxLines,
            overflow = overflow,
        )
        val indicatorWidth = if (indicator.width > 0.dp) indicator.width else textWidth
        Box(
            modifier =
                Modifier
                    .width(indicatorWidth)
                    .height(indicator.height)
                    .offset(y = indicator.marginTop)
                    .background(
                        if (selected) indicator.color else Color.Transparent,
                        RoundedCornerShape(indicator.borderRadius),
                    ),
        )
    }
}

@Composable
private fun VerticalIndicatorSubTabCell(
    text: String,
    selected: Boolean,
    indicator: IndicatorStyle,
    padding: PaddingValues,
    textColor: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    maxLines: Int,
    overflow: TextOverflow,
) {
    var textHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current

    Row(
        modifier = Modifier.fillMaxWidth().padding(padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        BasicText(
            text = text,
            modifier =
                Modifier
                    .weight(1f)
                    .onGloballyPositioned { coordinates ->
                        textHeight = with(density) { coordinates.size.height.toDp() }
                    },
            style =
                TextStyle(
                    color = textColor,
                    fontSize = fontSize,
                    fontWeight = fontWeight,
                ),
            maxLines = maxLines,
            overflow = overflow,
        )
        val indicatorBarHeight =
            when {
                indicator.width > 0.dp -> indicator.width
                textHeight > 0.dp -> textHeight
                else -> 20.dp
            }
        Box(
            modifier =
                Modifier
                    .padding(start = 4.dp)
                    .width(indicator.height)
                    .height(indicatorBarHeight)
                    .background(
                        if (selected) indicator.color else Color.Transparent,
                        RoundedCornerShape(indicator.borderRadius),
                    ),
        )
    }
}
