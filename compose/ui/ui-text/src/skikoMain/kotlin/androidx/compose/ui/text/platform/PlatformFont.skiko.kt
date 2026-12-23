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
import androidx.compose.ui.text.font.SkiaFontLoader
import androidx.compose.ui.text.font.Typeface
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.util.fastMap
import androidx.compose.ui.util.fastMapNotNull
import kotlin.concurrent.Volatile
import org.jetbrains.skia.FontMgrWithFallback
import org.jetbrains.skia.FontStyle as SkFontStyle
import org.jetbrains.skia.Typeface as SkTypeface
import org.jetbrains.skia.paragraph.FontCollection
import org.jetbrains.skia.paragraph.TextStyle as SkTextStyle
import org.jetbrains.skia.paragraph.TypefaceFontProviderWithFallback

actual sealed class PlatformFont : Font {
    actual abstract val identity: String
    actual abstract val variationSettings: FontVariation.Settings
    internal actual open val cacheKey: String
        get() =
            "PlatformFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"
}

/**
 * A Font that's already installed in the system.
 *
 * @param identity Unique identity for a font. Used internally to distinguish fonts.
 * @param weight The weight of the font. The system uses this to match a font to a font request that
 *   is given in a [androidx.compose.ui.text.SpanStyle].
 * @param style The style of the font, normal or italic. The system uses this to match a font to a
 *   font request that is given in a [androidx.compose.ui.text.SpanStyle].
 * @see FontFamily
 */
