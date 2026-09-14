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

/**
 * Upper bound for child cross-axis measurement and unbounded main-axis measurement, to avoid
 * measuring placeables near MAX under [Constraints.Infinity] (= [Int.MAX_VALUE]), which would
 * cause `layout(width, height)` to fail when packing Constraints.
 *
 * Aligned with [androidx.compose.ui.node.LargeDimension] in the ui layer.
 */
internal const val DisplayPriorityMeasureCapPx = 0x7FFF - 1

internal fun subtractPaddingFromBoundedMax(max: Int, paddingPx: Int): Int =
    (max - paddingPx).coerceAtLeast(0)

/**
 * Computes the max constraint passed to children: subtracts padding when bounded; uses
 * [DisplayPriorityMeasureCapPx] when unbounded instead of `Infinity - padding` (which is still
 * an invalid near-MAX value).
 */
internal fun innerMeasureMax(
    outerMax: Int,
    hasBounded: Boolean,
    paddingPx: Int,
): Int =
    if (hasBounded) {
        subtractPaddingFromBoundedMax(outerMax, paddingPx)
    } else {
        DisplayPriorityMeasureCapPx
    }

/** Available main-axis space for group culling; does not subtract padding from [Constraints.Infinity] when unbounded. */
internal fun availableMainAxisSpace(
    outerMax: Int,
    hasBounded: Boolean,
    paddingPx: Int,
): Int =
    if (hasBounded) {
        subtractPaddingFromBoundedMax(outerMax, paddingPx)
    } else {
        Constraints.Infinity
    }

/**
 * Minimum reported content size (px) after full group culling, to prevent parent layout height
 * from collapsing to 0 and skipping subsequent remeasurement.
 */
internal const val DisplayPriorityEmptyReportedContentPx = 1

/** Subcompose slot generation for child items; invalidated when layout parameters change to discard stale measurements. */
internal fun displayPriorityLayoutGeneration(
    isVertical: Boolean,
    spacingPx: Int,
    paddingLeftPx: Int,
    paddingRightPx: Int,
    paddingTopPx: Int,
    paddingBottomPx: Int,
): Int {
    var result = isVertical.hashCode()
    result = 31 * result + spacingPx
    result = 31 * result + paddingLeftPx
    result = 31 * result + paddingRightPx
    result = 31 * result + paddingTopPx
    result = 31 * result + paddingBottomPx
    return result
}

internal fun reportedDisplayPriorityContentSize(
    measuredContentPx: Int,
    hasVisibleItems: Boolean,
): Int =
    if (hasVisibleItems || measuredContentPx > 0) {
        measuredContentPx
    } else {
        DisplayPriorityEmptyReportedContentPx
    }

/** Final width/height reported to the parent; for unbounded parents, uses content + padding only, without coercing to Int.MAX_VALUE. */
internal fun resolveDisplayPriorityLayoutSize(
    contentPx: Int,
    paddingPx: Int,
    min: Int,
    max: Int,
    hasBounded: Boolean,
): Int {
    val desired = (contentPx + paddingPx).coerceAtLeast(0)
    return if (hasBounded) {
        desired.coerceIn(min, max)
    } else {
        desired.coerceAtLeast(min)
    }
}

/**
 * A group of child items sorted by descending priority (indices sharing the same
 * [displayPriorityGroupKey], preserving declaration order).
 */
internal data class DisplayPriorityGroup(
    val groupKey: Int,
    val indices: List<Int>,
)

/**
 * Main-axis size after placing visible children in **ascending declaration index** order:
 * `sum(mainSize) + (visibleCount - 1) * spacing`.
 *
 * Matches the place phase of [DisplayPriorityBox], used for visibility evaluation and layout size calculation.
 */
internal fun computePlacedMainSize(
    visibleIndices: Collection<Int>,
    mainSizeByIndex: Map<Int, Int>,
    spacingPx: Int,
): Int {
    if (visibleIndices.isEmpty()) return 0
    val sorted = visibleIndices.sorted()
    var total = 0
    sorted.forEachIndexed { i, index ->
        total += mainSizeByIndex[index] ?: 0
        if (i < sorted.lastIndex) {
            total += spacingPx
        }
    }
    return total
}

/**
 * Prefix visibility: try to include whole groups from highest to lowest priority; stop when adding
 * a whole group would exceed the main-axis limit, hiding that group and all lower groups.
 */
internal fun computeVisibleIndicesByPrefixGroups(
    groupsDescending: List<DisplayPriorityGroup>,
    mainSizeByIndex: Map<Int, Int>,
    availableMain: Int,
    spacingPx: Int,
): Set<Int> {
    val visible = linkedSetOf<Int>()
    for (group in groupsDescending) {
        val candidate = visible + group.indices
        if (computePlacedMainSize(candidate, mainSizeByIndex, spacingPx) <= availableMain) {
            visible.addAll(group.indices)
        } else {
            break
        }
    }
    return visible
}
