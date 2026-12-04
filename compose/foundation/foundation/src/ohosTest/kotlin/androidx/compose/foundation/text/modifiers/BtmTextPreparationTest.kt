/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class BtmTextPreparationTest {
    @Test
    fun multilinePlainResultUsesRealWidthAndPreservesLineBreaks() = runBlocking {
        val text = "回复：这是一段需要换行的评论。\nNext line with emoji ☀"
        val style = TextStyle.Default
        val density = Density(2f, 1f)
        val resolver = createFontFamilyResolver()
        val dir = LayoutDirection.Ltr
        val session =
            RichTextPreparationSession(OwnerToken.next(), 2, TextPreparationSubmissionBudget { 0L })
        val key = btmPlainKey(text, style, density, dir, resolver, TextOverflow.Clip, true, 8, 1)
        fun cache() =
            ParagraphLayoutCache(text, style, resolver, maxLines = 8).also { it.density = density }
        try {
            session.beginCompositionPass(1_000_000)
            assertTrue(
                session.submitBtmPlain(key) {
                    createPrefetchedParagraphLayout(
                        key.layout,
                        text,
                        key.resolvedStyle,
                        density,
                        dir,
                        resolver,
                        TextOverflow.Clip,
                        true,
                        8,
                        1,
                        Constraints(),
                        btmPreparation = true,
                    )
                }
            )
            session.endCompositionPass()
            withTimeout(5000) { while (!session.areBtmDemandsReady()) delay(1) }
            val natural = checkNotNull(TextPreparationCoordinator.tryConsume(key)).paragraph
            val wide = cache()
            val w = natural.width.ceilToIntPx()
            wide.layoutWithConstraints(Constraints.fixedWidth(w), dir)
            assertSame(natural, wide.paragraph)
            val limited = Constraints.fixedWidth((w / 2).coerceAtLeast(1))
            val narrow = cache()
            narrow.layoutWithConstraints(limited, dir)
            val actual = checkNotNull(narrow.paragraph)
            assertNotSame(natural, actual)
            val reference = cache().layoutText(limited, dir)
            assertEquals(reference.lineCount, actual.lineCount)
            assertEquals(reference.height, actual.height)
            for (line in 0 until actual.lineCount) {
                assertEquals(reference.getLineEnd(line), actual.getLineEnd(line))
            }
        } finally {
            session.release()
        }
    }

    @Test
    fun richResultSurvivesChildExitAndOldInvalidationCannotRemoveReplacement() = runBlocking {
        val text = AnnotatedString("评论区\n带有换行的回复")
        val density = Density(2f, 1f)
        val direction = LayoutDirection.Ltr
        val resolver = createFontFamilyResolver()
        val key =
            buildRichTextPreparationKey(text, TextStyle.Default, density, direction, resolver, true)
        val session =
            RichTextPreparationSession(OwnerToken.next(), 1, TextPreparationSubmissionBudget { 0L })
        try {
            session.beginCompositionPass(0)
            withRichTextPreparationSession(session) { assertFalse(session.submitBtmRich(key)) }
            session.endCompositionPass()
            assertFalse(session.areBtmDemandsReady())
            session.retryBtmDemands(1_000_000)
            withTimeout(5000) { while (!session.areBtmDemandsReady()) delay(1) }
            val original = checkNotNull(TextPreparationCoordinator.tryConsumeRichText(key))
            TextPreparationCoordinator.invalidateRichTextKey(key, original)
            session.retryBtmDemands(1_000_000)
            withTimeout(5000) { while (!session.areBtmDemandsReady()) delay(1) }
            val replacement = checkNotNull(TextPreparationCoordinator.tryConsumeRichText(key))
            assertNotSame(original, replacement)
            TextPreparationCoordinator.invalidateRichTextKey(key, original)
            val cache = MultiParagraphLayoutCache(text, TextStyle.Default, resolver)
            cache.density = density
            assertTrue(cache.layoutWithConstraints(Constraints(maxWidth = 200), direction))
            assertSame(replacement, cache.textLayoutResult.multiParagraph.intrinsics)
        } finally {
            session.release()
        }
    }

    @Test
    fun candidateParagraphRequiresCompatibleWidthAndHeight() {
        val target = Constraints(maxWidth = 320, maxHeight = 48)
        assertTrue(canReuseBtmParagraph(320, 40, target))
        assertFalse(canReuseBtmParagraph(319, 40, target))
        assertFalse(canReuseBtmParagraph(320, 49, target))
    }
}
