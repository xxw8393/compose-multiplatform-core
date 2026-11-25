/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.foldsplitcontainer

import androidx.compose.ui.adaptive.foldcrease.CachedHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.HorizontalCreaseGeometry
import androidx.compose.ui.adaptive.foldcrease.LocalHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.FoldState
import androidx.compose.ui.adaptive.foldcrease.retainedHorizontalCrease
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoldSplitExitPlacementsTest {
    private val geometry = HorizontalCreaseGeometry(
        containerOriginOnDisplayPx = IntOffset(0, 168),
        containerSizePx = IntSize(2232, 3072),
        hostOriginOnDisplayPx = IntOffset(0, 112),
        displaySizePx = IntSize(2232, 3184),
        rotationDegrees = 0,
        density = 1f,
        minUpperPx = 200,
        minLowerPx = 200,
        avoidancePx = 0,
    )
    private val cached = CachedHorizontalCrease(
        geometry, LocalHorizontalCrease(2056, 2184),
        FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED,
    )
    private val options = FoldSplitContainerLayoutOptions()

    @Test
    fun hoveringToExpandedInterpolatesFromRetainedCreaseAfterLiveCreaseDisappears() {
        val crease = retainedHorizontalCrease(
            null, cached, geometry, FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED,
            keepPrevious = true,
        )
        val density = Density(1f)
        val from = with(density) {
            calculatePlacements(FoldSplitLayoutMode.HOVERING, 2232, 3072, options, crease)
        }
        val to = with(density) {
            calculatePlacements(FoldSplitLayoutMode.EXPANDED, 2232, 3072, options, null)
        }
        val halfway = interpolatePlacements(from, to, 0.5f)

        assertEquals(2056, from.primary.height)
        assertEquals(1536, to.primary.height)
        assertTrue(halfway.primary.height < from.primary.height)
        assertTrue(halfway.primary.height > to.primary.height)
        assertEquals(to, interpolatePlacements(from, to, 1f))
    }

    @Test
    fun movedWindowOrSwitchedAxisInvalidatesHoveringTransitionGeometry() {
        assertNull(retainedHorizontalCrease(
            null, cached, geometry.copy(hostOriginOnDisplayPx = IntOffset(0, 120)),
            FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED,
            keepPrevious = true,
        ))
        assertNull(retainedHorizontalCrease(
            null, cached, geometry, FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
            keepPrevious = true,
        ))
    }
}
