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

import androidx.compose.ui.text.font.FontLoadingStrategy.Companion.Async
import androidx.compose.ui.text.font.FontLoadingStrategy.Companion.Blocking
import androidx.compose.ui.text.font.FontLoadingStrategy.Companion.OptionalLocal
import androidx.compose.ui.text.platform.FontCache
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.text.platform.PlatformFont
import androidx.compose.ui.text.platform.fontCacheForNewResolver
import androidx.compose.ui.text.platform.makeSynchronizedObject
import androidx.compose.ui.text.platform.synchronized
import org.jetbrains.skia.paragraph.FontCollection

internal class SkiaFontLoader(fontCacheProvider: () -> FontCache) : PlatformFontLoader {

    /**
     * Eager [FontCache] constructor (tests / Shared A/B / bridging). Production
     * [createFontFamilyResolver] prefers the provider-lambda primary constructor so text-free
     * controllers can skip [FontCollection] allocation.
     */
    constructor(
        fontCache: FontCache = fontCacheForNewResolver()
    ) : this(fontCacheProvider = { fontCache }) {
        // Secondary body runs after primary init — mark as already materialized so dispose close
        // does not skip an eagerly created cache.
        fontCacheOrNull = fontCache
    }

    private val provider = fontCacheProvider
    private val initLock = makeSynchronizedObject()
    private var fontCacheOrNull: FontCache? = null

    private val fontCache: FontCache
        get() {
            fontCacheOrNull?.let {
                if (!it.closed) {
                    return it
                }
            }
            return synchronized(initLock) {
                fontCacheOrNull?.takeIf { !it.closed } ?: provider().also { fontCacheOrNull = it }
            }
        }

    val fontCollection: FontCollection
        get() = fontCache.fonts

    override fun loadBlocking(font: Font): FontLoadResult? {
        if (font !is PlatformFont) {
            if (font.loadingStrategy != OptionalLocal) {
                throw IllegalArgumentException("Unsupported font type: $font")
            }
            return null
        }

        return when (font.loadingStrategy) {
            Blocking -> fontCache.load(font)
            OptionalLocal -> kotlin.runCatching { fontCache.load(font) }.getOrNull()
            Async -> throw UnsupportedOperationException("Unsupported Async font load path")
            else -> throw IllegalArgumentException("Unknown loading type ${font.loadingStrategy}")
        }
    }

    internal fun loadPlatformTypes(
        fontFamily: FontFamily,
        fontWeight: FontWeight = FontWeight.Normal,
        fontStyle: FontStyle = FontStyle.Normal,
    ): FontLoadResult = fontCache.loadPlatformTypes(fontFamily, fontWeight, fontStyle)

    override suspend fun awaitLoad(font: Font): FontLoadResult? {
        // TODO: This should actually do async loading, but for now desktop only supports local
        //  fonts which are allowed to block during loading.

        // When desktop is extended to allow async font resource declarations, this needs updated.
        return loadBlocking(font)
    }

    override val cacheKey: Any
        get() = fontCache

    /** True when a [FontCache] has already been created for this loader (not merely armed). */
    internal val isFontCacheMaterialized: Boolean
        get() = synchronized(initLock) { fontCacheOrNull != null }

    /**
     * Unpin [GlobalTypefaceRequestCache] entries for this loader, trim paragraph/load nets, close
     * the private [FontCollection]. Call after composition is disposed.
     *
     * No-op when [FontCache] was never materialized (deferred provider / unused loader).
     */
    internal fun hardTrimAndCloseFontCache() {
        val cache = synchronized(initLock) { fontCacheOrNull } ?: return
        GlobalTypefaceRequestCache.removeByResourceLoaderCacheKey(cache)
        cache.hardTrimAndCloseForDispose()
    }

    /**
     * Hide-path FontCache reclaim: close the current cache (if any) and clear the reference so the
     * next resolve lazily rebuilds a fresh [FontCache]. Unlike [hardTrimAndCloseFontCache], this is
     * safe while the composition is still alive — the resolver instance is never swapped, so any
     * retained reference still points here and simply re-materializes on demand.
     */
    internal fun trimAndResetFontCacheForHide() {
        val cache = synchronized(initLock) {
            val old = fontCacheOrNull
            fontCacheOrNull = null
            old
        } ?: return
        GlobalTypefaceRequestCache.removeByResourceLoaderCacheKey(cache)
        cache.hardTrimAndCloseForDispose()
    }
}
