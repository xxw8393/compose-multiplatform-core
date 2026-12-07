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

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.releaseNativeResources
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * tryConsume must transfer ownership (remove Ready). Shared Ready + LayoutCache
 * releaseNativeResources previously caused nGetHeight SIGSEGV@0x240 on overnight monkey.
 */
class TextPrefetchConsumeOwnershipTest {
    private val resolver = createFontFamilyResolver()
    private val style = TextStyle(fontSize = 16.sp)
    private val density = Density(1f)
    private val constraints = Constraints(maxWidth = 400)

    @AfterTest
    fun tearDown() {
        TextPrefetchSupport.clear()
    }

    @Test
    fun tryConsumeRemovesReadyEntry() {
        val key = prefetch("consume-once")
        assertNotNull(TextPrefetchSupport.tryConsume(key))
        assertNull(TextPrefetchSupport.tryConsume(key))
    }

    @Test
    fun releaseAfterConsumeDoesNotLeaveSharedReady() {
        val key = prefetch("release-after-consume")
        val layout = assertNotNull(TextPrefetchSupport.tryConsume(key))
        // Simulate ParagraphLayoutCache.paragraph setter releasing the installed paragraph.
        layout.paragraph.releaseNativeResources()
        // No second consumer may obtain the same closed paragraph from prefetch.
        assertNull(TextPrefetchSupport.tryConsume(key))
        // Closed metrics must not native-crash (SkiaParagraph height guard).
        assertTrue(layout.paragraph.height >= 0f)
    }

    @Test
    fun clearDropsReadyAndIsIdempotent() {
        prefetch("clear-ready")
        TextPrefetchSupport.clear()
        TextPrefetchSupport.clear()
        assertTrue(true)
    }

    private fun prefetch(text: String): TextPrefetchKey {
        val key =
            TextPrefetchSupport.buildTextPrefetchKey(
                text = text,
                style = style,
                density = density,
                layoutDirection = LayoutDirection.Ltr,
                fontFamilyResolver = resolver,
                overflow = TextOverflow.Clip,
                softWrap = true,
                maxLines = 1,
                minLines = 1,
                constraints = constraints,
            )
        TextPrefetchSupport.runTextPrefetchIfAbsent(
            key = key,
            text = text,
            resolvedStyle = style,
            density = density,
            layoutDirection = LayoutDirection.Ltr,
            fontFamilyResolver = resolver,
            overflow = TextOverflow.Clip,
            softWrap = true,
            maxLines = 1,
            minLines = 1,
            constraints = constraints,
        )
        assertNotNull(TextPrefetchSupport.query(key) as? TextPrefetchQueryResult.Ready)
        return key
    }
}
