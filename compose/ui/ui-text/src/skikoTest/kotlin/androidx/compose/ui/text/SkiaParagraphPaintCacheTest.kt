/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

package androidx.compose.ui.text

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.ParagraphLayouter
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class SkiaParagraphPaintCacheTest {
    private val fontFamilyResolver = createFontFamilyResolver()
    private val density = Density(1f)
    private val style = TextStyle(fontSize = 20.sp)

    private fun layouter() = ParagraphLayouter(
        text = "cache text",
        textDirection = ResolvedTextDirection.Ltr,
        style = style,
        annotations = listOf(AnnotatedString.Range(SpanStyle(color = Color.Black), 0, 5)),
        placeholders = emptyList(),
        density = density,
        fontFamilyResolver = fontFamilyResolver,
        onFontStale = {},
    )

    @Test
    fun equivalentDefaultPaintValuesKeepTheParagraph() {
        val layouter = layouter()
        val first = layouter.layoutParagraph(300f)

        layouter.setTextStyle(Shadow.None, TextDecoration.None)
        layouter.setDrawStyle(Fill)
        assertSame(first, layouter.layoutParagraph(300f))

        layouter.setTextStyle(null, null)
        layouter.setDrawStyle(null)
        assertSame(first, layouter.layoutParagraph(300f))
    }

    @Test
    fun realShadowChangeInvalidatesAndClearingItRestoresDefaultReuse() {
        val layouter = layouter()
        val first = layouter.layoutParagraph(300f)

        layouter.setTextStyle(Shadow(Color.Black, Offset(2f, 3f), 3f), null)
        val shadowed = layouter.layoutParagraph(300f)
        assertNotSame(first, shadowed)

        layouter.setTextStyle(Shadow.None, TextDecoration.None)
        val cleared = layouter.layoutParagraph(300f)
        assertNotSame(shadowed, cleared)
        layouter.setTextStyle(null, null)
        assertSame(cleared, layouter.layoutParagraph(300f))
    }

    @Test
    fun realDrawStyleChangeInvalidatesAndDefaultStyleReusesTheNewParagraph() {
        val layouter = layouter()
        val filled = layouter.layoutParagraph(300f)

        layouter.setDrawStyle(Stroke(width = 2f))
        val outlined = layouter.layoutParagraph(300f)
        assertNotSame(filled, outlined)

        layouter.setDrawStyle(Fill)
        val restored = layouter.layoutParagraph(300f)
        assertNotSame(outlined, restored)
        layouter.setDrawStyle(null)
        assertSame(restored, layouter.layoutParagraph(300f))
    }
}
