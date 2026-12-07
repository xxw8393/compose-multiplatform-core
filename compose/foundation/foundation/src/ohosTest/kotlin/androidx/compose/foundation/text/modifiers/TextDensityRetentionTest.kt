/*
 * Copyright 2026 Huawei Device Co., Ltd.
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

package androidx.compose.foundation.text.modifiers

import androidx.compose.foundation.text.ceilToIntPx
import androidx.compose.ui.text.TextLayoutCacheConfig
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.MultiParagraph
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(NativeRuntimeApi::class, ExperimentalNativeApi::class)
class TextDensityRetentionTest {
    private val resolver = createFontFamilyResolver()
    private val style = TextStyle(fontSize = 16.sp)
    private val constraints = Constraints(maxWidth = 300)

    @Test
    fun paragraphDensitySnapshotsAndInvalidatesOnlyWhenValuesChange() {
        val source = ScopeDensity(Any())
        val cache = ParagraphLayoutCache("density", style, resolver)
        try {
            cache.density = source
            assertNotSame(source, cache.density)
            cache.layoutWithConstraints(constraints, LayoutDirection.Ltr)
            val original = assertNotNull(cache.paragraph)

            val snapshot = cache.density
            cache.density = Density(1f, 1f)
            assertSame(snapshot, cache.density)
            cache.density = source
            assertSame(snapshot, cache.density)
            assertSame(original, cache.paragraph)
            assertFalse(cache.layoutWithConstraints(constraints, LayoutDirection.Ltr))

            source.density = 2f
            assertEquals(1f, cache.density!!.density)
            cache.density = source
            assertNull(cache.paragraph)
            assertEquals(2f, cache.density!!.density)
            assertTrue(cache.layoutWithConstraints(constraints, LayoutDirection.Ltr))
            assertMatchesFreshLayout(cache, Density(2f, 1f))
            val densityHeight = cache.layoutSize.height

            source.fontScale = 2f
            assertEquals(1f, cache.density!!.fontScale)
            cache.density = source
            assertNull(cache.paragraph)
            cache.layoutWithConstraints(constraints, LayoutDirection.Ltr)
            assertTrue(cache.layoutSize.height > densityHeight)
            assertMatchesFreshLayout(cache, Density(2f, 2f))

            cache.density = null
            assertNull(cache.density)
            assertNull(cache.paragraph)
            cache.density = Density(1f)
            assertTrue(cache.layoutWithConstraints(constraints, LayoutDirection.Ltr))
        } finally {
            cache.paragraph = null
        }
    }

    private fun assertMatchesFreshLayout(cache: ParagraphLayoutCache, density: Density) {
        val fresh = ParagraphLayoutCache("density", style, createFontFamilyResolver())
        fresh.density = density
        try {
            fresh.layoutWithConstraints(constraints, LayoutDirection.Ltr)
            assertEquals(fresh.layoutSize, cache.layoutSize)
            assertEquals(fresh.paragraph!!.firstBaseline, cache.paragraph!!.firstBaseline)
            assertEquals(fresh.paragraph!!.lastBaseline, cache.paragraph!!.lastBaseline)
        } finally {
            fresh.paragraph = null
        }
    }

    @Test
    fun registryRetainsParagraphCacheWithoutRetainingScopeOwner() {
        val (cacheRef, ownerRef) = populateRegistry()
        try {
            GC.collect()
            GC.collect()
            val cache = assertNotNull(cacheRef.get(), "Registry must still retain the cache")
            assertNull(ownerRef.get(), "Cached Density must not retain its scope owner")
            assertNotNull(cache.ensureParagraph())
        } finally {
            cacheRef.get()?.paragraph = null
        }
    }

    // Keep strong references to the original scope out of the caller's stack during GC.
    private fun populateRegistry(): Pair<WeakReference<ParagraphLayoutCache>, WeakReference<Any>> {
        val owner = Any()
        val cache = ParagraphLayoutCache("registry retention", style, resolver)
        cache.density = ScopeDensity(owner)
        cache.layoutWithConstraints(constraints, LayoutDirection.Ltr)
        return WeakReference(cache) to WeakReference(owner)
    }

    @Test
    fun evictedParagraphRebuildsWithSavedDensity() {
        val source = ScopeDensity(Any())
        val cache = ParagraphLayoutCache("density after eviction", style, resolver)
        val otherCaches = mutableListOf<ParagraphLayoutCache>()
        try {
            cache.density = source
            cache.layoutWithConstraints(constraints, LayoutDirection.Ltr)
            val original = assertNotNull(cache.paragraph)
            val size = cache.layoutSize
            val width = original.width
            val height = original.height
            val firstBaseline = original.firstBaseline
            val lastBaseline = original.lastBaseline

            // The registry retains at most 300 paragraphs. Do not touch the original during eviction.
            repeat(301) { index ->
                val other = ParagraphLayoutCache("eviction $index", style, resolver)
                otherCaches.add(other)
                other.density = Density(1f)
                other.layoutWithConstraints(constraints, LayoutDirection.Ltr)
            }
            assertNull(cache.paragraph, "The real LRU must evict the original paragraph")
            source.density = 2f
            source.fontScale = 3f
            val rebuilt = assertNotNull(cache.ensureParagraph())
            assertNotSame(original, rebuilt)
            assertEquals(size, cache.layoutSize)
            assertEquals(width, rebuilt.width)
            assertEquals(height, rebuilt.height)
            assertEquals(firstBaseline, rebuilt.firstBaseline)
            assertEquals(lastBaseline, rebuilt.lastBaseline)
        } finally {
            cache.paragraph = null
            otherCaches.forEach { it.paragraph = null }
        }
    }

    @Test
    fun globalMultiParagraphCacheRetainsResultWithoutRetainingScopeOwner() {
        withGlobalMultiParagraphCache {
            val (key, ownerRef) = populateMultiParagraphCache()
            GC.collect()
            GC.collect()
            val cached = assertNotNull(GlobalMultiParagraphCache.get(key))
            assertNull(ownerRef.get(), "Cached MultiParagraph must not retain its scope owner")
            val next = MultiParagraphLayoutCache(key.text, style, resolver)
            next.density = Density(1f)
            next.layoutWithConstraints(constraints, LayoutDirection.Ltr)
            assertSame(cached, assertNotNull(next.layoutOrNull).multiParagraph)
        }
    }

    // No local layout cache, scope, or TextLayoutResult survives on the caller's GC stack.
    private fun populateMultiParagraphCache(): Pair<MultiParagraphCacheKey, WeakReference<Any>> {
        val owner = Any()
        val text = AnnotatedString("multi paragraph retention")
        val cache = MultiParagraphLayoutCache(text, style, resolver)
        cache.density = ScopeDensity(owner)
        cache.layoutWithConstraints(constraints, LayoutDirection.Ltr)
        val paragraph = assertNotNull(cache.layoutOrNull).multiParagraph
        val key = MultiParagraphCacheKey(
            text, style, emptyList(), 1f, 1f,
            finalConstraints(constraints, true, TextOverflow.Clip, paragraph.intrinsics.maxIntrinsicWidth),
            Int.MAX_VALUE, TextOverflow.Clip, LayoutDirection.Ltr, resolver,
        )
        assertSame(paragraph, GlobalMultiParagraphCache.get(key))
        // Drop layout-side retain so GlobalMultiParagraphCache is the sole holder (mirrors onDetach).
        cache.releaseHeldLayoutResult()
        return key to WeakReference(owner)
    }

    @Test
    fun intrinsicMeasurementBeforeGlobalLayoutUsesSavedDensity() {
        withGlobalMultiParagraphCache {
            val source = ScopeDensity(Any())
            val text = AnnotatedString("density snapshot before entering the global layout cache")
            val cache = MultiParagraphLayoutCache(text, style, resolver)
            cache.density = source
            val intrinsicWidth = cache.maxIntrinsicWidth(LayoutDirection.Ltr)
            assertNull(cache.layoutOrNull, "Intrinsic measurement must precede full layout")

            cache.layoutWithConstraints(constraints, LayoutDirection.Ltr)
            val after = assertNotNull(cache.layoutOrNull).multiParagraph
            assertEquals(intrinsicWidth, after.intrinsics.maxIntrinsicWidth.ceilToIntPx())
            assertNotSame(source, after.intrinsics.density)
            val key = MultiParagraphCacheKey(
                text, style, emptyList(), 1f, 1f,
                finalConstraints(constraints, true, TextOverflow.Clip, after.intrinsics.maxIntrinsicWidth),
                Int.MAX_VALUE, TextOverflow.Clip, LayoutDirection.Ltr, resolver,
            )
            assertSame(after, GlobalMultiParagraphCache.get(key))
            source.density = 2f
            source.fontScale = 3f
            assertEquals(1f, after.intrinsics.density.density)
            assertEquals(1f, after.intrinsics.density.fontScale)
        }
    }

    @Test
    fun intrinsicFirstLayoutReleasesScopeWithGlobalCacheEnabledOrDisabled() {
        val previousCapacity = TextLayoutCacheConfig.multiParagraphMaxEntries
        val previousEnabled = TextLayoutCacheConfig.multiParagraphCacheEnabled
        try {
            TextLayoutCacheConfig.multiParagraphMaxEntries = 4
            for (enabled in listOf(true, false)) {
                GlobalMultiParagraphCache.clear()
                TextLayoutCacheConfig.multiParagraphCacheEnabled = enabled
                val text = AnnotatedString("intrinsic-first cache-independent density")
                val (paragraph, ownerRef) = createIntrinsicFirstParagraph(text)
                GC.collect()
                GC.collect()
                assertNull(ownerRef.get(), "Intrinsics must release owner with global cache=$enabled")
                assertEquals(1f, paragraph.intrinsics.density.density)
                assertEquals(1f, paragraph.intrinsics.density.fontScale)

                val next = MultiParagraphLayoutCache(text, style, resolver)
                next.density = Density(1f)
                next.layoutWithConstraints(constraints, LayoutDirection.Ltr)
                val nextParagraph = assertNotNull(next.layoutOrNull).multiParagraph
                if (enabled) {
                    assertSame(paragraph, nextParagraph)
                } else {
                    assertNotSame(paragraph, nextParagraph)
                }
            }
        } finally {
            GlobalMultiParagraphCache.clear()
            TextLayoutCacheConfig.multiParagraphMaxEntries = previousCapacity
            TextLayoutCacheConfig.multiParagraphCacheEnabled = previousEnabled
        }
    }

    private fun createIntrinsicFirstParagraph(text: AnnotatedString): Pair<MultiParagraph, WeakReference<Any>> {
        val owner = Any()
        val source = ScopeDensity(owner)
        val cache = MultiParagraphLayoutCache(text, style, resolver)
        cache.density = source
        assertTrue(cache.maxIntrinsicWidth(LayoutDirection.Ltr) > 0)
        assertNull(cache.layoutOrNull)
        cache.layoutWithConstraints(constraints, LayoutDirection.Ltr)
        val paragraph = assertNotNull(cache.layoutOrNull).multiParagraph
        source.density = 2f
        source.fontScale = 3f
        cache.releaseHeldLayoutResult()
        return paragraph to WeakReference(owner)
    }

    private inline fun withGlobalMultiParagraphCache(block: () -> Unit) {
        val previousCapacity = TextLayoutCacheConfig.multiParagraphMaxEntries
        val previousEnabled = TextLayoutCacheConfig.multiParagraphCacheEnabled
        GlobalMultiParagraphCache.clear()
        try {
            TextLayoutCacheConfig.multiParagraphCacheEnabled = true
            TextLayoutCacheConfig.multiParagraphMaxEntries = 4
            block()
        } finally {
            GlobalMultiParagraphCache.clear()
            TextLayoutCacheConfig.multiParagraphMaxEntries = previousCapacity
            TextLayoutCacheConfig.multiParagraphCacheEnabled = previousEnabled
        }
    }

    private class ScopeDensity(
        @Suppress("unused") val owner: Any,
        override var density: Float = 1f,
        override var fontScale: Float = 1f,
    ) : Density
}
