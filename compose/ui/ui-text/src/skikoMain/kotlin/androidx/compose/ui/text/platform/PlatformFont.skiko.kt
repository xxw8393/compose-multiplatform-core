/*
 * Copyright 2021 The Android Open Source Project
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

import org.jetbrains.skia.FontStyle as SkFontStyle
import org.jetbrains.skia.Typeface as SkTypeface
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.ExpireAfterAccessCache
import androidx.compose.ui.text.InternalTextApi
import androidx.compose.ui.text.WeakKeysCache
import androidx.compose.ui.text.font.DefaultFontFamily
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontFamilyResolverImpl
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.GenericFontFamily
import androidx.compose.ui.text.font.LoadedFontFamily
import androidx.compose.ui.text.font.Typeface
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.util.fastMap
import androidx.compose.ui.util.fastMapNotNull
import org.jetbrains.skia.FontMgrWithFallback
import org.jetbrains.skia.paragraph.FontCollection
import org.jetbrains.skia.paragraph.TypefaceFontProviderWithFallback
import org.jetbrains.skia.paragraph.TextStyle as SkTextStyle

actual sealed class PlatformFont : Font {
    actual abstract val identity: String
    actual abstract val variationSettings: FontVariation.Settings
    internal actual open val cacheKey: String
        get() = "PlatformFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"
}

/**
 * A Font that's already installed in the system.
 *
 * @param identity Unique identity for a font. Used internally to distinguish fonts.
 * @param weight The weight of the font. The system uses this to match a font to a font request
 * that is given in a [androidx.compose.ui.text.SpanStyle].
 * @param style The style of the font, normal or italic. The system uses this to match a font to a
 * font request that is given in a [androidx.compose.ui.text.SpanStyle].
 *
 * @see FontFamily
 */
@ExperimentalTextApi
actual class SystemFont actual constructor(
    actual override val identity: String,
    actual override val weight: FontWeight,
    actual override val style: FontStyle,
    actual override val variationSettings: FontVariation.Settings,
) : PlatformFont() {

    actual constructor(
        identity: String,
        weight: FontWeight,
        style: FontStyle
    ) : this(identity, weight, style, variationSettings = FontVariation.Settings())

    internal override val cacheKey: String
        get() = "SystemFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"

    @ExperimentalTextApi
    override val loadingStrategy: FontLoadingStrategy = FontLoadingStrategy.Blocking

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SystemFont) return false
        if (identity != other.identity) return false
        if (weight != other.weight) return false
        if (style != other.style) return false
        return variationSettings.settings == other.variationSettings.settings
    }

    override fun hashCode(): Int {
        var result = identity.hashCode()
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        result = 31 * result + variationSettings.settings.hashCode()
        return result
    }

    override fun toString(): String {
        return "SystemFont(identity='$identity', weight=$weight, style=$style, variationSettings=${variationSettings.settings})"
    }
}

/**
 * Defines a Font using a byte array with loaded font data.
 *
 * @param identity Unique identity for a font. Used internally to distinguish fonts.
 * @param getData should return Byte array with loaded font data.
 * @param weight The weight of the font. The system uses this to match a font to a font request
 * that is given in a [androidx.compose.ui.text.SpanStyle].
 * @param style The style of the font, normal or italic. The system uses this to match a font to a
 * font request that is given in a [androidx.compose.ui.text.SpanStyle].
 *
 * @see FontFamily
 */
internal actual class LoadedFont internal actual constructor(
    actual override val identity: String,
    actual val getData: () -> ByteArray,
    actual override val weight: FontWeight,
    actual override val style: FontStyle,
    actual override val variationSettings: FontVariation.Settings,
) : PlatformFont() {

    internal override val cacheKey: String
        get() = "LoadedFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"

    @ExperimentalTextApi
    override val loadingStrategy: FontLoadingStrategy = FontLoadingStrategy.Blocking

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LoadedFont) return false
        if (identity != other.identity) return false
        if (weight != other.weight) return false
        if (style != other.style) return false
        return variationSettings.settings == other.variationSettings.settings
    }

    override fun hashCode(): Int {
        var result = identity.hashCode()
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        result = 31 * result + variationSettings.settings.hashCode()
        return result
    }

    override fun toString(): String {
        return "LoadedFont(identity='$identity', weight=$weight, style=$style, variationSettings=${variationSettings.settings})"
    }
}