@ExperimentalTextApi
actual class SystemFont
actual constructor(
    actual override val identity: String,
    actual override val weight: FontWeight,
    actual override val style: FontStyle,
    actual override val variationSettings: FontVariation.Settings,
) : PlatformFont() {

    actual constructor(
        identity: String,
        weight: FontWeight,
        style: FontStyle,
    ) : this(identity, weight, style, variationSettings = FontVariation.Settings())

    internal override val cacheKey: String
        get() =
            "SystemFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"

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
 * @param weight The weight of the font. The system uses this to match a font to a font request that
 *   is given in a [androidx.compose.ui.text.SpanStyle].
 * @param style The style of the font, normal or italic. The system uses this to match a font to a
 *   font request that is given in a [androidx.compose.ui.text.SpanStyle].
 * @see FontFamily
 */
internal actual class LoadedFont
internal actual constructor(
    actual override val identity: String,
    actual val getData: () -> ByteArray,
    actual override val weight: FontWeight,
    actual override val style: FontStyle,
    actual override val variationSettings: FontVariation.Settings,
) : PlatformFont() {

    internal override val cacheKey: String
        get() =
            "LoadedFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"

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

private class SkiaBackedTypeface(alias: String?, val nativeTypeface: SkTypeface) : Typeface {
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

    private val fontCache: FontCache by lazy { fontCacheForNewResolver() }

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

/**
 * Registration key for [LoadedFontFamily] on [FontCache.Shared]. Display alias alone can collide
 * when two loaded faces share a name; fold in Skia [SkTypeface.uniqueId].
 */
internal fun loadedFontFamilyRegistrationAlias(displayAlias: String, uniqueId: Int): String =
    loadedFontRegistrationAlias("$displayAlias#$uniqueId")

internal typealias PlatformTypefaceResolveHook =
    (
        cache: FontCache, aliases: List<String>, style: SkFontStyle, weight: FontWeight,
    ) -> FontLoadResult?

/**
 * Optional host hook for [FontCache.loadPlatformTypes]; `null` keeps JetBrains default lookup.
 * HarmonyOS registers VF **wght** resolution from ohosMain (no expect/actual on other targets).
 */
internal object PlatformFontLoadHook {
    var resolvePlatformTypefaces: PlatformTypefaceResolveHook? = null

    // Installed only by ohosMain. Null keeps ParagraphBuilder's original shared cache policy.
    var paragraphStyleCacheForResolver:
        ((FontFamilyResolverImpl) -> WeakKeysCache<Any, SkTextStyle>)? =
        null

    /**
     * Drops the platform's text-style caches. Installed only by ohosMain, where the caches are
     * thread-local and hold native handles; null means there is nothing platform-specific to drop.
     *
     * Must be invoked on the owning (render) thread, which is where the ohosMain-installed
     * `clearTextStyleCaches` clears its thread-local caches.
     */
    var clearTextStyleCaches: (() -> Unit)? = null
}

/**
 * Skia-backed font registration + [FontCollection] for Compose text.
 *
 * **Default** (all Skia targets including OHOS): [createPrivate] via [fontCacheForNewResolver] —
 * one [FontCache] per [androidx.compose.ui.text.font.createFontFamilyResolver] / controller. OHOS
 * controllers create the resolver once and [hardTrimAndCloseForDispose] after composition drop.
 * System [org.jetbrains.skia.FontMgr] may still be process-shared (skiko SharedSystemFontMgr).
 *
 * [Shared] + retain/release remains an **opt-in A/B** path (not wired by default OHOS locals).
 * [LoadedFontFamily] isolation on Shared uses [loadedFontFamilyRegistrationAlias].
 */
@OptIn(ExperimentalTextApi::class, InternalTextApi::class)
internal class FontCache private constructor() {
    internal val fonts = FontCollection()
    private val fontProvider = TypefaceFontProviderWithFallback()
    private val registered: MutableSet<String> = HashSet()
    private val typefacesCache =
        ExpireAfterAccessCache<String, SkTypeface>(
            60_000_000_000 // 1 minute
        )
    private val lock = makeSynchronizedObject()
    @Volatile private var isClosed = false
    internal val closed: Boolean get() = isClosed

    init {
        fonts.setDefaultFontManager(FontMgrWithFallback(fontProvider))
        fonts.setAssetFontManager(fontProvider)
        FontCacheInstances.register(this)
        // Notify after registration so OHOS glyph prewarm can arm against a live cache without
        // forcing FontCollection on text-free controllers (listener is a no-op until installed).
        TextPlatformFontCache.notifyPrivateFontCacheCreated()
    }

    companion object {
        private val sharedLock = makeSynchronizedObject()
        private var sharedInstance: FontCache? = null
        /** Controller ids that currently pin [Shared] (OHOS lifecycle). */
        private val sharedHolders = LinkedHashSet<String>()

        /**
         * Process-shared [FontCache] for **opt-in A/B** (not default). Avoids paying [FontCache]
         * init on every resolver when callers use [retainSharedForController] /
         * [releaseSharedForController]. Dropped when the last holder releases.
         */
        internal val Shared: FontCache
            get() =
                synchronized(sharedLock) {
                    sharedInstance ?: FontCache().also { sharedInstance = it }
                }

        /** Non-OHOS default / tests: new [FontCollection] per call. */
        internal fun createPrivate(): FontCache = FontCache()

        /** Pin [Shared] for [controllerId]. Idempotent. A/B / tests only. */
        internal fun retainSharedForController(controllerId: String) {
            if (controllerId.isEmpty()) return
            synchronized(sharedLock) {
                if (sharedHolders.add(controllerId)) {
                    if (sharedInstance == null) {
                        sharedInstance = FontCache()
                    }
                }
            }
        }

        /**
         * Unpin [Shared] for [controllerId]. Idempotent. Last holder → hard-trim + drop Shared.
         *
         * @return true if Shared was dropped (last holder).
         */
        internal fun releaseSharedForController(controllerId: String): Boolean {
            if (controllerId.isEmpty()) return false
            return synchronized(sharedLock) {
                if (!sharedHolders.remove(controllerId)) return@synchronized false
                if (sharedHolders.isNotEmpty()) return@synchronized false
                val dying = sharedInstance
                sharedInstance = null
                dying?.hardTrimForIdle()
                GlobalTypefaceCache.clear()
                true
            }
        }

        internal fun sharedHolderCountForTest(): Int =
            synchronized(sharedLock) { sharedHolders.size }
    }

    internal fun clearLoadCacheForLowMemory() {
        synchronized(lock) {
            if (isClosed) return
            (typefacesCache as? ExpireAfterAccessCache<String, SkTypeface>)?.clearAll()
        }
    }

    /**
     * Drop Skia's process-local [FontCollection.paragraphCache] entries held by this [FontCache].
     *
     * Closing individual [org.jetbrains.skia.paragraph.Paragraph] instances does not shrink this
     * cache; route dispose / low-memory must reset it or shaped paragraph nets stick in jemalloc
     * across Back rounds. Trim the live instance(s) via [TextPlatformFontCache] / dispose close —
     * do not rely on GC of abandoned FontCaches.
     */
    internal fun resetParagraphCacheForTrim() {
        synchronized(lock) {
            if (isClosed || fonts.isClosed) return
            runCatching { fonts.paragraphCache.reset() }
        }
    }

    /**
     * Live Skia [org.jetbrains.skia.paragraph.ParagraphCache] entry count for this shell (0 if
     * closed). Count-only — Skia does not expose a byte size for the shaped nets.
     */
    internal fun paragraphCacheEntryCount(): Int =
        synchronized(lock) {
            if (isClosed || fonts.isClosed) return@synchronized 0
            runCatching { fonts.paragraphCache.count }.getOrDefault(0)
        }

    /** Empty load + paragraph caches (Shared last-holder or private dispose pre-close). */
    internal fun hardTrimForIdle() {
        synchronized(lock) {
            if (isClosed) return
            trimCachesUnlocked()
        }
    }

    /**
     * Private-controller dispose: trim nets then close [FontCollection] + fallback
     * [TypefaceFontProviderWithFallback] so jemalloc can drop them without waiting for K/N
     * finalizer. Do **not** call while composition still measures/draws with this cache — invoke
     * after [disposeMediator].
     *
     * Closing [fonts] also drops the native font manager bound to it in [init]
     * (`fonts.setDefaultFontManager(FontMgrWithFallback(...))`). It is *not* process-shared
     * (`SharedSystemFontMgr` does not exist), so every rebuild re-creates one and on OHOS that
     * constructor re-scans the whole system font stack.
     *
     * Holds [lock] for the whole close so concurrent [load] / [loadPlatformTypes] cannot race a
     * half-closed native object. Idempotent.
     */
    internal fun hardTrimAndCloseForDispose() {
        synchronized(lock) {
            if (isClosed) return
            trimCachesUnlocked()
            isClosed = true
            runCatching { if (!fonts.isClosed) fonts.close() }
            runCatching { if (!fontProvider.isClosed) fontProvider.close() }
        }
        FontCacheInstances.unregister(this)
    }

    private fun trimCachesUnlocked() {
        (typefacesCache as? ExpireAfterAccessCache<String, SkTypeface>)?.clearAll()
        runCatching { if (!fonts.isClosed) fonts.paragraphCache.reset() }
        registered.clear()
    }

    internal fun load(font: PlatformFont): FontLoadResult =
        synchronized(lock) {
            check(!isClosed) { "FontCache is closed" }
            val logicalKey = font.cacheKey
            val typeface = typefacesCache.getOrPut(logicalKey) { loadTypeface(font) }
            val registrationAlias =
                if (font is LoadedFont) loadedFontRegistrationAlias(logicalKey) else logicalKey
            ensureRegistered(typeface, registrationAlias)
            return@synchronized FontLoadResult(typeface, listOf(registrationAlias))
        }

    internal fun loadPlatformTypes(
        fontFamily: FontFamily,
        fontWeight: FontWeight = FontWeight.Normal,
        fontStyle: FontStyle = FontStyle.Normal,
    ): FontLoadResult =
        synchronized(lock) {
            check(!isClosed) { "FontCache is closed" }
            // Weight already intercepted by FontFamily.Resolver (OHOSResolveInterceptor / iOS / …).
            val aliases = ensureRegistered(fontFamily)
            val style = fontStyle.toSkFontStyle().withWeight(fontWeight.weight)
            // Process-wide cache is safe for system / generic aliases. LoadedFontFamily uses
            // unique registration aliases on Shared — still excluded from GlobalTypefaceCache.
            // OHOS wght hook must NOT bypass this: otherwise GlobalTypefaceCache stays empty and
            // every resolver rebuild / extra window re-runs FaceRec/clone work without the 128 cap.
            val shareProcessWide = fontFamily !is LoadedFontFamily
            if (shareProcessWide) {
                GlobalTypefaceCache.get(aliases, fontWeight.weight, style.slant.ordinal)?.let {
                    return@synchronized it
                }
            }
            val hooked =
                PlatformFontLoadHook.resolvePlatformTypefaces?.invoke(
                    this,
                    aliases,
                    style,
                    fontWeight,
                )
            val result =
                hooked
                    ?: run {
                        val typeface =
                            fonts.findTypefaces(aliases.toTypedArray(), style).firstOrNull()
                                ?: error(
                                    "loadPlatformTypes: no typeface for aliases=$aliases " +
                                        "weight=${fontWeight.weight}"
                                )
                        FontLoadResult(typeface, aliases)
                    }
            if (shareProcessWide) {
                GlobalTypefaceCache.put(aliases, fontWeight.weight, style.slant.ordinal, result)
            }
            return@synchronized result
        }

    internal fun ensureRegistered(typeface: SkTypeface, key: String) {
        // Callers hold [lock]; refuse post-close registration into a closed FontCollection.
        if (isClosed || fonts.isClosed) return
        if (!registered.contains(key)) {
            fontProvider.registerTypeface(typeface, key)
            registered.add(key)
            fonts.paragraphCache.reset()
        }
    }

    private fun ensureRegistered(fontFamily: FontFamily): List<String> =
        when (fontFamily) {
            is FontListFontFamily -> {
                val fonts =
                    fontFamily.fonts.fastMapNotNull { if (it is SystemFont) it.identity else null }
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
                val registrationAlias =
                    loadedFontFamilyRegistrationAlias(
                        typeface.alias,
                        typeface.nativeTypeface.uniqueId,
                    )
                ensureRegistered(typeface.nativeTypeface, registrationAlias)
                listOf(registrationAlias)
            }
            is GenericFontFamily -> fontFamily.aliases
            is DefaultFontFamily -> FontFamily.SansSerif.aliases
        }
}

/**
 * FontCache used by [androidx.compose.ui.text.font.createFontFamilyResolver] / default
 * [androidx.compose.ui.text.font.SkiaFontLoader].
 *
 * Default is **private** (iOS-aligned). [FontCache.Shared] remains available for OHOS A/B via
 * explicit retain/release callers — not the default resolver path.
 */
internal fun fontCacheForNewResolver(): FontCache = FontCache.createPrivate()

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
    get() = GenericFontFamiliesMapping[name] ?: error("Unknown generic font family $name")

private val GenericFontFamiliesMapping: Map<String, List<String>> by lazy {
    when (currentPlatform()) {
        Platform.Linux ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Noto Sans", "DejaVu Sans", "Arial"),
                FontFamily.Serif.name to listOf("Noto Serif", "DejaVu Serif", "Times New Roman"),
                FontFamily.Monospace.name to
                    listOf("Noto Sans Mono", "DejaVu Sans Mono", "Consolas"),
                FontFamily.Cursive.name to listOf("Comic Sans MS"),
            )
        Platform.Windows ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Segoe UI", "Arial"),
                FontFamily.Serif.name to listOf("Times New Roman"),
                FontFamily.Monospace.name to listOf("Consolas"),
                FontFamily.Cursive.name to listOf("Comic Sans MS"),
            )
        Platform.MacOS,
        Platform.IOS,
        Platform.TvOS,
        Platform.WatchOS ->
            mapOf(
                FontFamily.SansSerif.name to
                    listOf(".AppleSystemUIFont", "Helvetica Neue", "Helvetica"),
                FontFamily.Serif.name to
                    listOf(".AppleSystemUIFontSerif", "Times", "Times New Roman"),
                FontFamily.Monospace.name to
                    listOf(".AppleSystemUIFontMonospaced", "Menlo", "Courier"),
                FontFamily.Cursive.name to listOf("Apple Chancery", "Snell Roundhand"),
            )
        Platform.Android ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Roboto", "Noto Sans"),
                FontFamily.Serif.name to listOf("Roboto Serif", "Noto Serif"),
                FontFamily.Monospace.name to listOf("Roboto Mono", "Noto Sans Mono"),
                FontFamily.Cursive.name to listOf("Comic Sans MS"),
            )
        Platform.OHOS ->
            mapOf(
                FontFamily.SansSerif.name to
                    listOf(
                        "HarmonyOS Sans",
                        "HarmonyOS-Sans",
                        "HarmonyOS Sans SC",
                        "HarmonyOS-Sans-SC",
                    ),
                FontFamily.Serif.name to
                    listOf(
                        "HarmonyOS Sans SC",
                        "HarmonyOS-Sans-SC",
                        "HarmonyOS Sans",
                        "HarmonyOS-Sans",
                    ),
                FontFamily.Monospace.name to
                    listOf("HarmonyOS Sans Mono", "HarmonyOS-Sans-Mono", "Monospace"),
                FontFamily.Cursive.name to
                    listOf(
                        "HarmonyOS Sans SC",
                        "HarmonyOS-Sans-SC",
                        "HarmonyOS Sans",
                        "HarmonyOS-Sans",
                    ),
            )
        Platform.Unknown ->
            mapOf(
                FontFamily.SansSerif.name to listOf("Arial"),
                FontFamily.Serif.name to listOf("Times New Roman"),
                FontFamily.Monospace.name to listOf("Consolas"),
                FontFamily.Cursive.name to listOf("Comic Sans MS"),
            )
    }
}

