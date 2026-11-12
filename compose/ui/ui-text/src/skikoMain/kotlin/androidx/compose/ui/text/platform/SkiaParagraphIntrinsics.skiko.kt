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
import androidx.compose.ui.text.platform.makeSynchronizedObject
import androidx.compose.ui.text.platform.synchronized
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

    fun get(key: ParagraphIntrinsicsKey): SkiaParagraphIntrinsics? = synchronized(lock) {
        val value = cache.remove(key) ?: return@synchronized null
        cache[key] = value
        value
    }

    fun put(key: ParagraphIntrinsicsKey, value: SkiaParagraphIntrinsics) = synchronized(lock) {
        if (TextLayoutCacheConfig.intrinsicsMaxEntries <= 0) return@synchronized
        cache.remove(key)
        cache[key] = value
        while (cache.size > TextLayoutCacheConfig.intrinsicsMaxEntries) {
            val iterator = cache.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
    }

    fun clear() = synchronized(lock) {
        cache.clear()
    }
}

public object TextPlatformLayoutCache {
    /** Optional foundation cache trim hook, registered without introducing a ui-text dependency cycle. */
    public var onHarmonyLowMemoryTrimExtra: (() -> Unit)? = null

    public fun clear() {
        SkiaParagraphIntrinsicsCache.clear()
        onHarmonyLowMemoryTrimExtra?.invoke()
    }

    /**
     * Drop foundation [GlobalMultiParagraphCache] entries only (via [onHarmonyLowMemoryTrimExtra]).
     *
     * Used on MultiInstance / controller destroy while home peers stay alive: avoids
     * [SkiaParagraphIntrinsicsCache] wipe + TextSkiaReload that reshapes visible peers, but still
     * releases held MultiParagraph / Skia paragraph nets that dominate MI Heap Alloc growth.
     */
    public fun clearGlobalMultiParagraphCacheOnly() {
        onHarmonyLowMemoryTrimExtra?.invoke()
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
    SkiaParagraphIntrinsicsCache.get(key)?.let { return it }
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
    private val fontFamilyResolver: FontFamily.Resolver
) : ParagraphIntrinsics {
    val textDirection = resolveTextDirection(text, style.textDirection, style.localeList)

    //we need to track it reactively to invalidate the UI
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

    private fun newLayouter() = ParagraphLayouter(
        text = text,
        textDirection = textDirection,
        style = style,
        annotations = annotations,
        placeholders = placeholders,
        density = density,
        fontFamilyResolver = fontFamilyResolver,
        onFontStale = { hasStaleResolvedFonts = true }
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
    localeList: LocaleList? = null
): ResolvedTextDirection {
    return when (textDirection ?: TextDirection.Content) {
        TextDirection.Ltr -> ResolvedTextDirection.Ltr
        TextDirection.Rtl -> ResolvedTextDirection.Rtl
        TextDirection.Content, TextDirection.Unspecified -> contentBasedTextDirection(text) { localeBasedTextDirection(localeList?.firstOrNull()) }
        TextDirection.ContentOrLtr -> contentBasedTextDirection(text) { ResolvedTextDirection.Ltr }
        TextDirection.ContentOrRtl -> contentBasedTextDirection(text) { ResolvedTextDirection.Rtl }
        else -> error("Invalid TextDirection.")
    }
}

/**
 * Determine the paragraph direction by the first strong directional character. If no strong
 * character is found, fallback() will be called.
 *
 * This is the standard Unicode Bidirectional Algorithm (steps P2 and P3).
 * See https://www.unicode.org/reports/tr9/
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