private class SkiaBackedTypeface(
    alias: String?,
    val nativeTypeface: SkTypeface
) : Typeface {
    val alias = alias ?: nativeTypeface.familyName
    override val fontFamily: FontFamily? = null
}

/**
 * Returns a Compose [Typeface] from Skia [SkTypeface].
 *
 * @param typeface Android Typeface instance
 */
fun Typeface(typeface: SkTypeface, alias: String? = null): Typeface {
    return SkiaBackedTypeface(alias, typeface)
}

@Suppress("DEPRECATION", "OverridingDeprecatedMember")
@Deprecated(
    "Replaced with PlatformFontLoader during the introduction of async fonts, all usages" +
        " should be replaced",
    ReplaceWith("PlatformFontLoader"),
)
class FontLoader : Font.ResourceLoader {

    private val fontCache: FontCache by lazy { FontCache() }
    internal val fontFamilyResolver: FontFamily.Resolver by lazy {
        createFontFamilyResolver(fontCache)
    }

    // TODO: we need to support:
    //  1. font collection (.ttc). Looks like skia currently doesn't have
    //  proper interfaces or they are broken (.makeFromFile(*, 1) always fails)
    //  2. variable fonts. for them we also need to extend definition interfaces to support
    //  custom variation settings
    @Deprecated(
        "Replaced by FontFamily.Resolver, this method should not be called",
        ReplaceWith("FontFamily.Resolver.resolve(font, )"),
    )
    override fun load(font: Font): SkTypeface {
        if (font !is PlatformFont) {
            throw IllegalArgumentException("Unsupported font type: $font")
        }
        return fontCache.load(font).typeface!!
    }
}

class FontLoadResult(val typeface: SkTypeface?, val aliases: List<String>)

private const val FontAliasHashPrime = 0x100000001b3uL
private const val FontAliasHashOffset = 0xcbf29ce484222325uL
private const val FontAliasHashSecondOffset = 0x84222325cbf29ce4uL

/**
 * Keeps the native registration alias bounded while the full key remains available to Compose
 * caches. Two independent 64-bit FNV-1a lanes make collisions negligible for an in-process font
 * collection without introducing a hashing dependency into ui-text.
 */
internal fun loadedFontRegistrationAlias(cacheKey: String): String {
    val bytes = cacheKey.encodeToByteArray()

    fun hash(offset: ULong): ULong {
        var result = offset
        for (byte in bytes) {
            result = (result xor (byte.toInt() and 0xff).toULong()) * FontAliasHashPrime
        }
        return result
    }

    val first = hash(FontAliasHashOffset).toString(16).padStart(16, '0')
    val second = hash(FontAliasHashSecondOffset).toString(16).padStart(16, '0')
    return "__compose_font_$first$second"
}

internal typealias PlatformTypefaceResolveHook = (
    cache: FontCache,
    aliases: List<String>,
    style: SkFontStyle,
    weight: FontWeight,
) -> FontLoadResult?

/**
 * Optional host hook for [FontCache.loadPlatformTypes]; `null` keeps JetBrains default lookup.
 * HarmonyOS registers VF **wght** resolution from ohosMain (no expect/actual on other targets).
 */
internal object PlatformFontLoadHook {
    var resolvePlatformTypefaces: PlatformTypefaceResolveHook? = null

