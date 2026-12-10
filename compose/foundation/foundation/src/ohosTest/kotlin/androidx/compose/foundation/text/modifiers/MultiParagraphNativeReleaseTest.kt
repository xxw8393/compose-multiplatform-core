/*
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

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutCacheConfig
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.releaseNativeResources
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Verifies MultiParagraph native retain/release wiring: cache clear must not close while layout
 * still retains; dropping the last holder closes on the caller thread (via releaseNativeResources).
 */
class MultiParagraphNativeReleaseTest {
    private val resolver = createFontFamilyResolver()
    private val style = TextStyle(fontSize = 16.sp)
    private val constraints = Constraints(maxWidth = 300)

    @Test
    fun cacheClearKeepsNativeAliveWhileLayoutRetains() {
        withGlobalMultiParagraphCache {
            val cache = MultiParagraphLayoutCache(AnnotatedString("retain-while-layout"), style, resolver)
            cache.density = Density(1f)
            assertTrue(cache.layoutWithConstraints(constraints, LayoutDirection.Ltr))
            val mp = assertNotNull(cache.layoutOrNull).multiParagraph
            GlobalMultiParagraphCache.clear()
            // Layout still retains — metrics must remain usable (SkParagraph not closed).
            assertTrue(mp.getBoundingBox(0).width > 0f)
            assertTrue(mp.lineCount >= 1)
            cache.releaseHeldLayoutResult()
        }
    }

    @Test
    fun lastHolderReleaseClosesWithoutThrowing() {
        withGlobalMultiParagraphCache {
            val cache = MultiParagraphLayoutCache(AnnotatedString("close-on-last-release"), style, resolver)
            cache.density = Density(1f)
            assertTrue(cache.layoutWithConstraints(constraints, LayoutDirection.Ltr))
            val mp = assertNotNull(cache.layoutOrNull).multiParagraph
            GlobalMultiParagraphCache.clear()
            cache.releaseHeldLayoutResult()
            // Idempotent: already closed by last releaseRetained.
            mp.releaseNativeResources()
            // Closed SkParagraph must not UAF on metrics (safe defaults).
            assertEquals(Rect.Zero, mp.getBoundingBox(0))
            assertTrue(mp.lineCount >= 1)
            assertEquals(0, mp.getOffsetForPosition(androidx.compose.ui.geometry.Offset.Zero))
        }
    }

    @Test
    fun ensureTextLayoutResultRebuildsAfterReleaseHeld() {
        withGlobalMultiParagraphCache {
            val cache = MultiParagraphLayoutCache(AnnotatedString("ensure-after-clear"), style, resolver)
            cache.density = Density(1f)
            assertTrue(cache.layoutWithConstraints(constraints, LayoutDirection.Ltr))
            cache.releaseHeldLayoutResult()
            assertEquals(null, cache.layoutOrNull)
            val rebuilt =
                assertNotNull(
                    cache.ensureTextLayoutResult(
                        constraints = constraints,
                        layoutDirection = LayoutDirection.Ltr,
                    )
                )
            assertTrue(rebuilt.multiParagraph.height > 0f)
            assertTrue(rebuilt.layoutInput.text.text.isNotEmpty())
        }
    }

    @Test
    fun releaseRetainedWithoutRetainThrows() {
        withGlobalMultiParagraphCache {
            val cache = MultiParagraphLayoutCache(AnnotatedString("no-retain"), style, resolver)
            cache.density = Density(1f)
            // Disable global cache inserts so layoutText returns an unretained MultiParagraph
            // that is only retained once layoutCache is assigned.
            TextLayoutCacheConfig.multiParagraphCacheEnabled = false
            assertTrue(cache.layoutWithConstraints(constraints, LayoutDirection.Ltr))
            val mp = assertNotNull(cache.layoutOrNull).multiParagraph
            cache.releaseHeldLayoutResult()
            assertFailsWith<IllegalStateException> {
                mp.releaseRetainedNativeResources()
            }
        }
    }

    @Test
    fun lruEvictDoesNotCloseSharedLayoutHolder() {
        withGlobalMultiParagraphCache {
            TextLayoutCacheConfig.multiParagraphMaxEntries = 1
            val first = MultiParagraphLayoutCache(AnnotatedString("first-lru"), style, resolver)
            first.density = Density(1f)
            assertTrue(first.layoutWithConstraints(constraints, LayoutDirection.Ltr))
            val firstMp = assertNotNull(first.layoutOrNull).multiParagraph

            val second = MultiParagraphLayoutCache(AnnotatedString("second-lru"), style, resolver)
            second.density = Density(1f)
            assertTrue(second.layoutWithConstraints(constraints, LayoutDirection.Ltr))

            // firstMp was LRU-evicted from the global cache but is still layout-retained.
            assertTrue(firstMp.getBoundingBox(0).width > 0f)
            assertTrue(firstMp.lineCount >= 1)

            first.releaseHeldLayoutResult()
            second.releaseHeldLayoutResult()
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    private inline fun withGlobalMultiParagraphCache(block: () -> Unit) {
        val previousCapacity = TextLayoutCacheConfig.multiParagraphMaxEntries
        val previousEnabled = TextLayoutCacheConfig.multiParagraphCacheEnabled
        val previousBtm = ComposeFoundationFlags.isBtmTextPreparationEnabled
        GlobalMultiParagraphCache.clear()
        try {
            ComposeFoundationFlags.isBtmTextPreparationEnabled = false
            TextLayoutCacheConfig.multiParagraphCacheEnabled = true
            TextLayoutCacheConfig.multiParagraphMaxEntries = 4
            block()
        } finally {
            GlobalMultiParagraphCache.clear()
            TextLayoutCacheConfig.multiParagraphMaxEntries = previousCapacity
            TextLayoutCacheConfig.multiParagraphCacheEnabled = previousEnabled
            ComposeFoundationFlags.isBtmTextPreparationEnabled = previousBtm
        }
    }
}
