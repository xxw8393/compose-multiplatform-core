/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.folderstack

import androidx.compose.ui.adaptive.foldcrease.LocalHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.FoldState
import androidx.compose.ui.adaptive.foldcrease.CachedHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.CreaseRegion
import androidx.compose.ui.adaptive.foldcrease.FoldCreaseArea
import androidx.compose.ui.adaptive.foldcrease.HorizontalCreaseGeometry
import androidx.compose.ui.adaptive.foldcrease.retainedHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.resolveHorizontalCrease
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FolderStackCreaseRetentionTest {
    private val geometry = HorizontalCreaseGeometry(
        containerOriginOnDisplayPx = IntOffset(0, 168),
        containerSizePx = IntSize(2232, 3072),
        hostOriginOnDisplayPx = IntOffset(0, 112),
        displaySizePx = IntSize(2232, 3184),
        rotationDegrees = 0,
        density = 1f,
        minUpperPx = 48,
        minLowerPx = 48,
        avoidancePx = 0,
    )
    private val crease = LocalHorizontalCrease(2056, 2184)
    private val firstAxisState = FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED
    private val cached = CachedHorizontalCrease(geometry, crease, firstAxisState)

    @Test
    fun expandedPostureKeepsCreaseUntilExitAnimationFinishes() {
        val expanded = FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED
        assertEquals(crease, retainedHorizontalCrease(null, cached, geometry, expanded, keepPrevious = true))
        assertNull(retainedHorizontalCrease(null, cached, geometry, expanded, keepPrevious = false))
    }

    @Test
    fun briefLossOfCreaseKeepsHoverGeometryAndRestoredCreaseWins() {
        assertEquals(crease, retainedHorizontalCrease(null, cached, geometry, firstAxisState, keepPrevious = true))
        val restored = LocalHorizontalCrease(2058, 2186)
        assertEquals(restored, retainedHorizontalCrease(restored, cached, geometry, firstAxisState, keepPrevious = true))
    }

    @Test
    fun changedWindowOrContainerGeometryInvalidatesCrease() {
        assertNull(retainedHorizontalCrease(
            null, cached, geometry.copy(hostOriginOnDisplayPx = IntOffset(0, 120)), firstAxisState,
            keepPrevious = true,
        ))
        assertNull(retainedHorizontalCrease(
            null, cached, geometry.copy(containerOriginOnDisplayPx = IntOffset(0, 224)), firstAxisState,
            keepPrevious = true,
        ))
    }

    @Test
    fun switchingFromFirstToSecondAxisDropsOldCreaseUntilNewDataArrives() {
        val expanded = FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED
        val secondAxisState = FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED
        val creases = listOf(
            CreaseRegion(0.dp, 1008.dp, 2232.dp, 128.dp),
            CreaseRegion(0.dp, 2224.dp, 2232.dp, 128.dp),
        )
        fun resolve(state: FoldState, regions: List<CreaseRegion>) = with(Density(1f)) {
            resolveHorizontalCrease(
                FoldCreaseArea(state, regions), IntOffset(0, 168), IntSize(2232, 3072), 48, 48,
            )
        }

        assertEquals(crease, resolve(firstAxisState, creases))
        assertEquals(crease, retainedHorizontalCrease(null, cached, geometry, expanded, keepPrevious = true))
        val missingSecondAxisCrease = resolve(secondAxisState, emptyList())
        assertNull(retainedHorizontalCrease(
            missingSecondAxisCrease, cached, geometry, secondAxisState, keepPrevious = true,
        ))

        val secondAxisCrease = resolve(secondAxisState, creases)
        assertEquals(LocalHorizontalCrease(840, 968), secondAxisCrease)
        assertEquals(secondAxisCrease, retainedHorizontalCrease(
            secondAxisCrease, cached, geometry, secondAxisState, keepPrevious = true,
        ))
    }
}
