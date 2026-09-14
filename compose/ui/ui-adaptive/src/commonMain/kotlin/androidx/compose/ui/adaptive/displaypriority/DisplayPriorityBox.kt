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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.floor

/**
 * Stable slot key for [SubcomposeLayout] `subcompose`.
 *
 * [layoutGeneration] changes with layout parameters to prevent OH/Skiko from reusing stale
 * placeables when constraints are unchanged.
 */
private data class DisplayPrioritySlot(
    val index: Int,
    val layoutGeneration: Int,
)

/**
 * Priority group key for whole-group culling:
 * - Uses [floor]: e.g. 2.3 and 2.9 both belong to group 2;
 * - `priority <= 1`: always merged into the lowest group 1.
 */
fun displayPriorityGroupKey(priority: Float): Int {
    if (!priority.isFinite()) return 1
    if (priority <= 1f) return 1
    return floor(priority.toDouble()).toInt().coerceAtLeast(1)
}

/**
 * **Whole-group culling** container on a single row or column main axis: tries to fit groups from
 * highest to lowest priority; if a whole group does not fit, that group and all lower groups are hidden.
 *
 * Implementation notes:
 * - Stable `subcompose(DisplayPrioritySlot(index))`;
 * - [contentPadding] contributes to **available space** and **final layout size** on both main and cross axes;
 * - Visibility and placement share [computePlacedMainSize] (including intra- and inter-group spacing);
 * - Horizontal layout places from end to start under RTL (consistent with [androidx.compose.foundation.layout.Row]);
 * - Invalid `priority` (non-finite) skips the child and can be diagnosed via [onInvalidPriority].
 *
 * @param onInvalidPriority Callback when a slot's `priority` is NaN / Infinite (child is still skipped); useful for logging.
 */
