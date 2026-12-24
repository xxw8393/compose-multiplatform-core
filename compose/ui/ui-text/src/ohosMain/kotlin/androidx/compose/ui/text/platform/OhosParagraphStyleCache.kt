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

import androidx.compose.ui.text.WeakKeysCache
import androidx.compose.ui.text.font.FontFamilyResolverImpl
import kotlin.native.concurrent.ThreadLocal
import org.jetbrains.skia.paragraph.TextStyle as SkTextStyle

/** OHOS-only policy: font aliases in native styles belong to the resolver's collection. */
internal class OhosFontResolvedStyleCache<K : Any, V : Any> {
    // The final resolver implementation uses reference equality. Neither cached values nor
    // inner caches capture the resolver, so weak keys can expire with their owners.
    private val caches = WeakKeysCache<FontFamilyResolverImpl, WeakKeysCache<K, V>>()

    fun cacheForResolver(resolver: FontFamilyResolverImpl): WeakKeysCache<K, V> =
        caches.getOrPut(resolver) { WeakKeysCache() }

    fun getOrPut(resolver: FontFamilyResolverImpl, style: K, create: (K) -> V): V =
        cacheForResolver(resolver).getOrPut(style, create)

    /** Drops every per-resolver inner cache. See [clearSkTextStylesCache]. */
    fun clearAll() = caches.clear()
}

@ThreadLocal
private val ohosParagraphStyleCaches = OhosFontResolvedStyleCache<Any, SkTextStyle>()

internal fun installOhosParagraphStyleCacheIfNeeded() {
    if (PlatformFontLoadHook.paragraphStyleCacheForResolver != null) return
    // Look up the cache on the thread calling the hook, even when another thread installed it.
    PlatformFontLoadHook.paragraphStyleCacheForResolver = { resolver ->
        ohosParagraphStyleCaches.cacheForResolver(resolver)
    }
    PlatformFontLoadHook.clearTextStyleCaches = {
        // Runs on the owning (render) thread, where both thread-local caches live.
        clearSkTextStylesCache()
        ohosParagraphStyleCaches.clearAll()
    }
}
