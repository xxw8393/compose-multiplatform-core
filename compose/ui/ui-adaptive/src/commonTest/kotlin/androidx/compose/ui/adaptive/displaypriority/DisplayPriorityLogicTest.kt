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
package androidx.compose.ui.adaptive.displaypriority

import androidx.compose.ui.unit.Constraints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DisplayPriorityConstraintsTest {

    @Test
    fun innerMeasureMax_unboundedUsesCapNotMaxValueMinusPadding() {
        assertEquals(
            DisplayPriorityMeasureCapPx,
            innerMeasureMax(
                outerMax = Constraints.Infinity,
                hasBounded = false,
                paddingPx = 48,
            ),
        )
    }

    @Test
    fun innerMeasureMax_boundedSubtractsPadding() {
        assertEquals(100, innerMeasureMax(outerMax = 124, hasBounded = true, paddingPx = 24))
    }

    @Test
    fun availableMainAxisSpace_unboundedStaysInfinity() {
        assertEquals(
            Constraints.Infinity,
            availableMainAxisSpace(
                outerMax = Constraints.Infinity,
                hasBounded = false,
                paddingPx = 48,
            ),
        )
    }

    @Test
    fun resolveLayoutSize_unboundedDoesNotCoerceToMaxValue() {
        assertEquals(
            74,
            resolveDisplayPriorityLayoutSize(
                contentPx = 50,
                paddingPx = 24,
                min = 0,
                max = Constraints.Infinity,
                hasBounded = false,
            ),
        )
    }

    @Test
    fun layoutGeneration_changesWhenSpacingChanges() {
        val a =
            displayPriorityLayoutGeneration(
                isVertical = false,
                spacingPx = 4,
                paddingLeftPx = 0,
                paddingRightPx = 0,
                paddingTopPx = 0,
                paddingBottomPx = 0,
            )
        val b =
            displayPriorityLayoutGeneration(
                isVertical = false,
                spacingPx = 16,
                paddingLeftPx = 0,
                paddingRightPx = 0,
                paddingTopPx = 0,
                paddingBottomPx = 0,
            )
        assertTrue(a != b)
    }

    @Test
    fun reportedContentSize_emptyUsesFloor() {
        assertEquals(DisplayPriorityEmptyReportedContentPx, reportedDisplayPriorityContentSize(0, false))
        assertEquals(50, reportedDisplayPriorityContentSize(50, true))
        assertEquals(50, reportedDisplayPriorityContentSize(50, false))
    }

    @Test
    fun resolveLayoutSize_boundedRespectsMax() {
        assertEquals(
            80,
            resolveDisplayPriorityLayoutSize(
                contentPx = 50,
                paddingPx = 24,
                min = 0,
                max = 80,
                hasBounded = true,
            ),
        )
    }
}

class DisplayPriorityGroupKeyTest {

    @Test
    fun fractionalPrioritiesShareIntegerGroup() {
        assertEquals(2, displayPriorityGroupKey(2.3f))
        assertEquals(2, displayPriorityGroupKey(2.9f))
    }

    @Test
    fun priorityAtMostOneMapsToGroupOne() {
        assertEquals(1, displayPriorityGroupKey(0.5f))
        assertEquals(1, displayPriorityGroupKey(1f))
        assertEquals(1, displayPriorityGroupKey(1.0f))
    }