internal fun FontVariation.Settings.toSkiaFontVariationList():
    List<org.jetbrains.skia.FontVariation> {
    return settings.fastMap { setting ->
        org.jetbrains.skia.FontVariation(setting.axisName, setting.toVariationValue(null))
    }
}

internal fun SkTypeface.cloneWithVariationSettings(
    variationSettings: FontVariation.Settings
): SkTypeface {
    if (variationSettings.settings.isEmpty()) return this
    val variations = variationSettings.toSkiaFontVariationList()
    return makeClone(variations.toTypedArray())
}

/** Key for [GlobalTypefaceCache]: family aliases + intercepted weight + slant ordinal. */
internal data class PlatformTypefaceKey(val aliases: List<String>, val weight: Int, val slant: Int)

/**
 * Process-wide typeface result cache for [FontCache.loadPlatformTypes] of system / generic families
 * only. [LoadedFontFamily] is excluded at the call site (unique registration aliases on Shared must
 * not enter this (aliases, weight, slant) map).
 *
 * Upstream skiko 1.9/1.12 implementation that was dropped during the first 1.12 port of this fork;
 * restored here. It is a different level than the per-[FontCache] `typefacesCache`: this one caches
 * resolved family/alias lookups process-wide (every FontCache instance, resolver rebuilds, extra
 * windows, route re-entry), keyed by (aliases, weight, slant). The per-instance `typefacesCache`
 * caches per-`PlatformFont.cacheKey` loads with 1-minute expire-after-access. Both levels are
 * invalidated together by [TextPlatformFontCache].
 *
 * Bounded LRU ([MAX_CACHE_SIZE]) with access-order promotion; guarded by [lock] so repeated
 * FontCollection lookups / SkTypeface creation are avoided across threads and instances.
 */
