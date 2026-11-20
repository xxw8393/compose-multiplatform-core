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

package androidx.compose.ui.platform.accessibility

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Regression for over-cap warm: after ExportTree sync for a structure epoch, consecutive layout
 * warms must Skip (no recount / ephemeral rebuild) until the structure epoch advances.
 */
class SemanticsWarmCapDecisionTest {

    private val cap = 32_768

    @Test
    fun twoLayoutWarms_sameEpoch_bothSkipAfterOverCapSync() {
        val epoch = 3
        val synced = 3
        val first = decideSemanticsWarmCap(
            mapPresent = false,
            contentInvalidated = false,
            nodeCount = 0,
            cap = cap,
            structureEpoch = epoch,
            overCapSyncedEpoch = synced,
        )
        val second = decideSemanticsWarmCap(
            mapPresent = false,
            contentInvalidated = false,
            nodeCount = 0,
            cap = cap,
            structureEpoch = epoch,
            overCapSyncedEpoch = synced,
        )
        assertEquals(SemanticsWarmCapDecision.SkipOverCapAlreadySynced, first)
        assertEquals(SemanticsWarmCapDecision.SkipOverCapAlreadySynced, second)
    }

    @Test
    fun epochBump_forcesOverCapSyncAgain() {
        assertEquals(
            SemanticsWarmCapDecision.SyncExportOnlyOverCap,
            decideSemanticsWarmCap(
                mapPresent = false,
                contentInvalidated = false,
                nodeCount = cap + 1,
                cap = cap,
                structureEpoch = 4,
                overCapSyncedEpoch = 3,
            ),
        )
    }

    @Test
    fun contentInvalidated_underCap_rebuilds() {
        assertEquals(
            SemanticsWarmCapDecision.RebuildUnderCap,
            decideSemanticsWarmCap(
                mapPresent = true,
                contentInvalidated = true,
                nodeCount = 100,
                cap = cap,
                structureEpoch = 5,
                overCapSyncedEpoch = 5,
            ),
        )
    }

    @Test
    fun contentInvalidated_overCap_syncExportOnly() {
        assertEquals(
            SemanticsWarmCapDecision.SyncExportOnlyOverCap,
            decideSemanticsWarmCap(
                mapPresent = false,
                contentInvalidated = true,
                nodeCount = cap + 1,
                cap = cap,
                structureEpoch = 5,
                overCapSyncedEpoch = 4,
            ),
        )
    }

    @Test
    fun existingUnderCapCache_growsPastCap_clearsMapThenStickySkip() {
        // Small-tree map present; new button X pushes nodeCount over the cap.
        val epoch = 7
        val decision = decideSemanticsWarmCap(
            mapPresent = true,
            contentInvalidated = true,
            nodeCount = cap + 1,
            cap = cap,
            structureEpoch = epoch,
            overCapSyncedEpoch = -1,
        )
        assertEquals(SemanticsWarmCapDecision.SyncExportOnlyOverCap, decision)
        // SyncExportOnlyOverCap must clear the durable under-cap table.
        val mapPresentAfter = mapPresentAfterSemanticsWarmCap(decision, mapPresentBefore = true)
        assertEquals(false, mapPresentAfter)

        // Next early probe (same epoch, not dirty) must Skip — not UseCachedMap on the old table.
        assertEquals(
            SemanticsWarmCapDecision.SkipOverCapAlreadySynced,
            decideSemanticsWarmCap(
                mapPresent = mapPresentAfter,
                contentInvalidated = false,
                nodeCount = 0,
                cap = cap,
                structureEpoch = epoch,
                overCapSyncedEpoch = epoch,
            ),
        )
    }

    @Test
    fun leavingStaleMapAfterOverCap_wouldUseCachedAndMissNewNodes() {
        // Documents the pre-fix failure: sync over-cap but leave mapPresent=true → early
        // UseCachedMap serves the under-cap table without button X.
        assertEquals(
            SemanticsWarmCapDecision.UseCachedMap,
            decideSemanticsWarmCap(
                mapPresent = true,
                contentInvalidated = false,
                nodeCount = 0,
                cap = cap,
                structureEpoch = 7,
                overCapSyncedEpoch = 7,
            ),
        )
    }

    @Test
    fun cachedMap_notDirty_usesCache() {
        assertEquals(
            SemanticsWarmCapDecision.UseCachedMap,
            decideSemanticsWarmCap(
                mapPresent = true,
                contentInvalidated = false,
                nodeCount = 0,
                cap = cap,
                structureEpoch = 2,
                overCapSyncedEpoch = -1,
            ),
        )
    }

    @Test
    fun underCap_firstWarm_rebuilds() {
        assertEquals(
            SemanticsWarmCapDecision.RebuildUnderCap,
            decideSemanticsWarmCap(
                mapPresent = false,
                contentInvalidated = true,
                nodeCount = cap,
                cap = cap,
                structureEpoch = 1,
                overCapSyncedEpoch = -1,
            ),
        )
    }
}