    // Installed only by ohosMain. Null keeps ParagraphBuilder's original shared cache policy.
    var paragraphStyleCacheForResolver:
        ((FontFamilyResolverImpl) -> WeakKeysCache<Any, SkTextStyle>)? = null
}

@OptIn(ExperimentalTextApi::class, InternalTextApi::class)
internal class FontCache {
    internal val fonts = FontCollection()
    private val fontProvider = TypefaceFontProviderWithFallback()
    private val registered: MutableSet<String> = HashSet()
    private val typefacesCache = ExpireAfterAccessCache<String, SkTypeface>(
        60_000_000_000 // 1 minute
    )
    private val lock = makeSynchronizedObject()

    init {
        fonts.setDefaultFontManager(FontMgrWithFallback(fontProvider))
        fonts.setAssetFontManager(fontProvider)
        FontCacheInstances.register(this)
    }

    internal fun clearLoadCacheForLowMemory() {
        (typefacesCache as? ExpireAfterAccessCache<String, SkTypeface>)?.clearAll()
    }

    internal fun load(font: PlatformFont): FontLoadResult = synchronized(lock) {
        val logicalKey = font.cacheKey
        val typeface = typefacesCache.getOrPut(logicalKey) {
            loadTypeface(font)
        }
        val registrationAlias =
            if (font is LoadedFont) loadedFontRegistrationAlias(logicalKey) else logicalKey
        ensureRegistered(typeface, registrationAlias)
        return@synchronized FontLoadResult(typeface, listOf(registrationAlias))
    }

    internal fun loadPlatformTypes(
        fontFamily: FontFamily,
        fontWeight: FontWeight = FontWeight.Normal,
        fontStyle: FontStyle = FontStyle.Normal
    ): FontLoadResult = synchronized(lock) {
        // Weight already intercepted by FontFamily.Resolver (OHOSResolveInterceptor / iOS / …).
        val aliases = ensureRegistered(fontFamily)
        val style = fontStyle.toSkFontStyle().withWeight(fontWeight.weight)
        PlatformFontLoadHook.resolvePlatformTypefaces
            ?.invoke(this, aliases, style, fontWeight)
            ?.let { return@synchronized it }
        // Process-wide cache is safe for system / generic aliases. LoadedFontFamily defaults
        // alias to familyName (or a caller-chosen string) and is registered per FontCache, so
        // sharing (aliases, weight, slant) across instances can return another cache's typeface.
        val shareProcessWide = fontFamily !is LoadedFontFamily
        if (shareProcessWide) {
            GlobalTypefaceCache.get(aliases, fontWeight.weight, style.slant.ordinal)?.let {
                return@synchronized it
            }
        }
        val typeface = fonts.findTypefaces(aliases.toTypedArray(), style).firstOrNull()
            ?: error(
                "loadPlatformTypes: no typeface for aliases=$aliases weight=${fontWeight.weight}"
            )
        val result = FontLoadResult(typeface, aliases)
        if (shareProcessWide) {
            GlobalTypefaceCache.put(aliases, fontWeight.weight, style.slant.ordinal, result)
        }
        return@synchronized result
    }

    internal fun ensureRegistered(
        typeface: SkTypeface,
        key: String,
    ) {
        if (!registered.contains(key)) {
            fontProvider.registerTypeface(typeface, key)
            registered.add(key)
            fonts.paragraphCache.reset()
        }
    }

    private fun ensureRegistered(fontFamily: FontFamily): List<String> =
        when (fontFamily) {
            is FontListFontFamily -> {
                val fonts = fontFamily.fonts.fastMapNotNull {
                    if (it is SystemFont) it.identity
                    else null
                }
                if (fonts.size == fontFamily.fonts.size) {
                    fonts
                } else {
                    throw IllegalArgumentException(
                        "Don't load FontListFontFamily through ensureRegistered: $fontFamily"
                    )
                }
            }
            is LoadedFontFamily -> {
                val typeface = fontFamily.typeface as SkiaBackedTypeface
                ensureRegistered(typeface.nativeTypeface, typeface.alias)
                listOf(typeface.alias)
            }
            is GenericFontFamily -> fontFamily.aliases
            is DefaultFontFamily -> FontFamily.SansSerif.aliases
        }
}

