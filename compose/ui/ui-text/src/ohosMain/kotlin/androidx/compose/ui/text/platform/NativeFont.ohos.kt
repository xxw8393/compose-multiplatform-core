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

import androidx.collection.LruCache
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

/**
 * Identity of a cached [SkTypeface]. Every input that can change the resolved typeface is part of
 * the key, so a stale entry can never be served for a different request.
 */
internal data class TypefaceCacheKey(
    val identity: String,
    val weight: Int,
    val width: Int,
    val slant: FontSlant,
    val variationSettings: String,
)

/**
 * L3 typeface cache for [SystemFont] lookups.
 *
 * `FontMgr.legacyMakeTypeface` walks the platform font manager on every call and is the dominant
 * cost of [loadTypeface] for system fonts under heavy text layout. The resolved [SkTypeface] is
 * kept per [TypefaceCacheKey]; capacity is capped at [MAX_CACHE_ENTRIES] via LRU so a font-heavy
 * screen cannot grow it without limit. Overflow evicts the least-recently-used entry only — not a
 * whole-table clear — so hot body fonts stay warm when an extreme page briefly exceeds the budget.
 *
 * **Thread safety:** text layout / measurement can reach [loadTypeface] from more than one thread,
 * so every access is guarded by [lock] — the same `makeSynchronizedObject()` + `synchronized()`
 * pair used by `FontCache` / `GlobalTypefaceCache` in this module.
 *
 * **Invalidation:** [clear] is driven by the OHOS platform clear paths (LowMemory Low/Critical,
 * hide / route full composition refresh, and last-controller dispose `clearTextFull`) through
 * [clearOhosSkiaTypefaceCache], so entries never outlive a font-configuration / memory-pressure
 * reclaim. Peers≥1 dispose must not clear — home still needs warm system typefaces.
 *
 * Evicting a Kotlin reference does not call `releaseFaceRec`; SharedSystemFontMgr / FontConfig may
 * still pin the same [SkTypeface]. Process-wide FaceRec reclaim stays on last-controller /
 * Critical.
 */
@InternalTextApi
internal object SkiaTypefaceCache {
    private const val MAX_CACHE_ENTRIES = 256

    private val lock = makeSynchronizedObject()
    private val cache = LruCache<TypefaceCacheKey, SkTypeface>(MAX_CACHE_ENTRIES)

    fun getOrCreate(key: TypefaceCacheKey, create: () -> SkTypeface): SkTypeface =
        synchronized(lock) {
            val cached = cache.get(key)
            if (cached != null) {
                return@synchronized cached
            }
            val created = create()
            cache.put(key, created)
            created
        }

    fun clear() = synchronized(lock) { cache.evictAll() }

    /** Current entry count (≤ [MAX_CACHE_ENTRIES]). For MEM_OWNED plateau proofs. */
    fun size(): Int = synchronized(lock) { cache.size() }

    fun maxSize(): Int = MAX_CACHE_ENTRIES
}

/**
 * Cross-module clear entry for [SkiaTypefaceCache].
 *
 * The reference 1.12 implementation wires the cache into
 * `TextPlatformFontCache.clearFontLoadCaches()` via
 * `TextPlatformFontCache.onClearPlatformTypefaceCacheExtra`. That hook field does not exist in this
 * repository's `skikoMain` `TextPlatformFontCache` (`PlatformFont.skiko.kt`), and `skikoMain` is
 * out of scope here, so the clear is driven from the OHOS platform hooks in the `ui` module
 * (`SkiaRendererBackendHooksRegistration` + `OhosImageMemoryPolicy.trimOnControllerDisposed` when
 * last-controller `clearTextFull`): LowMemory Low/Critical, hide / route full composition refresh,
 * and peers==0 dispose.
 */
@InternalTextApi
public fun clearOhosSkiaTypefaceCache() {
    SkiaTypefaceCache.clear()
}

/** Process-wide L3 [SkiaTypefaceCache] entry count (cap 256). DIAG / MEM_OWNED only. */
@InternalTextApi public fun ohosSkiaTypefaceCacheSize(): Int = SkiaTypefaceCache.size()

/** L3 capacity (256). */
@InternalTextApi public fun ohosSkiaTypefaceCacheMaxSize(): Int = SkiaTypefaceCache.maxSize()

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
                val style = font.skFontStyle
                val key =
                    TypefaceCacheKey(
                        identity = font.identity,
                        weight = style.weight,
                        width = style.width,
                        slant = style.slant,
                        variationSettings = font.variationSettings.toString(),
                    )
                SkiaTypefaceCache.getOrCreate(key) {
                    val base =
                        FontMgr.default.legacyMakeTypeface(font.identity, style)
                            ?: error("loadTypeface legacyMakeTypeface failed")
                    base.withOhosWghtAxis(font.weight.weight)
                }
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

/**
 * Global configuration for the OHOS Skia font strike cache.
 *
 * When [enableFontGlobalCacheLimit] is true, applies [maxFontGlobalCacheBudgetBytes] (default
 * **1MiB**, below Skia's stock 2MiB `SK_DEFAULT_FONT_CACHE_LIMIT`) to constrain FreeType glyph
 * alpha-mask expansion in Native Heap during high-density text rendering. Default is **opt-in**
 * ([enableFontGlobalCacheLimit] = false): platform hooks must **not** push any ceiling until
 * enabled.
 *
 * Applied by skia platform hooks through `Graphics.fontCacheLimit`
 * (`SkGraphics::SetFontCacheLimit`). Disabling notifies [onBudgetChanged] with `-1`, which means
 * **restore the pre-policy native limit** (not "unlimited" / not write `-1` into Skia — that would
 * become `size_t` SIZE_MAX).
 */
@InternalTextApi
public object OhosFontCacheConfig {
    /** Default budget: 1MiB (stricter than Skia's 2MiB default). */
    public const val DEFAULT_MAX_FONT_GLOBAL_CACHE_BUDGET_BYTES: Long = 1L * 1024L * 1024L

    /**
     * Whether the font strike cache budget limit is enabled. Default **false** (opt-in for
     * applications / benchmarks).
     */
    public var enableFontGlobalCacheLimit: Boolean = false
        set(value) {
            field = value
            onBudgetChanged?.invoke(if (value) maxFontGlobalCacheBudgetBytes else -1L)
        }

    /**
     * Maximum byte budget allocated for the Skia font global strike cache. Default
     * [DEFAULT_MAX_FONT_GLOBAL_CACHE_BUDGET_BYTES] (1MiB). Only pushed to native when
     * [enableFontGlobalCacheLimit] is true.
     */
    public var maxFontGlobalCacheBudgetBytes: Long = DEFAULT_MAX_FONT_GLOBAL_CACHE_BUDGET_BYTES
        set(value) {
            field = value
            if (enableFontGlobalCacheLimit) {
                onBudgetChanged?.invoke(value)
            }
        }

    /**
     * Notified with the budget to apply, or `-1` to restore the captured pre-policy limit. Set by
     * platform hooks; applications normally only toggle [enableFontGlobalCacheLimit].
     */
    public var onBudgetChanged: ((Long) -> Unit)? = null
}
