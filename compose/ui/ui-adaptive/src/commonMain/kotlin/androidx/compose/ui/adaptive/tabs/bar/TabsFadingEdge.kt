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
/** Fading edge overlay for scrollable tab bars. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun Modifier.tabStripFadingEdge(
    enabled: Boolean,
    vertical: Boolean,
    backgroundColor: Color,
    fadeSize: Dp = 24.dp,
): Modifier {
    if (!enabled) return this
    val resolvedBg =
        if (backgroundColor != Color.Unspecified) backgroundColor else Color.White
    return this.then(
        Modifier.drawWithContent {
            drawContent()
            val fadePx = fadeSize.toPx()
            if (vertical) {
                drawRect(
                    brush =
                        Brush.verticalGradient(
                            listOf(resolvedBg, Color.Transparent),
                            startY = 0f,
                            endY = fadePx,
                        ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, fadePx),
                )
                drawRect(
                    brush =
                        Brush.verticalGradient(
                            listOf(Color.Transparent, resolvedBg),
                            startY = size.height - fadePx,
                            endY = size.height,
                        ),
                    topLeft = Offset(0f, size.height - fadePx),
                    size = Size(size.width, fadePx),
                )
            } else {
                drawRect(
                    brush =
                        Brush.horizontalGradient(
                            listOf(resolvedBg, Color.Transparent),
                            startX = 0f,
                            endX = fadePx,
                        ),
                    topLeft = Offset.Zero,
                    size = Size(fadePx, size.height),
                )
                drawRect(
                    brush =
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, resolvedBg),
                            startX = size.width - fadePx,
                            endX = size.width,
                        ),
                    topLeft = Offset(size.width - fadePx, 0f),
                    size = Size(fadePx, size.height),
                )
            }
        },
    )
}
