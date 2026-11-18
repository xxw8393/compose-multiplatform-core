/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.window

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FoldDisplayGeometryRetentionTest {
    private val displaySize = IntSize(2232, 3184)
    private val liveRegion = FoldRegionSnapshot(
        displayId = 5L,
        rects = listOf(CreaseRect(0f, 2224f, 2232f, 128f)),
        displaySizePx = displaySize,
    )

    @Test
    fun emptyCreaseSnapshotKeepsVerifiedDisplayGeometryUntilRecovery() {
        val liveGeometry = foldDisplayGeometryFor(liveRegion, null)!!
        assertNull(foldDisplayGeometryFor(FoldRegionSnapshot(), liveGeometry))
        val window = validatedComposeHostDisplayGeometry(
            liveGeometry, IntOffset.Zero, "0,112,2232,3072,5,2232,3184",
        )!!
        val verified = liveGeometry.verifiedWith(window)
        val empty = foldDisplayGeometryFor(FoldRegionSnapshot(), verified)
        assertEquals(verified, empty)
        assertEquals(IntOffset(0, 112), validatedComposeHostDisplayGeometry(
            empty!!, IntOffset.Zero, "0,112,2232,3072,5,2232,3184",
        )?.hostOriginPx)

        val restored = foldDisplayGeometryFor(liveRegion, verified)
        assertEquals(liveGeometry, restored)
    }

    @Test
    fun changedWindowOrDisplayRejectsCachedLiveGeometry() {
        val liveGeometry = foldDisplayGeometryFor(liveRegion, null)!!
        val window = validatedComposeHostDisplayGeometry(
            liveGeometry, IntOffset.Zero, "0,112,2232,3072,5,2232,3184",
        )!!
        val cached = foldDisplayGeometryFor(FoldRegionSnapshot(), liveGeometry.verifiedWith(window))!!
        assertNull(validatedComposeHostDisplayGeometry(
            cached, IntOffset.Zero, "0,168,2232,3016,5,2232,3184",
        ))
        assertNull(validatedComposeHostDisplayGeometry(
            cached, IntOffset.Zero, "0,112,2232,3072,6,2232,3184",
        ))
        assertNull(validatedComposeHostDisplayGeometry(
            cached, IntOffset.Zero, "0,112,2232,3072,5,2232,3072",
        ))
    }

    @Test
    fun legacyCreaseThenEmptySnapshotRetainsOnlyWindowVerifiedGeometry() {
        val legacy = FoldRegionSnapshot(
            displayId = 5L,
            rects = liveRegion.rects,
            source = "legacy",
        )
        val liveGeometry = foldDisplayGeometryFor(legacy, null)!!
        assertNull(liveGeometry.displaySizePx)
        assertNull(foldDisplayGeometryFor(FoldRegionSnapshot(), liveGeometry))

        val window = validatedComposeHostDisplayGeometry(
            liveGeometry, IntOffset.Zero, "0,112,2232,3072,5,2232,3184",
        )!!
        val verified = liveGeometry.verifiedWith(window)
        val duringEmpty = foldDisplayGeometryFor(FoldRegionSnapshot(), verified)!!
        assertNull(duringEmpty.displaySizePx)
        assertEquals(IntOffset(0, 112), validatedComposeHostDisplayGeometry(
            duringEmpty, IntOffset.Zero, "0,112,2232,3072,5,2232,3184",
        )?.hostOriginPx)
        assertEquals(5L, foldDisplayGeometryFor(legacy, verified)?.displayId)
        assertNull(foldDisplayGeometryFor(legacy, verified)?.displaySizePx)
    }

    @Test
    fun emptyLegacySnapshotRejectsChangedWindowAndDisplay() {
        val legacy = FoldDisplayGeometry(displayId = 5L, displaySizePx = null)
        val window = validatedComposeHostDisplayGeometry(
            legacy, IntOffset.Zero, "0,112,2232,3072,5,2232,3184",
        )!!
        val verified = legacy.verifiedWith(window)
        val duringEmpty = foldDisplayGeometryFor(FoldRegionSnapshot(), verified)!!
        assertNull(validatedComposeHostDisplayGeometry(
            duringEmpty, IntOffset.Zero, "0,168,2232,3016,5,2232,3184",
        ))
        assertNull(validatedComposeHostDisplayGeometry(
            duringEmpty, IntOffset.Zero, "0,112,2232,3072,6,2232,3184",
        ))
        assertNull(validatedComposeHostDisplayGeometry(
            duringEmpty, IntOffset.Zero, "0,112,2232,3072,5,2232,3072",
        ))
    }
}
