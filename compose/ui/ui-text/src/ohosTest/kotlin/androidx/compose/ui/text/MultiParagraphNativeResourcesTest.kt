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

package androidx.compose.ui.text

import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MultiParagraphNativeResourcesTest {
    private val density = Density(1f, 1f)
    private val resolver = createFontFamilyResolver()

    @Test
    fun retainReleaseClosesOnlyAtZero() {
        val mp = multiParagraph("refcount-close-at-zero")
        mp.retainNativeResources()
        mp.retainNativeResources()
        mp.releaseRetainedNativeResources()
        // Still retained once — metrics usable.
        assertTrue(mp.height > 0f)
        mp.releaseRetainedNativeResources()
        // Closed; idempotent leaf close must not throw.
        mp.releaseNativeResources()
    }

    @Test
    fun ephemeralReleaseWhenNeverRetained() {
        val mp = multiParagraph("ephemeral-unretained")
        mp.releaseEphemeralNativeResourcesIfUnretained()
        mp.releaseNativeResources()
    }

    @Test
    fun releaseRetainedWithoutRetainThrows() {
        val mp = multiParagraph("release-without-retain")
        assertFailsWith<IllegalStateException> {
            mp.releaseRetainedNativeResources()
        }
    }

    @Test
    fun paragraphReleaseNativeResourcesIsCallable() {
        val mp = multiParagraph("paragraph-leaf")
        val paragraph = mp.paragraphInfoList.first().paragraph
        paragraph.releaseNativeResources()
        // MultiParagraph-level close remains safe after child close.
        mp.releaseNativeResources()
    }

    private fun multiParagraph(text: String): MultiParagraph {
        return MultiParagraph(
            annotatedString = AnnotatedString(text),
            style = TextStyle(fontSize = 16.sp),
            constraints = Constraints(maxWidth = 400),
            density = density,
            fontFamilyResolver = resolver,
        )
    }
}
