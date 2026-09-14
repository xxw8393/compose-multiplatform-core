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
/** Modifier extensions for tab bar background effects. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.adaptive.tabs.model.BarBackgroundEffect
import androidx.compose.ui.adaptive.tabs.model.BorderStyle
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.RectangleShape

/** Applies [BarBackgroundEffect] (gradient over solid fill; shadow and border layered on top). */
fun Modifier.tabBarBackgroundEffect(effect: BarBackgroundEffect?): Modifier {
    if (effect == null) return this
    var m = this
    effect.gradient?.let { brush ->
        m = m.background(brush = brush)
    }
    effect.shadow?.let { shadow ->
        m =
            m.shadow(
                elevation = shadow.blurRadius,
                shape = RectangleShape,
                ambientColor = shadow.color,
                spotColor = shadow.color,
            )
    }
    effect.border?.let { border ->
        m =
            when (border.style) {
                BorderStyle.SOLID ->
                    m.border(width = border.width, color = border.color)
                BorderStyle.DASHED,
                BorderStyle.DOTTED,
                ->
                    m.drawBehind {
                        val stroke = border.width.toPx()
                        drawRect(
                            color = border.color,
                            style =
                                androidx.compose.ui.graphics.drawscope.Stroke(
                                    width = stroke,
                                    pathEffect =
                                        androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                                            floatArrayOf(stroke * 2, stroke * 2),
                                            0f,
                                        ),
                                ),
                        )
                    }
            }
    }
    return m
}
