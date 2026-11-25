/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Covers DirectContext recreate detection for composition refresh tier selection
 * (`image_only` vs `full_text_image`), including parallel Skia where
 * [OhosSkiaDirectContextSession.directContextState] stays null.
 */
class OhosDirectContextRecreationProbeTest {

    @Test
    fun pureProbe_firstCreateNotRecreated() {
        assertFalse(
            isDirectContextCreationRecreated(
                creationSequence = 1,
                lastRefreshCreationSequence = -1,
            ),
            "first live DirectContext creation sequence must not force full_text_image",
        )
    }

    @Test
    fun pureProbe_sameSequenceAfterRefreshNotRecreated() {
        assertFalse(
            isDirectContextCreationRecreated(
                creationSequence = 2,
                lastRefreshCreationSequence = 2,
            ),
            "identical creation sequence must use image_only",
        )
    }

    @Test
    fun pureProbe_advancedSequenceAfterRefreshIsRecreated() {
        assertTrue(
            isDirectContextCreationRecreated(
                creationSequence = 3,
                lastRefreshCreationSequence = 2,
            ),
            "advanced creation sequence must trigger full_text_image",
        )
    }

    @Test
    fun pureProbe_sequenceWrapAroundSafety() {
        // When sequence wraps or rolls over, any positive sequence differs from recorded sequence
        assertTrue(
            isDirectContextCreationRecreated(
                creationSequence = 1,
                lastRefreshCreationSequence = Int.MAX_VALUE,
            ),
            "rollover sequence must still be detected as recreated",
        )
    }

    @Test
    fun session_parallelCreateBetweenDecideAndRecord_nextProbeSeesRecreate() {
        // Main classifies seq=1 as image_only; render publishes seq=2 before record.
        // Recording the decide-time snapshot (1) keeps seq=2 as a future full_text_image.
        val session = OhosSkiaDirectContextSession(
            "dc_race_${org.jetbrains.skiko.currentNanoTime()}",
        )
        session.testingSetGpuCreationState(creationSequence = 1)
        // Prior refresh already covered seq=1.
        session.recordRefreshContextIdentity(
            DirectContextRefreshSnapshot(
                contextRecreated = false,
                creationSequence = 1,
                contextIdentity = -1,
            ),
        )

        val decideSnapshot = session.captureDirectContextRefreshSnapshot()
        assertFalse(decideSnapshot.contextRecreated, "seq=1 vs lastRefresh=1 → image_only")
        assertEquals(1, decideSnapshot.creationSequence)

        // Parallel recreate lands between decide and record.
        session.testingSetGpuCreationState(creationSequence = 2)

        session.recordRefreshContextIdentity(decideSnapshot)

        val afterRecord = session.captureDirectContextRefreshSnapshot()
        assertEquals(2, afterRecord.creationSequence, "live creation sequence advanced to 2")
        assertTrue(
            afterRecord.contextRecreated,
            "lastRefresh stayed at decide-time seq=1 so seq=2 must force full_text_image",
        )
        assertTrue(
            session.directContextRecreatedSinceLastRefresh(),
            "missed parallel recreate between decide/record must still trigger text refresh",
        )
    }

    @Test
    fun session_recordingLiveSequenceAfterDecide_wouldHideParallelRecreate() {
        // Documents the pre-fix failure mode: re-reading seq at record time marks 2 as
        // refreshed even though the refresh only classified seq=1 (image_only).
        val session = OhosSkiaDirectContextSession(
            "dc_race_bug_${org.jetbrains.skiko.currentNanoTime()}",
        )
        session.testingSetGpuCreationState(creationSequence = 1)
        session.recordRefreshContextIdentity(
            DirectContextRefreshSnapshot(
                contextRecreated = false,
                creationSequence = 1,
                contextIdentity = -1,
            ),
        )

        val decideSnapshot = session.captureDirectContextRefreshSnapshot()
        assertFalse(decideSnapshot.contextRecreated)
        session.testingSetGpuCreationState(creationSequence = 2)

        // Old bug: record live sequence instead of decide snapshot.
        val liveAfterRace = session.captureDirectContextRefreshSnapshot()
        assertEquals(2, liveAfterRace.creationSequence)
        session.recordRefreshContextIdentity(
            DirectContextRefreshSnapshot(
                contextRecreated = decideSnapshot.contextRecreated, // still false (image_only)
                creationSequence = liveAfterRace.creationSequence, // wrongly records 2
                contextIdentity = liveAfterRace.contextIdentity,
            ),
        )

        assertFalse(
            session.directContextRecreatedSinceLastRefresh(),
            "recording live seq=2 after image_only@1 hides the parallel recreate forever",
        )
    }
}
