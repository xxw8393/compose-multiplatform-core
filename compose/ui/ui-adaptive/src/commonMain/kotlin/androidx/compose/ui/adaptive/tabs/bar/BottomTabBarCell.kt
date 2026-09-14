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
/** Bottom/side tab bar cell UI with icon and label layouts. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun BottomTabBarCell(
    style: BottomTabBarStyle,
    selected: Boolean,
    vertical: Boolean,
    onClick: () -> Unit,
    onFocus: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val label = style.labelStyle
    val textColor = if (selected) label.selectedColor else label.unselectedColor
    val iconTint =
        if (selected) style.iconStyle.selectedColor else style.iconStyle.unselectedColor

    val symmetricExtra =
        if (style.symmetricExtensible && selected && !vertical) {
            TabBarDefaults.SymmetricExtensibleExtraPadding
        } else {
            0.dp
        }

    val cellSizeModifier =
        if (vertical) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.fillMaxHeight()
        }

    BoxWithConstraints(
        modifier =
            modifier
                .then(cellSizeModifier)
                .onFocusChanged { if (it.isFocused) onFocus() }
                .clickable(
                    onClick = onClick,
                    indication = null,
                    role = Role.Tab,
                    interactionSource = remember { MutableInteractionSource() },
                )
                .padding(style.padding)
                .padding(horizontal = symmetricExtra),
    ) {
        val effectiveLayout =
            when (style.layoutMode) {
                LayoutMode.HORIZONTAL -> LayoutMode.HORIZONTAL
                LayoutMode.VERTICAL -> LayoutMode.VERTICAL
                LayoutMode.AUTO ->
                    if (maxWidth.value > BottomTabBarAutoLayoutThreshold) {
                        LayoutMode.HORIZONTAL
                    } else {
                        LayoutMode.VERTICAL
                    }
            }

        @Composable
        fun IconSlot() {
            when {
                style.icon != null -> style.icon.invoke()
                style.iconPainter != null ->
                    Image(
                        painter = style.iconPainter,
                        contentDescription = style.text,
                        modifier = Modifier.size(style.iconStyle.size),
                        colorFilter = ColorFilter.tint(iconTint),
                        contentScale = ContentScale.Fit,
                    )
            }
        }

        @Composable
        fun LabelSlot() {
            BasicText(
                text = style.text,
                style =
                    TextStyle(
                        color = textColor,
                        fontSize = label.fontSize,
                        fontWeight = if (selected) label.selectedFontWeight else label.fontWeight,
                    ),
                maxLines = label.maxLines,
                overflow = label.overflow,
            )
        }

        val innerSizeModifier =
            if (vertical) Modifier.fillMaxWidth() else Modifier.fillMaxHeight()

        when (effectiveLayout) {
            LayoutMode.HORIZONTAL -> {
                Row(
                    modifier = innerSizeModifier,
                    verticalAlignment = style.verticalAlign,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    IconSlot()
                    if (style.icon != null || style.iconPainter != null) {
                        Spacer(Modifier.width(TabBarDefaults.BottomIconTextSpacingHorizontal))
                    }
                    LabelSlot()
                }
            }
            LayoutMode.VERTICAL,
            LayoutMode.AUTO,
            -> {
                Column(
                    modifier = innerSizeModifier,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    IconSlot()
                    if (style.icon != null || style.iconPainter != null) {
                        Spacer(Modifier.height(TabBarDefaults.BottomIconTextSpacingVertical))
                    }
                    LabelSlot()
                }
            }
        }
    }
}
