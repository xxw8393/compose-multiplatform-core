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

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.font.FontFamilyResolverImpl
import androidx.compose.ui.text.font.SkiaFontLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class OhosFontResolvedStyleCacheTest {
    private data class Style(val size: Int)

    @Test
    fun equalStylesReuseValueWithinResolver() {
        val cache = OhosFontResolvedStyleCache<Style, Any>()
        val resolver = FontFamilyResolverImpl(SkiaFontLoader())
        val style = Style(16)
        var creations = 0
        val first = cache.getOrPut(resolver, style) { creations++; Any() }
        val second = cache.getOrPut(resolver, style.copy()) { creations++; Any() }

        assertSame(first, second)
        assertEquals(1, creations)
        assertEquals(16, style.size)
    }

    @Test
    fun equalStylesDoNotCrossResolversEvenWithSharedFontCollection() {
        val cache = OhosFontResolvedStyleCache<Style, Any>()
        val loader = SkiaFontLoader()
        val firstResolver = FontFamilyResolverImpl(loader)
        val secondResolver = FontFamilyResolverImpl(loader)
        val style = Style(16)
        val first = cache.getOrPut(firstResolver, style) { Any() }
        val second = cache.getOrPut(secondResolver, style) { Any() }

        assertNotSame(first, second)
        assertSame(first, cache.getOrPut(firstResolver, style) { Any() })
        assertSame(second, cache.getOrPut(secondResolver, style) { Any() })
    }

    @Test
    fun differentStylesHaveDifferentValuesWithinResolver() {
        val cache = OhosFontResolvedStyleCache<Style, Any>()
        val resolver = FontFamilyResolverImpl(SkiaFontLoader())
        val firstStyle = Style(16)
        val secondStyle = Style(20)
        val first = cache.getOrPut(resolver, firstStyle) { Any() }
        val second = cache.getOrPut(resolver, secondStyle) { Any() }

        assertNotSame(first, second)
        assertSame(first, cache.getOrPut(resolver, firstStyle) { Any() })
        assertSame(second, cache.getOrPut(resolver, secondStyle) { Any() })
    }
}