internal object GlobalTypefaceCache {
    private const val MAX_CACHE_SIZE = 128

    private val lock = makeSynchronizedObject()
    private val cache = LinkedHashMap<PlatformTypefaceKey, FontLoadResult>(16, 0.75f)

    fun get(aliases: List<String>, weight: Int, slant: Int): FontLoadResult? =
        synchronized(lock) {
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

    /** Current entry count (≤ [MAX_CACHE_SIZE]). For OHOS MEM_OWNED plateau proofs. */
    fun size(): Int = synchronized(lock) { cache.size }

    fun maxSize(): Int = MAX_CACHE_SIZE
}

internal object FontCacheInstances {
    private val lock = makeSynchronizedObject()
    private val caches = ArrayList<WeakReference<FontCache>>()

    fun register(cache: FontCache) =
        synchronized(lock) {
            caches.removeAll { it.get() == null }
            if (caches.none { it.get() === cache }) {
                caches.add(WeakReference(cache))
            }
        }

    fun unregister(cache: FontCache) =
        synchronized(lock) {
            caches.removeAll { ref ->
                val live = ref.get()
                live == null || live === cache
            }
        }

    /**
     * Live [FontCache] count after sweeping cleared weak refs (MEM_OWNED `txt.font_collection`).
     */
    fun liveCount(): Int =
        synchronized(lock) {
            caches.removeAll { it.get() == null }
            caches.size
        }

