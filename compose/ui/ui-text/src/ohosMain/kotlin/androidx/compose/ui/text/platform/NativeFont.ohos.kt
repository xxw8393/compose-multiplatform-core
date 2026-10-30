/*
 * Copyright 2026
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

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.InternalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontStyle as SkFontStyle
import org.jetbrains.skia.FontWidth
import org.jetbrains.skia.Typeface as SkTypeface

/**
 * Strategy for creating a [LoadedFont] typeface.
 *
 * **Commercial Skia path:** [DefaultLoadedFontTypefaceLoader] via [FontMgr].
 *
 * **Legacy (fusion / OHRender) path:** optional [LoadedFontTypefaceLoaders.fusionLoader] injected
 * only from the fusionRenderer source set when that backend is activated. Legacy must not leak into
 * skikoMain ParagraphBuilder / PlatformFont.
 */
@InternalTextApi
interface LoadedFontTypefaceLoader {
    fun loadTypeface(data: ByteArray, ttcIndex: Int): SkTypeface
}

/**
 * Resolver for the active [LoadedFontTypefaceLoader].
 *
 * [fusionLoader] is a **legacy** injection point (fusion / OHRender). Classic Skia builds leave it
 * null and always use [DefaultLoadedFontTypefaceLoader].
 */
@InternalTextApi
object LoadedFontTypefaceLoaders {
    /** Legacy fusion/OHRender loader; null on commercial Skia path. */
    var fusionLoader: LoadedFontTypefaceLoader? = null

    val active: LoadedFontTypefaceLoader
        get() = fusionLoader ?: DefaultLoadedFontTypefaceLoader
}

/** Commercial Skia self-render loader. */
@InternalTextApi
object DefaultLoadedFontTypefaceLoader : LoadedFontTypefaceLoader {
    override fun loadTypeface(data: ByteArray, ttcIndex: Int): SkTypeface =
        FontMgr.default.makeFromData(Data.makeFromBytes(data), ttcIndex)
            ?: error("loadTypeface makeFromData failed")
}

@OptIn(ExperimentalTextApi::class, InternalTextApi::class)
internal actual fun loadTypeface(font: Font): SkTypeface {
    if (font !is PlatformFont) {
        throw IllegalArgumentException("Unsupported font type: $font")
    }
    @Suppress("REDUNDANT_ELSE_IN_WHEN")
    val typeface =
        when (font) {
            is LoadedFont -> LoadedFontTypefaceLoaders.active.loadTypeface(font.getData(), 0)
            is SystemFont -> {
                val base =
                    FontMgr.default.legacyMakeTypeface(font.identity, font.skFontStyle)
                        ?: error("loadTypeface legacyMakeTypeface failed")
                base.withOhosWghtAxis(font.weight.weight)
            }
            else -> throw IllegalArgumentException("Unsupported font type: $font")
        }.cloneWithVariationSettings(font.variationSettings)
    // This is a load event, not proof that the paragraph consumed this face. LoadedFont
    // registration happens later in shared FontCache; report its expected alias explicitly.
    val expectedAlias =
        if (font is LoadedFont) {
            loadedFontRegistrationAlias(font.cacheKey)
        } else {
            font.cacheKey
        }
    androidx.compose.ui.graphics.kLog.d(
        "FONT_DIAG load identity=${font.identity} declaredWeight=${font.weight.weight} " +
            "style=${font.style} family=${typeface.familyName} expectedAlias=$expectedAlias " +
            "scale=${androidx.compose.ui.text.font.OHOSResolveInterceptor.fontWeightScale}"
    )
    return typeface
}

private val Font.skFontStyle: SkFontStyle
    get() =
        SkFontStyle(
            weight = weight.weight,
            width = FontWidth.NORMAL,
            slant = if (style == FontStyle.Italic) FontSlant.ITALIC else FontSlant.UPRIGHT,
        )

internal actual fun currentPlatform(): Platform = Platform.OHOS

/**
 * HarmonyOS system VF fonts expose a `wght` axis; SkParagraph resolves by registered family alias,
 * so each instantiated weight is registered under its own key (ohosMain plugin only).
 */
internal fun FontCache.ohosResolvePlatformTypefaces(
    aliases: List<String>,
    style: SkFontStyle,
    weight: FontWeight,
): FontLoadResult? {
    val registeredAliases = ArrayList<String>(aliases.size)
    val seenFamilies = HashSet<String>()
    var first: SkTypeface? = null
    for (alias in aliases) {
        val face = fonts.findTypefaces(arrayOf(alias), style).firstOrNull()
        if (face == null) {
            androidx.compose.ui.graphics.kLog.d(
                "FONT_DIAG lookupMiss cache=${hashCode()} collection=${fonts.hashCode()} " +
                    "alias=$alias requestedWeight=${weight.weight}"
            )
            continue
        }
        if (!seenFamilies.add(face.familyName)) continue
        val instantiated = face.withOhosWghtAxis(weight.weight)
        val key = buildString {
            append(alias)
            append("#wght=")
            append(weight.weight)
            if (style.slant != org.jetbrains.skia.FontSlant.UPRIGHT) {
                append("#italic")
            }
        }
        ensureRegistered(instantiated, key)
        androidx.compose.ui.graphics.kLog.d(
            "FONT_DIAG registered cache=${hashCode()} collection=${fonts.hashCode()} " +
                "sourceAlias=$alias alias=$key requestedWeight=${weight.weight} " +
                "family=${instantiated.familyName}"
        )
        registeredAliases += key
        if (first == null) first = instantiated
    }
    val typeface = first ?: return null
    return FontLoadResult(typeface, registeredAliases)
}