internal enum class Platform {
    Unknown,
    Linux,
    Windows,
    MacOS,
    IOS,
    TvOS,
    WatchOS,
    Android, // use case: a web app running in Chrome Android
    OHOS,
}

internal expect fun currentPlatform(): Platform
internal expect fun loadTypeface(font: Font): SkTypeface

internal val GenericFontFamily.aliases
    get() = GenericFontFamiliesMapping[name]
        ?: error("Unknown generic font family $name")

private val GenericFontFamiliesMapping: Map<String, List<String>> by lazy {
    when (currentPlatform()) {
        Platform.Linux ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Noto Sans", "DejaVu Sans", "Arial"),
                FontFamily.Serif.name to listOf("Noto Serif", "DejaVu Serif", "Times New Roman"),
                FontFamily.Monospace.name to listOf("Noto Sans Mono", "DejaVu Sans Mono", "Consolas"),
                FontFamily.Cursive.name to listOf("Comic Sans MS")
            )
        Platform.Windows ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Segoe UI", "Arial"),
                FontFamily.Serif.name to listOf("Times New Roman"),
                FontFamily.Monospace.name to listOf("Consolas"),
                FontFamily.Cursive.name to listOf("Comic Sans MS")
            )
        Platform.MacOS, Platform.IOS, Platform.TvOS, Platform.WatchOS ->
            mapOf(
                FontFamily.SansSerif.name to listOf(".AppleSystemUIFont", "Helvetica Neue", "Helvetica"),
                FontFamily.Serif.name to listOf(".AppleSystemUIFontSerif", "Times", "Times New Roman"),
                FontFamily.Monospace.name to listOf(".AppleSystemUIFontMonospaced", "Menlo", "Courier"),
                FontFamily.Cursive.name to listOf("Apple Chancery", "Snell Roundhand")
            )
        Platform.Android ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Roboto", "Noto Sans"),
                FontFamily.Serif.name to listOf("Roboto Serif", "Noto Serif"),
                FontFamily.Monospace.name to listOf("Roboto Mono", "Noto Sans Mono"),
                FontFamily.Cursive.name to listOf("Comic Sans MS")
            )
        Platform.OHOS ->
            mapOf(
                FontFamily.SansSerif.name to
                    listOf(
                        "HarmonyOS Sans", "HarmonyOS-Sans",
                        "HarmonyOS Sans SC", "HarmonyOS-Sans-SC",
                    ),
                FontFamily.Serif.name to
                    listOf(
                        "HarmonyOS Sans SC", "HarmonyOS-Sans-SC",
                        "HarmonyOS Sans", "HarmonyOS-Sans",
                    ),
                FontFamily.Monospace.name to
                    listOf("HarmonyOS Sans Mono", "HarmonyOS-Sans-Mono", "Monospace"),
                FontFamily.Cursive.name to
                    listOf(
                        "HarmonyOS Sans SC", "HarmonyOS-Sans-SC",
                        "HarmonyOS Sans", "HarmonyOS-Sans",
                    ),
            )
        Platform.Unknown ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Arial"),
                FontFamily.Serif.name to listOf("Times New Roman"),
                FontFamily.Monospace.name to listOf("Consolas"),
                FontFamily.Cursive.name to listOf("Comic Sans MS")
            )
    }
}

internal fun FontVariation.Settings.toSkiaFontVariationList(): List<org.jetbrains.skia.FontVariation> {
    return settings.fastMap { setting ->
        org.jetbrains.skia.FontVariation(setting.axisName, setting.toVariationValue(null))
    }
}

