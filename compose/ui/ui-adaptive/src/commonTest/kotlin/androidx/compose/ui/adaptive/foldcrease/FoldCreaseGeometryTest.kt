/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.foldcrease

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FoldCreaseGeometryTest {
    private val density = Density(1f)
    private val size = IntSize(2232, 1856)
    private val origin = IntOffset(0, 112)
    private val horizontal = CreaseRegion(0.dp, 1008.dp, 2232.dp, 128.dp)
    private val vertical = CreaseRegion(1000.dp, 0.dp, 128.dp, 2000.dp)

    private fun resolve(state: FoldState, creases: List<CreaseRegion>) = with(density) {
        resolveHorizontalCrease(FoldCreaseArea(state, creases), origin, size, 48, 48)
    }

    @Test
    fun tripleFoldNonImmersiveHostSubtractsItsDisplayOrigin() {
        assertEquals(LocalHorizontalCrease(896, 1024),
            resolve(FoldState.FOLD_STATUS_HALF_FOLDED, listOf(horizontal)))
    }

    @Test
    fun secondAxisHalfFoldSelectsTheSecondRegion() {
        assertEquals(LocalHorizontalCrease(896, 1024),
            resolve(FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
                listOf(vertical, horizontal)))
        assertEquals(LocalHorizontalCrease(896, 1024),
            resolve(FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_HALF_FOLDED,
                listOf(horizontal)))
    }

    @Test
    fun tripleDisplayMapsPhysicalAxesInBothOrientations() {
        val tripleSize = IntSize(2232, 3072)
        val displaySize = IntSize(2232, 3184)
        val upper = CreaseRegion(0.dp, 1008.dp, 2232.dp, 128.dp)
        val lower = CreaseRegion(0.dp, 2224.dp, 2232.dp, 128.dp)
        fun resolveInverted(state: FoldState) = with(density) {
            resolveHorizontalCrease(
                FoldCreaseArea(state, listOf(upper, lower)),
                origin, tripleSize, 48, 48,
                rotationDegrees = 180, displaySizePx = displaySize,
            )
        }

        assertEquals(LocalHorizontalCrease(848, 976),
            resolveInverted(FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED))
        assertEquals(LocalHorizontalCrease(1936, 2064),
            resolveInverted(FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED))
        assertEquals(LocalHorizontalCrease(2112, 2240), with(density) {
            resolveHorizontalCrease(
                FoldCreaseArea(FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED,
                    listOf(upper, lower)),
                origin, tripleSize, 48, 48,
                rotationDegrees = 0, displaySizePx = displaySize,
            )
        })
        assertEquals(LocalHorizontalCrease(896, 1024), with(density) {
            resolveHorizontalCrease(
                FoldCreaseArea(FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
                    listOf(upper, lower)),
                origin, tripleSize, 48, 48,
                rotationDegrees = 0, displaySizePx = displaySize,
            )
        })
        assertEquals(LocalHorizontalCrease(896, 1024), with(density) {
            resolveHorizontalCrease(
                FoldCreaseArea(FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
                    listOf(lower, upper)),
                origin, tripleSize, 48, 48,
                rotationDegrees = 0, displaySizePx = displaySize,
            )
        })
    }

    @Test
    fun movingContainerDoesNotMoveCreaseOnDisplay() {
        val upper = CreaseRegion(0.dp, 1008.dp, 2232.dp, 128.dp)
        val lower = CreaseRegion(0.dp, 2224.dp, 2232.dp, 128.dp)
        val area = FoldCreaseArea(
            FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED,
            listOf(upper, lower),
        )
        val hostOrigin = IntOffset(0, 112)
        val containerSize = IntSize(2232, 3072)

        for (offsetInHost in listOf(0, 56)) {
            val containerOrigin = hostOrigin + IntOffset(0, offsetInHost)
            val crease = with(density) {
                resolveHorizontalCrease(
                    area, containerOrigin, containerSize, 48, 48,
                    rotationDegrees = 0, displaySizePx = IntSize(2232, 3184),
                )
            }
            assertEquals(2224, crease?.topPx?.plus(containerOrigin.y))
            assertEquals(2224 - containerOrigin.y, crease?.topPx)
        }
    }

    @Test
    fun twoHorizontalHalfFoldAxesAreAmbiguousForTwoPaneLayout() {
        val second = horizontal.copy(top = 1400.dp)
        assertNull(resolve(FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_HALF_FOLDED,
            listOf(horizontal, second)))
    }

    @Test
    fun perpendicularOrOutOfBoundsCreaseDoesNotEnterHover() {
        assertNull(resolve(FoldState.FOLD_STATUS_HALF_FOLDED, listOf(vertical)))
        assertNull(resolve(FoldState.FOLD_STATUS_HALF_FOLDED,
            listOf(horizontal.copy(top = 1850.dp))))
    }
}