    /**
     * Sum of Skia [org.jetbrains.skia.paragraph.ParagraphCache.count] across live shells (MEM_OWNED
     * `txt.paragraph_cache`).
     */
    fun sumParagraphCacheEntries(): Int =
        synchronized(lock) {
            caches.removeAll { it.get() == null }
            caches.sumOf { it.get()?.paragraphCacheEntryCount() ?: 0 }
        }

    fun clearAllLoadCaches() =
        synchronized(lock) {
            caches.forEach { it.get()?.clearLoadCacheForLowMemory() }
            caches.removeAll { it.get() == null }
        }

    fun resetAllParagraphCaches() =
        synchronized(lock) {
            caches.forEach { it.get()?.resetParagraphCacheForTrim() }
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
    @Volatile private var onPrivateFontCacheCreated: (() -> Unit)? = null

    fun clearGlobalTypefaceCache() {
        GlobalTypefaceCache.clear()
    }

    fun clearFontLoadCaches() {
        FontCacheInstances.clearAllLoadCaches()
    }

    /** Reset Skia [ParagraphCache] on every live [FontCache] (route dispose / layout trim). */
    fun resetParagraphCaches() {
        FontCacheInstances.resetAllParagraphCaches()
    }

    /**
     * Process-wide live private/Shared [FontCache] shells (WeakRef registry). Used by OHOS
     * MEM_OWNED M2 pull at dispose — count only, no jemalloc byte estimate.
     */
    fun liveFontCacheCount(): Int = FontCacheInstances.liveCount()

    /**
     * Process-wide [GlobalTypefaceCache] entries (cap 128, LRU). Count-only for MEM_OWNED plateau
     * proofs under weight-sweep stress.
     */
    fun globalTypefaceCacheEntryCount(): Int = GlobalTypefaceCache.size()

    fun globalTypefaceCacheMaxSize(): Int = GlobalTypefaceCache.maxSize()

    /**
     * Process-wide Skia ParagraphCache entries across live [FontCache] shells. Count-only; emit at
     * PRE_MEDIATOR (before reset) to see sticky shaped nets, POST shows residual after trim.
     */
    fun liveParagraphCacheEntryCount(): Int = FontCacheInstances.sumParagraphCacheEntries()

    /** Opt-in A/B: pin [FontCache.Shared] to [controllerId]. Not used by default OHOS locals. */
    fun retainSharedForController(controllerId: String) {
        FontCache.retainSharedForController(controllerId)
    }

    /** Opt-in A/B: unpin [FontCache.Shared]. Last holder → hard trim + drop. Idempotent. */
    fun releaseSharedForController(controllerId: String): Boolean =
        FontCache.releaseSharedForController(controllerId)

    /**
     * Hard trim every live [FontCache] plus [GlobalTypefaceCache]. Used when last controller
     * disposes or LowMemory Critical.
     */
    fun hardTrimAllForIdleOrPressure() {
        clearGlobalTypefaceCache()
        clearFontLoadCaches()
        resetParagraphCaches()
        PlatformFontLoadHook.clearTextStyleCaches?.invoke()
    }

    /**
     * Private FontCache reclaim for one controller's [resolver]: unpin global typeface-request
     * entries, trim paragraph/load nets, then [FontCollection.close]. Safe after composition drop.
     */
    fun hardTrimAndCloseFontCacheOf(resolver: Any) {
        val impl = resolver as? FontFamilyResolverImpl ?: return
        val loader = impl.platformFontLoader as? SkiaFontLoader ?: return
        loader.hardTrimAndCloseFontCache()
        PlatformFontLoadHook.clearTextStyleCaches?.invoke()
    }

    /**
     * Hide-path reclaim for one controller's [resolver]: close and forget the current [FontCache]
     * so the resolver lazily rebuilds on next use. The resolver instance is not swapped, so
     * retained resolver references stay valid (no "FontCache is closed" crash during hide).
     */
    fun trimAndResetFontCacheForHideOf(resolver: Any) {
        val impl = resolver as? FontFamilyResolverImpl ?: return
        val loader = impl.platformFontLoader as? SkiaFontLoader ?: return
        loader.trimAndResetFontCacheForHide()
        PlatformFontLoadHook.clearTextStyleCaches?.invoke()
    }

    /**
     * OHOS: listen for the first materialization of a private [FontCache] so glyph prewarm can run
     * only after text actually needs fonts (not on every controller mount).
     */
    fun setOnPrivateFontCacheCreatedListener(listener: (() -> Unit)?) {
        onPrivateFontCacheCreated = listener
    }

    /**
     * Whether [resolver]'s [SkiaFontLoader] has already created a [FontCache]. Does not allocate.
     */
    fun isFontCacheMaterialized(resolver: Any): Boolean {
        val impl = resolver as? FontFamilyResolverImpl ?: return false
        val loader = impl.platformFontLoader as? SkiaFontLoader ?: return false
        return loader.isFontCacheMaterialized
    }

    internal fun notifyPrivateFontCacheCreated() {
        onPrivateFontCacheCreated?.invoke()
    }
}
