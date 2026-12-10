@file:JvmName("FontFamilyResolver_sikioKt")

/*
 * Copyright 2022 The Android Open Source Project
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

package androidx.compose.ui.text.font

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.platform.FontCache
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.text.platform.fontCacheForNewResolver
import kotlin.coroutines.CoroutineContext
import kotlin.jvm.JvmName
import org.jetbrains.skia.Typeface

/**
 * Create a new fontFamilyResolver for use outside of composition context
 *
 * Example usages:
 * - Before starting compose to preload fonts
 * - Creating Paragraph objects on background thread
 *
 * Usages inside of Composition should use LocalFontFamilyResolver.current
 *
 * Default resolvers use a **private** [androidx.compose.ui.text.platform.FontCache] per call
 * ([androidx.compose.ui.text.platform.fontCacheForNewResolver]). OHOS controllers create once and
 * close on dispose; [FontCache.Shared] is opt-in for A/B only.
 */
fun createFontFamilyResolver(): FontFamily.Resolver {
    // Defer FontCache until first resolve / cacheKey read so text-free controllers can dispose
    // without materializing FontCollection (SkiaFontLoader.hardTrimAndCloseFontCache no-ops).
    return FontFamilyResolverImpl(
        SkiaFontLoader { fontCacheForNewResolver() },
        createPlatformResolveInterceptor(),
    )
}

/**
 * Create a new fontFamilyResolver for use outside of composition context with a coroutine context.
 *
 * Example usages:
 * - Before starting compose to preload fonts
 * - Creating Paragraph objects on background thread
 * - Configuring LocalFontFamilyResolver with a different CoroutineScope
 *
 * Usages inside of Composition should use LocalFontFamilyResolver.current
 *
 * Any [kotlinx.coroutines.CoroutineExceptionHandler] provided will be called with exceptions
 * related to fallback font loading. These exceptions are not fatal, and indicate that font fallback
 * continued to the next font load.
 *
 * If no [kotlinx.coroutines.CoroutineExceptionHandler] is provided, a default implementation will
 * be added that ignores all exceptions.
 *
 * @param coroutineContext context to launch async requests in during resolution.
 */
@ExperimentalTextApi
fun createFontFamilyResolver(coroutineContext: CoroutineContext): FontFamily.Resolver {
    return FontFamilyResolverImpl(
        SkiaFontLoader { fontCacheForNewResolver() },
        createPlatformResolveInterceptor(),
        GlobalTypefaceRequestCache,
        FontListFontFamilyTypefaceAdapter(GlobalAsyncTypefaceCache, coroutineContext),
    )
}

/** For bridging between FontLoader and FontFamily.ResourceLoader. Can remove with FontLoader. */
internal fun createFontFamilyResolver(fontCache: FontCache): FontFamily.Resolver {
    return FontFamilyResolverImpl(SkiaFontLoader(fontCache), createPlatformResolveInterceptor())
}

internal expect fun createPlatformResolveInterceptor(): PlatformResolveInterceptor

/**
 * Preloads the character→glyph mapping of [text] for [fontFamily] so that the first layout pass
 * rendering [text] doesn't block on the per-typeface glyph cache lock.
 *
 * On skiko the first lookup of a character enters `SkTypeface_FreeType`'s exclusive section, which
 * creates the FreeType face through the platform font manager. Concurrent layouts (for example a
 * second Compose instance) then wait on the cache's semaphore and can trip `THREAD_BLOCK_6S`.
 * Warming the cache here keeps later layouts on the shared fast path.
 *
 * Call this from a background dispatcher before composing the screen that renders [text]; the cost
 * is one native glyph lookup per character and it is not safe to rely on it as a rendering
 * optimization once the first frame has already been drawn.
 *
 * @param fontFamily family to warm up; every weight/style reachable in it is covered
 * @param text characters to materialize
 */
fun FontFamily.Resolver.preloadGlyphs(fontFamily: FontFamily, text: String) {
    (this as? FontFamilyResolverImpl)?.prewarmGlyphs(fontFamily, text)
}

internal actual fun prewarmTypefaceGlyphs(typeface: Any, text: String) {
    // FontFamily.Resolver values are platform FontLoadResult (see ParagraphBuilder);
    // a few implementations return Typeface directly. Accept both.
    val skTypeface =
        when (typeface) {
            is Typeface -> typeface
            is FontLoadResult -> typeface.typeface ?: return
            else -> return
        }
    skTypeface.getStringGlyphs(text)
}
