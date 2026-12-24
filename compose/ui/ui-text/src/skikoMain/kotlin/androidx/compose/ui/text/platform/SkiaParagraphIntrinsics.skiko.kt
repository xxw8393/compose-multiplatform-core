/*
 * Copyright 2023 The Android Open Source Project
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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.*
import androidx.compose.ui.text.AnnotatedString.Range
import androidx.compose.ui.text.TextLayoutCacheConfig
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.intl.isRtl
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import kotlin.math.ceil

internal data class ParagraphIntrinsicsKey(
    val text: String,
    val style: TextStyle,
    val annotations: List<AnnotatedString.Range<out AnnotatedString.Annotation>>,
    val placeholders: List<AnnotatedString.Range<Placeholder>>,
    val densityDpi: Float,
    val densityFontScale: Float,
    val fontFamilyResolver: FontFamily.Resolver,
)

internal object SkiaParagraphIntrinsicsCache {
    private val lock = makeSynchronizedObject()
    private val cache = LinkedHashMap<ParagraphIntrinsicsKey, SkiaParagraphIntrinsics>(16, 0.75f)

    fun get(key: ParagraphIntrinsicsKey): SkiaParagraphIntrinsics? =
        synchronized(lock) {
            val value = cache.remove(key) ?: return@synchronized null
            if (value.hasStaleResolvedFonts) {
                value.releaseResidualNativeParagraph()
                return@synchronized null
            }
            cache[key] = value
            value
        }

    fun put(key: ParagraphIntrinsicsKey, value: SkiaParagraphIntrinsics) =
        synchronized(lock) {
            if (TextLayoutCacheConfig.intrinsicsMaxEntries <= 0) return@synchronized
            cache.remove(key)
            cache[key] = value
            while (cache.size > TextLayoutCacheConfig.intrinsicsMaxEntries) {
                val iterator = cache.iterator()
                if (!iterator.hasNext()) break
                val (_, evicted) = iterator.next()
                iterator.remove()
                evicted.releaseResidualNativeParagraph()
            }
        }

    fun clear() =
        synchronized(lock) {
            for (intrinsics in cache.values) {
                intrinsics.releaseResidualNativeParagraph()
            }
            cache.clear()
        }

    /** Entry count for MEM_OWNED `txt.intrinsics` (count-only). */
    fun size(): Int = synchronized(lock) { cache.size }
}

public object TextPlatformLayoutCache {
    /**
     * Optional foundation cache trim hook, registered without introducing a ui-text dependency
     * cycle.
     */
    public var onHarmonyLowMemoryTrimExtra: (() -> Unit)? = null

    /**
     * Optional foundation GlobalMultiParagraphCache size probe (same reverse-dep pattern as
     * [onHarmonyLowMemoryTrimExtra]). Null → treat as 0.
     */
    public var onHarmonyMultiParagraphCacheCount: (() -> Int)? = null

    /** SkiaParagraphIntrinsicsCache entry count (process-wide). */
    public fun liveIntrinsicsCacheCount(): Int = SkiaParagraphIntrinsicsCache.size()

    /**
     * Foundation GlobalMultiParagraphCache entries + Skia FontCollection.paragraphCache entries.
     * Both pin shaped Paragraph nets in jemalloc; reported as MEM_OWNED `txt.paragraph_cache`.
     */
    public fun liveParagraphRelatedEntryCount(): Int {
        val mp = onHarmonyMultiParagraphCacheCount?.invoke()?.coerceAtLeast(0) ?: 0
        return mp + TextPlatformFontCache.liveParagraphCacheEntryCount()
    }

    public fun clear() {
        SkiaParagraphIntrinsicsCache.clear()
        onHarmonyLowMemoryTrimExtra?.invoke()
        // Skia FontCollection.ParagraphCache is independent of Compose Intrinsics/MP caches;
        // close()-ing SkParagraph does not shrink it — must reset on trim or jemalloc sticks.
        TextPlatformFontCache.resetParagraphCaches()
    }

    /**
     * Drop Compose text-layout caches that pin SkParagraph nets, without wiping typefaces or
     * scheduling TextSkiaReload.
     *
     * Clears:
     * - foundation GlobalMultiParagraphCache (via [onHarmonyLowMemoryTrimExtra])
     * - [SkiaParagraphIntrinsicsCache] (each entry can keep a residual layouter/Paragraph; MI
     *   MainPage fills this while peers stay alive — skipping it left jemalloc sticky after
     *   `router.back`)
     * - Skia FontCollection.ParagraphCache on live [FontCache]s
     *
     * Used on MultiInstance / controller destroy while home peers stay alive. Home recomputes
     * intrinsics on next layout (same density/fonts → no reshape epoch).
     */
    public fun clearGlobalMultiParagraphCacheOnly() {
        SkiaParagraphIntrinsicsCache.clear()
        onHarmonyLowMemoryTrimExtra?.invoke()
        TextPlatformFontCache.resetParagraphCaches()
    }
}

