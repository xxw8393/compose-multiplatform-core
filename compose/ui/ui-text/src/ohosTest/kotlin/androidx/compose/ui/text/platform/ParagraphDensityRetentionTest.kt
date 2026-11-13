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

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.TextLayoutCacheConfig
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(NativeRuntimeApi::class, ExperimentalNativeApi::class)
class ParagraphDensityRetentionTest {
    private val resolver = createFontFamilyResolver()
    private val style = TextStyle(fontSize = 16.sp)

    @Test
    fun cacheMissSnapshotsDensityForLayouterRecreation() {
        withIntrinsicsCache {
            val source = ScopeDensity(Any())
            val intrinsics = createSkiaParagraphIntrinsics(
                "density snapshot", style, emptyList(), emptyList(), source, resolver,
            )
            val original = intrinsics.layouter().layoutParagraph(80f)
            val width = original.maxIntrinsicWidth
            val height = original.height
            val baseline = original.alphabeticBaseline
            source.density = 2f
            source.fontScale = 3f
            // Taking the first layouter forces this call to rebuild it from the saved Density.
            val rebuilt = intrinsics.layouter().layoutParagraph(80f)
            assertNotSame(original, rebuilt)
            assertEquals(width, rebuilt.maxIntrinsicWidth)
            assertEquals(height, rebuilt.height)
            assertEquals(baseline, rebuilt.alphabeticBaseline)
            assertTrue(width > 0f)
        }
    }

    @Test
    fun intrinsicsCacheReusesValuesWithoutRetainingScopeOwner() {
        withIntrinsicsCache {
            val (key, ownerRef) = populateIntrinsicsCache()
            GC.collect()
            GC.collect()
            val cached = assertNotNull(SkiaParagraphIntrinsicsCache.get(key))
            assertNull(ownerRef.get(), "Intrinsics cache must not retain its scope owner")
            assertSame(cached, createSkiaParagraphIntrinsics(
                key.text, style, emptyList(), emptyList(), ScopeDensity(Any()), resolver,
            ))
            assertTrue(cached.maxIntrinsicWidth > 0f)
        }
    }

    private fun populateIntrinsicsCache(): Pair<ParagraphIntrinsicsKey, WeakReference<Any>> {
        val owner = Any()
        val text = "intrinsics cache retention"
        createSkiaParagraphIntrinsics(text, style, emptyList(), emptyList(), ScopeDensity(owner), resolver)
        val key = ParagraphIntrinsicsKey(text, style, emptyList(), emptyList(), 1f, 1f, resolver)
        return key to WeakReference(owner)
    }

    @Test
    fun cachedIntrinsicsAndTransferredLayouterDoNotRetainScopeOwner() {
        withIntrinsicsCache {
            val (intrinsics, layouter, ownerRef) = createCachedIntrinsics()
            GC.collect()
            GC.collect()
            assertNull(ownerRef.get(), "Cached intrinsics and transferred layouter must release owner")
            val original = layouter.layoutParagraph(300f)
            assertTrue(original.maxIntrinsicWidth > 0f)
            val rebuilt = intrinsics.layouter().layoutParagraph(300f)
            assertEquals(original.maxIntrinsicWidth, rebuilt.maxIntrinsicWidth)
            assertEquals(original.height, rebuilt.height)
            assertEquals(original.alphabeticBaseline, rebuilt.alphabeticBaseline)
        }
    }

    private fun createCachedIntrinsics(): Triple<SkiaParagraphIntrinsics, ParagraphLayouter, WeakReference<Any>> {
        val owner = Any()
        val intrinsics = createSkiaParagraphIntrinsics(
            "cached paragraph retention", style, emptyList(), emptyList(), ScopeDensity(owner), resolver,
        )
        return Triple(intrinsics, intrinsics.layouter(), WeakReference(owner))
    }

    private inline fun withIntrinsicsCache(block: () -> Unit) {
        val previousCapacity = TextLayoutCacheConfig.intrinsicsMaxEntries
        SkiaParagraphIntrinsicsCache.clear()
        try {
            TextLayoutCacheConfig.intrinsicsMaxEntries = 4
            block()
        } finally {
            SkiaParagraphIntrinsicsCache.clear()
            TextLayoutCacheConfig.intrinsicsMaxEntries = previousCapacity
        }
    }

    private class ScopeDensity(
        @Suppress("unused") val owner: Any,
        override var density: Float = 1f,
        override var fontScale: Float = 1f,
    ) : Density
}
