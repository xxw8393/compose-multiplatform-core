/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.graphics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SkiaShaderTest {
    @Test
    fun transparentEndUsesAdjacentVisibleColor() {
        val result = normalizeTransparentGradientStops(
            colors = listOf(Color.White, Color.Transparent),
            colorStops = null
        )

        assertEquals(Color.White, result.colors[0])
        assertEquals(Color.White.copy(alpha = 0f), result.colors[1])
        assertNull(result.colorStops)
    }

    @Test
    fun transparentMiddleSeparatesAdjacentVisibleColors() {
        val result = normalizeTransparentGradientStops(
            colors = listOf(Color.Red, Color.Transparent, Color.Blue),
            colorStops = null
        )

        assertEquals(
            listOf(
                Color.Red,
                Color.Red.copy(alpha = 0f),
                Color.Blue.copy(alpha = 0f),
                Color.Blue
            ),
            result.colors
        )
        assertEquals(listOf(0f, 0.5f, 0.5f, 1f), result.colorStops)
    }

    @Test
    fun opaqueGradientIsUnchanged() {
        val colors = listOf(Color.Red, Color.Blue)
        val stops = listOf(0.2f, 0.8f)

        val result = normalizeTransparentGradientStops(colors, stops)

        assertEquals(colors, result.colors)
        assertEquals(stops, result.colorStops)
    }
}