internal fun SkTypeface.cloneWithVariationSettings(variationSettings: FontVariation.Settings): SkTypeface {
    if (variationSettings.settings.isEmpty()) return this
    val variations = variationSettings.toSkiaFontVariationList()
    return makeClone(variations.toTypedArray())
}

/** Key for [GlobalTypefaceCache]: family aliases + intercepted weight + slant ordinal. */
internal data class PlatformTypefaceKey(
    val aliases: List<String>,
    val weight: Int,
    val slant: Int,
)

/**
 * Process-wide typeface result cache for [FontCache.loadPlatformTypes] of system / generic
 * families only. [LoadedFontFamily] is excluded at the call site: its alias is not instance-
 * unique, so a shared (aliases, weight, slant) key would mix typefaces across [FontCache]s.
 *
 * Upstream skiko 1.9/1.12 implementation that was dropped during the first 1.12 port of this
 * fork; restored here. It is a different level than the per-[FontCache] `typefacesCache`: this
 * one caches resolved family/alias lookups process-wide (every FontCache instance, resolver
 * rebuilds, extra windows, route re-entry), keyed by (aliases, weight, slant). The
 * per-instance `typefacesCache` caches per-`PlatformFont.cacheKey` loads with 1-minute
 * expire-after-access. Both levels are invalidated together by [TextPlatformFontCache].
 *
 * Bounded LRU ([MAX_CACHE_SIZE]) with access-order promotion; guarded by [lock] so repeated
 * FontCollection lookups / SkTypeface creation are avoided across threads and instances.
 */
internal object GlobalTypefaceCache {
    private const val MAX_CACHE_SIZE = 128

    private val lock = makeSynchronizedObject()
    private val cache = LinkedHashMap<PlatformTypefaceKey, FontLoadResult>(16, 0.75f)

    fun get(aliases: List<String>, weight: Int, slant: Int): FontLoadResult? = synchronized(lock) {
        val key = PlatformTypefaceKey(aliases, weight, slant)
        val value = cache.remove(key) ?: return@synchronized null
        cache[key] = value
        value
    }

    fun put(aliases: List<String>, weight: Int, slant: Int, result: FontLoadResult) =
        synchronized(lock) {
            val key = PlatformTypefaceKey(aliases, weight, slant)
            cache.remove(key)
            cache[key] = result
            while (cache.size > MAX_CACHE_SIZE) {
                val oldestKey = cache.keys.firstOrNull() ?: break
                cache.remove(oldestKey)
            }
        }

    fun clear() = synchronized(lock) {
        cache.clear()
    }
}

internal object FontCacheInstances {
    private val lock = makeSynchronizedObject()
    private val caches = ArrayList<WeakReference<FontCache>>()

    fun register(cache: FontCache) = synchronized(lock) {
        caches.removeAll { it.get() == null }
        if (caches.none { it.get() === cache }) {
            caches.add(WeakReference(cache))
        }
    }

    fun clearAllLoadCaches() = synchronized(lock) {
        caches.forEach { it.get()?.clearLoadCacheForLowMemory() }
        caches.removeAll { it.get() == null }
    }
}

/**
 * Platform hook for font cache trimming: memory pressure (OHOS LowMemoryMonitor), font
 * configuration / system font change, and full composition refresh.
 *
 * Both levels are cleared together so they cannot go out of sync: [GlobalTypefaceCache]
 * (process-wide aliases/weight/slant results) and every registered [FontCache] load cache.
 *
 * Fact: the global typeface cache is upstream skiko 1.9/1.12 implementation. It existed in this
 * fork up to 030d31ab0f5 ("Integrate ET 1.12 adaptation onto HW baseline") and was dropped during
 * the later 1.12 port/rebase — this is a port gap, not a design choice.
 */
object TextPlatformFontCache {
    fun clearGlobalTypefaceCache() {
        GlobalTypefaceCache.clear()
    }

    fun clearFontLoadCaches() {
        FontCacheInstances.clearAllLoadCaches()
    }
}
