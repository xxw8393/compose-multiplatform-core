/*
 * Copyright 2020 The Android Open Source Project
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

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.SkiaFontLoader
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.platform.FontCache
import androidx.compose.ui.text.platform.Typeface
import androidx.compose.ui.text.platform.aliases
import androidx.compose.ui.text.platform.loadedFontRegistrationAlias
import com.google.common.truth.Truth
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Typeface as SkTypeface
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class DesktopFontTest {
    @get:Rule
    val rule = createComposeRule()

    private val fontLoader = SkiaFontLoader()

    private val fontListFontFamily by lazy {
        FontFamily(
            Font(
                "font_desktop/sample_font.ttf"
            ),
            Font(
                "font/test_400_italic.ttf",
                style = FontStyle.Italic
            )
        )
    }

    private val loadedTypeface by lazy {
        val bytes = Thread
            .currentThread()
            .contextClassLoader
            .getResourceAsStream("font_desktop/sample_font.ttf")!!
            .readAllBytes()
        FontMgr.default.makeFromData(Data.makeFromBytes(bytes))
            ?: error("loadedTypeface failed: FontMgr.default.makeFromData returned null")
    }

    private val loadedFontFamily by lazy {
        FontFamily(Typeface(loadedTypeface))
    }

    @Test
    fun ensureRegistered() {
        Truth.assertThat(fontLoader.loadPlatformTypes(FontFamily.Cursive).aliases)
            .isEqualTo(FontFamily.Cursive.aliases)

        Truth.assertThat(fontLoader.loadPlatformTypes(FontFamily.Default).aliases)
            .isEqualTo(FontFamily.SansSerif.aliases)

        Truth.assertThat(fontLoader.loadPlatformTypes(loadedFontFamily).aliases)
            .isEqualTo(listOf("Sample Font"))
    }

    @Test
    fun loadedFontRegistrationAliasIsStableAndBounded() {
        val longIdentity = "composeResources/字体目录/".repeat(40) + "iconfont.ttf"
        val firstAlias = loadedFontRegistrationAlias(longIdentity)
        val secondAlias = loadedFontRegistrationAlias(longIdentity)
        val differentAlias = loadedFontRegistrationAlias("$longIdentity#bold")

        Truth.assertThat(firstAlias).isEqualTo(secondAlias)
        Truth.assertThat(firstAlias).isNotEqualTo(differentAlias)
        Truth.assertThat(firstAlias).startsWith("__compose_font_")
        Truth.assertThat(firstAlias.encodeToByteArray().size).isAtMost(64)
        Truth.assertThat(firstAlias).doesNotContain("composeResources")
    }

    @Test
    fun createFontFamilyResolver_repeated_resolvesDefaultFamily() {
        // Smoke: N× resolver rebuild (hide/full_text_image path) must keep resolving system fonts.
        // Process-shared system FontMgr identity is asserted in skiko FontMgrWithFallbackShareTest.
        val resolvers =
            List(5) { androidx.compose.ui.text.font.createFontFamilyResolver() }
        val results =
            resolvers.map { resolver ->
                resolver.resolve(FontFamily.Default).value
            }
        Truth.assertThat(results).hasSize(5)
        results.forEach { Truth.assertThat(it).isNotNull() }
    }

    @Test
    fun loadedFontFamily_sameAlias_independentFontCaches_keepDistinctTypefaces() {
        val typefaceA = loadResourceTypeface("font_desktop/sample_font.ttf")
        val typefaceB = loadResourceTypeface("font/test_400_italic.ttf")
        Truth.assertThat(typefaceA.uniqueId).isNotEqualTo(typefaceB.uniqueId)
        Truth.assertThat(typefaceA.fontStyle).isNotEqualTo(typefaceB.fontStyle)

        val sharedAlias = "SharedLoadedFontAlias"
        val familyA = FontFamily(Typeface(typefaceA, sharedAlias))
        val familyB = FontFamily(Typeface(typefaceB, sharedAlias))

        val loaderA = SkiaFontLoader(FontCache())
        val loaderB = SkiaFontLoader(FontCache())

        val resultA = loaderA.loadPlatformTypes(familyA)
        val resultB = loaderB.loadPlatformTypes(familyB)

        Truth.assertThat(resultA.aliases).isEqualTo(listOf(sharedAlias))
        Truth.assertThat(resultB.aliases).isEqualTo(listOf(sharedAlias))
        Truth.assertThat(resultA.typeface).isNotEqualTo(resultB.typeface)
        Truth.assertThat(resultA.typeface!!.uniqueId).isEqualTo(typefaceA.uniqueId)
        Truth.assertThat(resultB.typeface!!.uniqueId).isEqualTo(typefaceB.uniqueId)
    }

    private fun loadResourceTypeface(path: String): SkTypeface {
        val bytes =
            Thread.currentThread().contextClassLoader.getResourceAsStream(path)!!.readAllBytes()
        return FontMgr.default.makeFromData(Data.makeFromBytes(bytes))
            ?: error("makeFromData returned null for $path")
    }
}