@Composable
fun DisplayPriorityBox(
    modifier: Modifier = Modifier,
    isVertical: Boolean = false,
    spacing: Dp = 0.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onInvalidPriority: ((slotIndex: Int, priority: Float) -> Unit)? = null,
    content: @Composable DisplayPriorityScope.() -> Unit,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val scope = remember { DisplayPriorityScopeImpl() }

    scope.items.clear()
    with(scope) { content() }
    val items = scope.items.toList()

    val spacingPx = with(density) { spacing.roundToPx() }
    val paddingLeftPx = with(density) { contentPadding.calculateLeftPadding(layoutDirection).roundToPx() }
    val paddingRightPx = with(density) { contentPadding.calculateRightPadding(layoutDirection).roundToPx() }
    val paddingTopPx = with(density) { contentPadding.calculateTopPadding().roundToPx() }
    val paddingBottomPx = with(density) { contentPadding.calculateBottomPadding().roundToPx() }
    val layoutGeneration =
        displayPriorityLayoutGeneration(
            isVertical = isVertical,
            spacingPx = spacingPx,
            paddingLeftPx = paddingLeftPx,
            paddingRightPx = paddingRightPx,
            paddingTopPx = paddingTopPx,
            paddingBottomPx = paddingBottomPx,
        )

    key(layoutGeneration, isVertical) {
        SubcomposeLayout(modifier = modifier) { constraints ->
        val paddingLeft = paddingLeftPx
        val paddingRight = paddingRightPx
        val paddingTop = paddingTopPx
        val paddingBottom = paddingBottomPx
        val horizontalPadding = paddingLeft + paddingRight
        val verticalPadding = paddingTop + paddingBottom

        val innerMaxWidth =
            innerMeasureMax(
                outerMax = constraints.maxWidth,
                hasBounded = constraints.hasBoundedWidth,
                paddingPx = horizontalPadding,
            )
        val innerMaxHeight =
            innerMeasureMax(
                outerMax = constraints.maxHeight,
                hasBounded = constraints.hasBoundedHeight,
                paddingPx = verticalPadding,
            )
        val innerConstraints =
            constraints.copy(
                minWidth = 0,
                minHeight = 0,
                maxWidth = innerMaxWidth,
                maxHeight = innerMaxHeight,
            )

        val availableMain =
            if (isVertical) {
                availableMainAxisSpace(
                    outerMax = constraints.maxHeight,
                    hasBounded = constraints.hasBoundedHeight,
                    paddingPx = verticalPadding,
                )
            } else {
                availableMainAxisSpace(
                    outerMax = constraints.maxWidth,
                    hasBounded = constraints.hasBoundedWidth,
                    paddingPx = horizontalPadding,
                )
            }
        if (items.isEmpty()) {
            val w =
                resolveDisplayPriorityLayoutSize(
                    contentPx = 0,
                    paddingPx = horizontalPadding,
                    min = constraints.minWidth,
                    max = constraints.maxWidth,
                    hasBounded = constraints.hasBoundedWidth,
                )
            val h =
                resolveDisplayPriorityLayoutSize(
                    contentPx = 0,
                    paddingPx = verticalPadding,
                    min = constraints.minHeight,
                    max = constraints.maxHeight,
                    hasBounded = constraints.hasBoundedHeight,
                )
            return@SubcomposeLayout layout(w, h) {}
        }

        val mainSizeByIndex = mutableMapOf<Int, Int>()
        val placeableMap = mutableMapOf<Int, Placeable>()
        val measurementMap = linkedMapOf<Int, MutableList<Int>>()

        items.forEachIndexed { index, itemData ->
            val p = itemData.priority
            if (!p.isFinite()) {
                onInvalidPriority?.invoke(index, p)
                return@forEachIndexed
            }

            val groupKey = displayPriorityGroupKey(p)

            val measurables =
                subcompose(DisplayPrioritySlot(index = index, layoutGeneration = layoutGeneration)) {
                    Box { itemData.content() }
                }

            if (measurables.isNotEmpty()) {
                val placeable = measurables.first().measure(innerConstraints)
                placeableMap[index] = placeable

                val mainSize =
                    if (isVertical) placeable.height else placeable.width
                mainSizeByIndex[index] = mainSize

                measurementMap.getOrPut(groupKey) { mutableListOf() }.add(index)
            }
        }

        val groupsDescending =
            measurementMap.entries
                .sortedByDescending { it.key }
                .map { (groupKey, indices) ->
                    DisplayPriorityGroup(groupKey = groupKey, indices = indices)
                }

        val visibleIndices =
            computeVisibleIndicesByPrefixGroups(
                groupsDescending = groupsDescending,
                mainSizeByIndex = mainSizeByIndex,
                availableMain = availableMain,
                spacingPx = spacingPx,
            )

        val orderedPlaceables =
            items.indices
                .asSequence()
                .filter { it in visibleIndices }
                .mapNotNull { idx -> placeableMap[idx]?.let { idx to it } }
                .sortedBy { it.first }
                .toList()

        val totalMain =
            computePlacedMainSize(visibleIndices, mainSizeByIndex, spacingPx)
        val hasVisibleItems = visibleIndices.isNotEmpty()

        if (isVertical) {
            val maxCross =
                reportedDisplayPriorityContentSize(
                    measuredContentPx = orderedPlaceables.maxOfOrNull { it.second.width } ?: 0,
                    hasVisibleItems = hasVisibleItems,
                )
            val reportMain =
                reportedDisplayPriorityContentSize(
                    measuredContentPx = totalMain,
                    hasVisibleItems = hasVisibleItems,
                )

            val layoutWidth =
                resolveDisplayPriorityLayoutSize(
                    contentPx = maxCross,
                    paddingPx = horizontalPadding,
                    min = constraints.minWidth,
                    max = constraints.maxWidth,
                    hasBounded = constraints.hasBoundedWidth,
                )
            val layoutHeight =
                resolveDisplayPriorityLayoutSize(
                    contentPx = reportMain,
                    paddingPx = verticalPadding,
                    min = constraints.minHeight,
                    max = constraints.maxHeight,
                    hasBounded = constraints.hasBoundedHeight,
                )

            layout(layoutWidth, layoutHeight) {
                var mainPos = paddingTop
                orderedPlaceables.forEachIndexed { i, (_, placeable) ->
                    placeable.place(paddingLeft, mainPos)
                    mainPos += placeable.height
                    if (i < orderedPlaceables.lastIndex) {
                        mainPos += spacingPx
                    }
                }
            }
        } else {
            val maxCross =
                reportedDisplayPriorityContentSize(
                    measuredContentPx = orderedPlaceables.maxOfOrNull { it.second.height } ?: 0,
                    hasVisibleItems = hasVisibleItems,
                )
            val reportMain =
                reportedDisplayPriorityContentSize(
                    measuredContentPx = totalMain,
                    hasVisibleItems = hasVisibleItems,
                )

            val layoutWidth =
                resolveDisplayPriorityLayoutSize(
                    contentPx = reportMain,
                    paddingPx = horizontalPadding,
                    min = constraints.minWidth,
                    max = constraints.maxWidth,
                    hasBounded = constraints.hasBoundedWidth,
                )
            val layoutHeight =
                resolveDisplayPriorityLayoutSize(
                    contentPx = maxCross,
                    paddingPx = verticalPadding,
                    min = constraints.minHeight,
                    max = constraints.maxHeight,
                    hasBounded = constraints.hasBoundedHeight,
                )

            layout(layoutWidth, layoutHeight) {
                when (layoutDirection) {
                    LayoutDirection.Ltr -> {
                        var mainPos = paddingLeft
                        orderedPlaceables.forEachIndexed { i, (_, placeable) ->
                            placeable.place(mainPos, paddingTop)
                            mainPos += placeable.width
                            if (i < orderedPlaceables.lastIndex) {
                                mainPos += spacingPx
                            }
                        }
                    }
                    LayoutDirection.Rtl -> {
                        var mainPos = layoutWidth - paddingRight
                        orderedPlaceables.forEachIndexed { i, (_, placeable) ->
                            mainPos -= placeable.width
                            placeable.place(mainPos, paddingTop)
                            if (i < orderedPlaceables.lastIndex) {
                                mainPos -= spacingPx
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

/** DSL for registering prioritized children (higher value = higher priority; decimals supported; group key via [displayPriorityGroupKey]). */
interface DisplayPriorityScope {
    @Composable
    fun item(priority: Float = 1f, content: @Composable () -> Unit)

    @Composable
    fun item(priority: Int, content: @Composable () -> Unit) {
        item(priority.toFloat(), content)
    }
}

class DisplayPriorityScopeImpl : DisplayPriorityScope {
    val items = mutableListOf<PriorityItemData>()

    @Composable
    override fun item(priority: Float, content: @Composable () -> Unit) {
        items.add(PriorityItemData(priority, content))
    }
}

data class PriorityItemData(
    val priority: Float,
    val content: @Composable () -> Unit,
)