    @Test
    fun nonFinitePriorityMapsToGroupOne() {
        assertEquals(1, displayPriorityGroupKey(Float.NaN))
        assertEquals(1, displayPriorityGroupKey(Float.POSITIVE_INFINITY))
        assertEquals(1, displayPriorityGroupKey(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun higherIntegerPartMapsToHigherGroup() {
        assertEquals(3, displayPriorityGroupKey(3.2f))
    }
}

class DisplayPriorityPlacedMainSizeTest {

    @Test
    fun emptyVisibleSetHasZeroMainSize() {
        assertEquals(0, computePlacedMainSize(emptySet(), emptyMap(), spacingPx = 8))
    }

    @Test
    fun singleItemHasNoSpacing() {
        assertEquals(
            50,
            computePlacedMainSize(setOf(0), mapOf(0 to 50), spacingPx = 10),
        )
    }

    @Test
    fun adjacentVisibleItemsIncludeSpacing() {
        assertEquals(
            50 + 10 + 40,
            computePlacedMainSize(setOf(0, 1), mapOf(0 to 50, 1 to 40), spacingPx = 10),
        )
    }

    @Test
    fun hiddenIndexBetweenVisibleItemsStillUsesIndexOrder() {
        // visible 0 and 2 with hidden 1: spacing only between 0 and 2
        assertEquals(
            30 + 8 + 20,
            computePlacedMainSize(
                setOf(0, 2),
                mapOf(0 to 30, 1 to 99, 2 to 20),
                spacingPx = 8,
            ),
        )
    }
}

class DisplayPriorityVisibilityTest {

    private val mainSizes =
        mapOf(
            0 to 40, // group 3
            1 to 30, // group 2
            2 to 30, // group 2 (same group)
            3 to 20, // group 1
        )

    private val groups =
        listOf(
            DisplayPriorityGroup(3, listOf(0)),
            DisplayPriorityGroup(2, listOf(1, 2)),
            DisplayPriorityGroup(1, listOf(3)),
        )

    @Test
    fun allGroupsFitWhenSpaceIsSufficient() {
        val visible =
            computeVisibleIndicesByPrefixGroups(
                groupsDescending = groups,
                mainSizeByIndex = mainSizes,
                availableMain = 200,
                spacingPx = 0,
            )
        assertEquals(setOf(0, 1, 2, 3), visible)
    }

    @Test
    fun prefixVisibleDropsLowestGroupFirst() {
        // 40 + 30 + 10 + 30 = 110 with spacing 10 between each adjacent visible pair in index order
        // indices 0,1,2: 40+10+30+10+30 = 120; adding group 1 (index 3) needs +10+20 = 150 total if all fit
        val visible =
            computeVisibleIndicesByPrefixGroups(
                groupsDescending = groups,
                mainSizeByIndex = mainSizes,
                availableMain = 125,
                spacingPx = 10,
            )
        assertEquals(setOf(0, 1, 2), visible)
    }

    @Test
    fun sameGroupTwoItemsSpacingPreventsFalsePositiveFit() {
        // Group 2 only: 55 + 10 + 55 = 120; available 115 must reject the whole group
        val group2Only =
            listOf(DisplayPriorityGroup(2, listOf(0, 1)))
        val sizes = mapOf(0 to 55, 1 to 55)
        val visible =
            computeVisibleIndicesByPrefixGroups(
                groupsDescending = group2Only,
                mainSizeByIndex = sizes,
                availableMain = 115,
                spacingPx = 10,
            )
        assertTrue(visible.isEmpty())
    }

    @Test
    fun sameGroupTwoItemsSpacingFitsAtExactBoundary() {
        val group2Only =
            listOf(DisplayPriorityGroup(2, listOf(0, 1)))
        val sizes = mapOf(0 to 55, 1 to 55)
        val visible =
            computeVisibleIndicesByPrefixGroups(
                groupsDescending = group2Only,
                mainSizeByIndex = sizes,
                availableMain = 120,
                spacingPx = 10,
            )
        assertEquals(setOf(0, 1), visible)
    }

    @Test
    fun monotonicShrinkAsAvailableMainDecreases() {
        val limits = listOf(200, 150, 125, 100, 50, 0)
        var previousSize = Int.MAX_VALUE
        for (limit in limits) {
            val visible =
                computeVisibleIndicesByPrefixGroups(
                    groupsDescending = groups,
                    mainSizeByIndex = mainSizes,
                    availableMain = limit,
                    spacingPx = 10,
                )
            assertTrue(visible.size <= previousSize)
            previousSize = visible.size
        }
    }

    @Test
    fun highGroupRejectedHidesAllLowerGroups() {
        val tightGroups =
            listOf(
                DisplayPriorityGroup(3, listOf(0)),
                DisplayPriorityGroup(2, listOf(1)),
            )
        val sizes = mapOf(0 to 100, 1 to 10)
        val visible =
            computeVisibleIndicesByPrefixGroups(
                groupsDescending = tightGroups,
                mainSizeByIndex = sizes,
                availableMain = 50,
                spacingPx = 0,
            )
        assertTrue(visible.isEmpty())
    }
}