internal fun createSkiaParagraphIntrinsics(
    text: String,
    style: TextStyle,
    annotations: List<AnnotatedString.Range<out AnnotatedString.Annotation>>,
    placeholders: List<AnnotatedString.Range<Placeholder>>,
    density: Density,
    fontFamilyResolver: FontFamily.Resolver,
): SkiaParagraphIntrinsics {
    val isOhosPlatform = currentPlatform() == Platform.OHOS
    TextLayoutCacheConfig.updateIsOhosPlatform(isOhosPlatform)
    if (!isOhosPlatform) {
        return SkiaParagraphIntrinsics(
            text,
            style,
            annotations,
            placeholders,
            density,
            fontFamilyResolver,
        )
    }
    val key =
        ParagraphIntrinsicsKey(
            text,
            style,
            annotations,
            placeholders,
            density.density,
            density.fontScale,
            fontFamilyResolver,
        )
    SkiaParagraphIntrinsicsCache.get(key)?.let {
        return it
    }
    return SkiaParagraphIntrinsics(
            text,
            style,
            annotations,
            placeholders,
            Density(key.densityDpi, key.densityFontScale),
            fontFamilyResolver,
        )
        .also { SkiaParagraphIntrinsicsCache.put(key, it) }
}

internal class SkiaParagraphIntrinsics(
    val text: String,
    private val style: TextStyle,
    private val annotations: List<AnnotatedString.Range<out AnnotatedString.Annotation>>,
    private val placeholders: List<Range<Placeholder>>,
    private val density: Density,
    private val fontFamilyResolver: FontFamily.Resolver,
) : ParagraphIntrinsics {
    val textDirection = resolveTextDirection(text, style.textDirection, style.localeList)

    // we need to track it reactively to invalidate the UI
    override var hasStaleResolvedFonts: Boolean by mutableStateOf(false)
        private set

    private val layouterLock = makeSynchronizedObject()
    private var layouter: ParagraphLayouter? = newLayouter()

    fun layouter(): ParagraphLayouter {
        synchronized(layouterLock) {
            val layouter = this.layouter ?: newLayouter()
            this.layouter = null
            return layouter
        }
    }

    /**
     * Close any Skia paragraph still owned by the residual [layouter] (before [layouter] was
     * transferred to a [androidx.compose.ui.text.SkiaParagraph]). Used when this intrinsics is
     * evicted from [SkiaParagraphIntrinsicsCache].
     */
    internal fun releaseResidualNativeParagraph() {
        synchronized(layouterLock) { layouter?.releaseCachedParagraph() }
    }

    private fun newLayouter() =
        ParagraphLayouter(
            text = text,
            textDirection = textDirection,
            style = style,
            annotations = annotations,
            placeholders = placeholders,
            density = density,
            fontFamilyResolver = fontFamilyResolver,
            onFontStale = { hasStaleResolvedFonts = true },
        )

    override var minIntrinsicWidth = 0f
        private set

    override var maxIntrinsicWidth = 0f
        private set

    init {
        val para = layouter!!.layoutParagraph(Float.POSITIVE_INFINITY)
        minIntrinsicWidth = ceil(para.minIntrinsicWidth)
        maxIntrinsicWidth = ceil(para.maxIntrinsicWidth)
    }
}

internal fun resolveTextDirection(
    text: String,
    textDirection: TextDirection? = null,
    localeList: LocaleList? = null,
): ResolvedTextDirection {
    return when (textDirection ?: TextDirection.Content) {
        TextDirection.Ltr -> ResolvedTextDirection.Ltr
        TextDirection.Rtl -> ResolvedTextDirection.Rtl
        TextDirection.Content,
        TextDirection.Unspecified ->
            contentBasedTextDirection(text) { localeBasedTextDirection(localeList?.firstOrNull()) }
        TextDirection.ContentOrLtr -> contentBasedTextDirection(text) { ResolvedTextDirection.Ltr }
        TextDirection.ContentOrRtl -> contentBasedTextDirection(text) { ResolvedTextDirection.Rtl }
        else -> error("Invalid TextDirection.")
    }
}

/**
 * Determine the paragraph direction by the first strong directional character. If no strong
 * character is found, fallback() will be called.
 *
 * This is the standard Unicode Bidirectional Algorithm (steps P2 and P3). See
 * https://www.unicode.org/reports/tr9/
 */
private fun contentBasedTextDirection(text: String, fallback: () -> ResolvedTextDirection) =
    when (text.firstStrongDirectionType()) {
        StrongDirectionType.Ltr -> ResolvedTextDirection.Ltr
        StrongDirectionType.Rtl -> ResolvedTextDirection.Rtl
        else -> fallback()
    }

private fun localeBasedTextDirection(locale: Locale?) =
    if ((locale ?: Locale.current).isRtl()) {
        ResolvedTextDirection.Rtl
    } else {
        ResolvedTextDirection.Ltr
    }
