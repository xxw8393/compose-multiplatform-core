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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class BtmTextPreparationTest {
    private val requests = TextPreparationCoordinator.requests

    @Test
    fun multilinePlainResultUsesRealWidthAndPreservesLineBreaks() = runBlocking {
        val text = "回复：这是一段需要换行的评论。\nNext line with emoji ☀"
        val style = TextStyle.Default
        val density = Density(2f, 1f)
        val resolver = createFontFamilyResolver()
        val dir = LayoutDirection.Ltr
        val owner = requests.open(2, TextPreparationSubmissionBudget { 0L })
        val key = btmPlainKey(text, style, density, dir, resolver, TextOverflow.Clip, true, 8, 1)
        fun cache() =
            ParagraphLayoutCache(text, style, resolver, maxLines = 8).also { it.density = density }
        try {
            requests.beginPass(owner, 1_000_000)
            assertTrue(
                requests.registerPlain(owner, key) {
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
            requests.endPass(owner)
            withTimeout(5000) { while (!requests.isReady(owner)) delay(1) }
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
            requests.release(owner)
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
        val owner = requests.open(1, TextPreparationSubmissionBudget { 0L })
        try {
            requests.beginPass(owner, 0)
            withBtmOwner(owner) { assertFalse(requests.registerRich(owner, key)) }
            requests.endPass(owner)
            assertFalse(requests.isReady(owner))
            requests.retry(owner, 1_000_000)
            withTimeout(5000) { while (!requests.isReady(owner)) delay(1) }
            val original = checkNotNull(TextPreparationCoordinator.tryConsumeRichText(key))
            TextPreparationCoordinator.invalidateRichTextKey(key, original)
            requests.retry(owner, 1_000_000)
            withTimeout(5000) { while (!requests.isReady(owner)) delay(1) }
            val replacement = checkNotNull(TextPreparationCoordinator.tryConsumeRichText(key))
            assertNotSame(original, replacement)
            TextPreparationCoordinator.invalidateRichTextKey(key, original)
            val cache = MultiParagraphLayoutCache(text, TextStyle.Default, resolver)
            cache.density = density
            assertTrue(cache.layoutWithConstraints(Constraints(maxWidth = 200), direction))
            assertSame(replacement, cache.textLayoutResult.multiParagraph.intrinsics)
        } finally {
            requests.release(owner)
        }
    }

    @Test
    fun borrowedOwnerRestoresContextAcrossNestedAndFailedComposition() {
        val parent = requests.open(7)
        val sibling = requests.open(7)
        val previous = currentBtmOwner
        try {
            withBtmOwner(parent) {
                withBtmOwner(currentBtmOwner) { assertEquals(parent, currentBtmOwner) }
                assertFailsWith<IllegalStateException> {
                    withBtmOwner(sibling) {
                        assertEquals(sibling, currentBtmOwner)
                        error("composition failed")
                    }
                }
                assertEquals(parent, currentBtmOwner)
                withBtmOwner(null) { assertNull(currentBtmOwner) }
                assertEquals(parent, currentBtmOwner)
            }
            assertEquals(previous, currentBtmOwner)
        } finally {
            requests.release(sibling)
            requests.release(parent)
        }
    }

    @Test
    fun sameIndexOwnersKeepIndependentPendingWorkAndSharePreparedText() = runBlocking {
        val parent = requests.open(7, TextPreparationSubmissionBudget { 0L })
        val sibling = requests.open(7, TextPreparationSubmissionBudget { 0L })
        val key = buildRichTextPreparationKey(
            AnnotatedString("shared nested text"), TextStyle.Default, Density(2f),
            LayoutDirection.Ltr, createFontFamilyResolver(), true,
        )
        try {
            requests.beginPass(parent, 0)
            withBtmOwner(parent) {
                // A precompose-only child borrows the parent's token and its remaining budget.
                withBtmOwner(currentBtmOwner) {
                    assertFalse(requests.registerRich(checkNotNull(currentBtmOwner), key))
                }
            }
            requests.endPass(parent)
            assertFalse(requests.isReady(parent))
            assertTrue(requests.isReady(sibling))

            requests.beginPass(sibling, 1_000_000)
            assertTrue(requests.registerRich(sibling, key))
            requests.endPass(sibling)
            withTimeout(5000) { while (!requests.isReady(sibling)) delay(1) }
            val shared = checkNotNull(TextPreparationCoordinator.tryConsumeRichText(key))
            assertFalse(requests.isReady(parent))
            requests.retry(parent, 1_000_000)
            assertTrue(requests.isReady(parent))

            requests.release(sibling)
            requests.release(sibling)
            assertFalse(requests.isReady(sibling))
            assertFalse(requests.registerRich(sibling, key))
            assertTrue(requests.isReady(parent))
            assertSame(shared, TextPreparationCoordinator.tryConsumeRichText(key))
        } finally {
            requests.release(sibling)
            requests.release(parent)
        }
    }

    @Test
    fun candidateParagraphRequiresCompatibleWidthAndHeight() {
        val target = Constraints(maxWidth = 320, maxHeight = 48)
        assertTrue(canReuseBtmParagraph(320, 40, target))
        assertFalse(canReuseBtmParagraph(319, 40, target))
        assertFalse(canReuseBtmParagraph(320, 49, target))
    }

    @Test
    fun retainedPlainClearRemovesOwnerlessReadyButPreservesLiveAndOrdinaryResults() = runBlocking {
        val coordinator = TextPreparationCoordinator
        val retired = requests.open(0)
        val live = requests.open(0)
        val releasedKey = retainedPlainKey("retained ownerless plain")
        val liveKey = retainedPlainKey("retained live plain")
        val ordinaryKey = retainedPlainKey("ordinary ownerless plain")
        try {
            val releasedResult = prepareRetainedPlainTestResult(retired, releasedKey)
            val liveResult = prepareRetainedPlainTestResult(live, liveKey)
            val ordinaryResult = prepareRetainedPlainTestResult(retired, ordinaryKey)
            coordinator.retainConsumedPlainLayout(releasedKey, releasedResult)
            coordinator.retainConsumedPlainLayout(liveKey, liveResult)

            requests.release(retired)
            coordinator.clearRetainedPlainLayouts()

            assertNull(coordinator.tryConsume(releasedKey))
            assertSame(liveResult, coordinator.tryConsume(liveKey))
            assertSame(ordinaryResult, coordinator.tryConsume(ordinaryKey))
        } finally {
            requests.release(retired)
            requests.release(live)
            coordinator.clearRetainedPlainLayouts()
        }
    }

    @Test
    fun mismatchedObservedPlainResultDoesNotBecomeRetained() = runBlocking {
        val coordinator = TextPreparationCoordinator
        val owner = requests.open(0)
        val key = retainedPlainKey("mismatched observed plain")
        try {
            val actual = prepareRetainedPlainTestResult(owner, key)
            coordinator.retainConsumedPlainLayout(key, actual.copy())
            requests.release(owner)
            coordinator.clearRetainedPlainLayouts()

            assertSame(actual, coordinator.tryConsume(key))
        } finally {
            requests.release(owner)
            coordinator.clearRetainedPlainLayouts()
        }
    }

    @Test
    fun invalidatedPlainResultDoesNotTransferRetentionToSameKeyReplacement() = runBlocking {
        val coordinator = TextPreparationCoordinator
        val owner = requests.open(0)
        val key = retainedPlainKey("invalidated replacement plain")
        try {
            val original = prepareRetainedPlainTestResult(owner, key)
            coordinator.retainConsumedPlainLayout(key, original)
            coordinator.invalidateKey(key, original)
            assertNull(coordinator.tryConsume(key))

            val replacement = prepareRetainedPlainTestResult(owner, key)
            assertNotSame(original, replacement)
            coordinator.invalidateKey(key, original)
            requests.release(owner)
            coordinator.clearRetainedPlainLayouts()

            assertSame(replacement, coordinator.tryConsume(key))
        } finally {
            requests.release(owner)
            coordinator.clearRetainedPlainLayouts()
        }
    }

    @Test
    fun retainedPlainScopeRestoresThreadLocalAfterNestedFailure() {
        val previous = retainPlainTextForReentry
        withRetainedPlainText {
            assertTrue(retainPlainTextForReentry)
            assertFailsWith<IllegalStateException> {
                withRetainedPlainText {
                    assertTrue(retainPlainTextForReentry)
                    error("Nested retention failure")
                }
            }
            assertTrue(retainPlainTextForReentry)
        }
        assertEquals(previous, retainPlainTextForReentry)
    }

    private fun retainedPlainKey(text: String): BtmPlainKey =
        btmPlainKey(
            text,
            TextStyle.Default,
            Density(2f, 1f),
            LayoutDirection.Ltr,
            createFontFamilyResolver(),
            TextOverflow.Clip,
            true,
            8,
            1,
        )

    private suspend fun prepareRetainedPlainTestResult(
        owner: OwnerToken,
        key: BtmPlainKey,
    ): PrefetchedParagraphLayout {
        val coordinator = TextPreparationCoordinator
        assertTrue(
            coordinator.scheduleBtmPlainIfAbsent(owner, key) {
                createPrefetchedParagraphLayout(
                    key.layout,
                    key.text,
                    key.resolvedStyle,
                    Density(2f, 1f),
                    LayoutDirection.Ltr,
                    key.resolver,
                    TextOverflow.Clip,
                    true,
                    8,
                    1,
                    Constraints(),
                    btmPreparation = true,
                )
            }
        )
        return withTimeout(5000) {
            var result = coordinator.consumePlainForLayout(key)
            while (result == null) {
                delay(1)
                result = coordinator.consumePlainForLayout(key)
            }
            result
        }
    }
}
