/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.folderstack

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.LayoutScopeMarker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.adaptive.foldcrease.FoldState
import androidx.compose.ui.adaptive.foldcrease.CachedHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.HorizontalCreaseGeometry
import androidx.compose.ui.adaptive.foldcrease.LocalHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.isHalfFolded
import androidx.compose.ui.adaptive.foldcrease.rememberFoldCreaseArea
import androidx.compose.ui.adaptive.foldcrease.rememberFoldDisplayOriginPx
import androidx.compose.ui.adaptive.foldcrease.rememberFoldDisplaySizePx
import androidx.compose.ui.adaptive.foldcrease.resolveHorizontalCrease
import androidx.compose.ui.adaptive.foldcrease.retainedHorizontalCrease
import androidx.compose.ui.adaptive.screenorientation.rememberScreenOrientationInfo
import androidx.compose.ui.adaptive.window.getWindowStatus
import androidx.compose.ui.adaptive.window.WindowStatusType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ParentDataModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.debugInspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Require a stable half-fold posture before entering hover/split layout.
 * Filters out the initial small-range fold adjustments around the hinge.
 */
private const val SPLIT_ENTRY_CONFIRM_MS = 280L

/**
 * Require a stable fully-expanded or fully-folded posture before leaving hover layout.
 * Filters out small-range fold adjustments after hover is already latched.
 */
private const val SPLIT_EXIT_CONFIRM_MS = 450L

private data class ContainerGeometry(val offsetInHostPx: IntOffset, val sizePx: IntSize)

data class FolderStackOptions(
    val upperItems: Set<String> = emptySet()
)

data class FoldStateChangeInfo(
    val foldStatus: FoldState = FoldState.FOLD_STATUS_UNKNOWN,
)

data class HoverStatusChangeInfo(
    val foldStatus: FoldState = FoldState.FOLD_STATUS_UNKNOWN,
    val isHoverMode: Boolean = false,
    val appRotation: Int = 0,
    val windowStatusType: WindowStatusType = WindowStatusType.UNDEFINED,
)

@OptIn(InternalComposeApi::class)
@Composable
fun FolderStack(
    modifier: Modifier = Modifier,
    options: FolderStackOptions = FolderStackOptions(),
    contentAlignment: Alignment = Alignment.TopStart,
    propagateMinConstraints: Boolean = false,
    autoHalfFold: Boolean = true,
    enableAnimation: Boolean = true,
    onFolderStateChange: ((FoldStateChangeInfo) -> Unit)? = null,
    onHoverStatusChange: ((HoverStatusChangeInfo) -> Unit)? = null,
    content: @Composable FolderStackScope.() -> Unit,
) {
    val foldCreaseArea = rememberFoldCreaseArea()
    val hostDisplayOriginPx = rememberFoldDisplayOriginPx()
    val displaySizePx = rememberFoldDisplaySizePx()
    val screenOrientationInfo = rememberScreenOrientationInfo()
    val containerGeometry = remember { mutableStateOf<ContainerGeometry?>(null) }
    val containerOrigin = containerGeometry.value?.let { geometry ->
        hostDisplayOriginPx?.plus(geometry.offsetInHostPx)
    }
    val density = LocalDensity.current
    val minPaneHeightPx = with(density) { 48.dp.roundToPx() }
    val creaseGeometry = HorizontalCreaseGeometry(
        containerOrigin, containerGeometry.value?.sizePx, hostDisplayOriginPx,
        displaySizePx, screenOrientationInfo.rotationDegrees, density.density,
        minPaneHeightPx, minPaneHeightPx, 0,
    )
    val localCrease = containerGeometry.value?.let { geometry ->
        with(density) {
            resolveHorizontalCrease(
                foldCreaseArea, containerOrigin, geometry.sizePx,
                minPaneHeightPx, minPaneHeightPx,
                rotationDegrees = screenOrientationInfo.rotationDegrees,
                displaySizePx = displaySizePx,
            )
        }
    }
    val canHover = foldCreaseArea.state.isHalfFolded() && localCrease != null

    val hoverLatched = remember { mutableStateOf(false) }
    val cachedCrease = remember { mutableStateOf<CachedHorizontalCrease?>(null) }
    if (canHover && localCrease != null) {
        cachedCrease.value = CachedHorizontalCrease(creaseGeometry, localCrease, foldCreaseArea.state)
    }
    val hoverCrease = retainedHorizontalCrease(
        localCrease, cachedCrease.value, creaseGeometry, foldCreaseArea.state, hoverLatched.value,
    )

    LaunchedEffect(foldCreaseArea.state, canHover) {
        if (hoverLatched.value) {
            if (canHover) return@LaunchedEffect
            delay(SPLIT_EXIT_CONFIRM_MS)
            hoverLatched.value = false
            return@LaunchedEffect
        }

        if (!canHover) return@LaunchedEffect
        delay(SPLIT_ENTRY_CONFIRM_MS)
        if (canHover) {
            hoverLatched.value = true
        }
    }

    AutoHalfFoldOrientationEffect(
        autoHalfFold = autoHalfFold,
        foldState = foldCreaseArea.state,
    )

    if (onFolderStateChange != null) {
        val previousFoldStatus = remember { mutableStateOf(foldCreaseArea.state) }
        if (previousFoldStatus.value != foldCreaseArea.state) {
            previousFoldStatus.value = foldCreaseArea.state
            SideEffect {
                onFolderStateChange(
                    FoldStateChangeInfo(foldStatus = foldCreaseArea.state)
                )
            }
        }
    }

    val isHoverMode = hoverLatched.value && hoverCrease != null
    val appRotation = screenOrientationInfo.rotationDegrees
    val windowStatusType = getWindowStatus()

    if (onHoverStatusChange != null) {
        val previousHoverMode = remember { mutableStateOf(isHoverMode) }
        val previousHoverFoldStatus = remember { mutableStateOf(foldCreaseArea.state) }
        if (previousHoverMode.value != isHoverMode ||
            previousHoverFoldStatus.value != foldCreaseArea.state
        ) {
            previousHoverMode.value = isHoverMode
            previousHoverFoldStatus.value = foldCreaseArea.state
            SideEffect {
                onHoverStatusChange(
                    HoverStatusChangeInfo(
                        foldStatus = foldCreaseArea.state,
                        isHoverMode = isHoverMode,
                        appRotation = appRotation,
                        windowStatusType = windowStatusType,
                    )
                )
            }
        }
    }

    val shouldSplit = isHoverMode

    val splitProgress = if (enableAnimation) {
        animateFloatAsState(
            targetValue = if (shouldSplit) 1f else 0f,
            animationSpec = tween(durationMillis = 300),
            label = "folderStackSplitProgress",
        ).value
    } else {
        if (shouldSplit) 1f else 0f
    }

    val layoutCrease = retainedHorizontalCrease(
        localCrease, cachedCrease.value, creaseGeometry, foldCreaseArea.state,
        isHoverMode || splitProgress > 0f,
    )
    val measuredProgress = if (layoutCrease != null) splitProgress else 0f
    val measurePolicy = remember(contentAlignment, propagateMinConstraints, options.upperItems, layoutCrease, measuredProgress) {
        FolderStackMeasurePolicy(
            alignment = contentAlignment,
            propagateMinConstraints = propagateMinConstraints,
            upperItems = options.upperItems,
            localCrease = layoutCrease,
            splitProgress = measuredProgress,
        )
    }
    Layout(
        content = { FolderStackScopeInstance.content() },
        measurePolicy = measurePolicy,
        modifier = modifier.onGloballyPositioned { coordinates ->
            // localToRoot: offset within the Compose host (localToWindow would add the host's
            // positionInWindow again — hostDisplayOriginPx already contains it once).
            val position = coordinates.localToRoot(Offset.Zero)
            val geometry = ContainerGeometry(
                IntOffset(position.x.toInt(), position.y.toInt()), coordinates.size,
            )
            if (containerGeometry.value != geometry) containerGeometry.value = geometry
        },
    )
}

@LayoutScopeMarker
@Immutable
interface FolderStackScope {
    @Stable fun Modifier.layoutId(id: String): Modifier
}

internal object FolderStackScopeInstance : FolderStackScope {
    @Stable
    override fun Modifier.layoutId(id: String) =
        this.then(
            FolderStackLayoutIdElement(
                layoutId = id,
                inspectorInfo = debugInspectorInfo {
                    name = "layoutId"
                    value = id
                },
            )
        )
}

internal class FolderStackChildData(
    var layoutId: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FolderStackChildData) return false
        return layoutId == other.layoutId
    }

    override fun hashCode(): Int {
        return layoutId?.hashCode() ?: 0
    }

    override fun toString(): String = "FolderStackChildData(layoutId=$layoutId)"
}

private val Measurable.folderStackChildData: FolderStackChildData?
    get() = parentData as? FolderStackChildData

private class FolderStackLayoutIdElement(
    val layoutId: String,
    val inspectorInfo: InspectorInfo.() -> Unit,
) : ModifierNodeElement<FolderStackLayoutIdNode>() {
    override fun create(): FolderStackLayoutIdNode = FolderStackLayoutIdNode(layoutId)
    override fun update(node: FolderStackLayoutIdNode) { node.layoutId = layoutId }
    override fun InspectorInfo.inspectableProperties() { inspectorInfo() }
    override fun hashCode(): Int = layoutId.hashCode()
    override fun equals(other: Any?): Boolean =
        other is FolderStackLayoutIdElement && layoutId == other.layoutId
}

private class FolderStackLayoutIdNode(var layoutId: String) :
    ParentDataModifierNode, Modifier.Node() {
    override fun Density.modifyParentData(parentData: Any?): Any? {
        val existing = (parentData as? FolderStackChildData) ?: FolderStackChildData()
        existing.layoutId = layoutId
        return existing
    }
}

private data class FoldContext(
    val halfFolded: Boolean,
    val creaseTopPx: Int,
    val creaseBottomPx: Int,
) {
    fun computeChildConstraints(contentConstraints: Constraints, isUpper: Boolean): Constraints {
        if (!halfFolded || creaseTopPx <= 0) return contentConstraints
        return when {
            isUpper -> {
                val upperMaxHeight = minOf(contentConstraints.maxHeight, creaseTopPx)
                val upperMinHeight = minOf(contentConstraints.minHeight, upperMaxHeight)
                contentConstraints.copy(minHeight = upperMinHeight, maxHeight = upperMaxHeight)
            }
            else -> {
                val lowerMaxHeight = maxOf(0, contentConstraints.maxHeight - creaseBottomPx)
                val lowerMinHeight = minOf(contentConstraints.minHeight, lowerMaxHeight)
                contentConstraints.copy(minHeight = lowerMinHeight, maxHeight = lowerMaxHeight)
            }
        }
    }
}

private fun computeFoldContext(
    localCrease: LocalHorizontalCrease?,
    inSplitMode: Boolean,
): FoldContext {
    if (!inSplitMode || localCrease == null) {
        return FoldContext(halfFolded = false, creaseTopPx = 0, creaseBottomPx = 0)
    }
    return FoldContext(true, localCrease.topPx, localCrease.bottomPx)
}

private data class FolderStackMeasurePolicy(
    private val alignment: Alignment,
    private val propagateMinConstraints: Boolean,
    private val upperItems: Set<String>,
    private val localCrease: LocalHorizontalCrease?,
    private val splitProgress: Float,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        if (measurables.isEmpty()) {
            return layout(constraints.minWidth, constraints.minHeight) {}
        }

        val inSplitMode = splitProgress > 0f
        val foldContext = computeFoldContext(localCrease, inSplitMode)
        val contentConstraints =
            if (propagateMinConstraints) constraints else constraints.copyMaxDimensions()

        return measureChildren(measurables, constraints, contentConstraints, foldContext, splitProgress)
    }

    private fun MeasureScope.measureChildren(
        measurables: List<Measurable>,
        constraints: Constraints,
        contentConstraints: Constraints,
        foldContext: FoldContext,
        splitProgress: Float,
    ): MeasureResult {
        val placeables = arrayOfNulls<Placeable>(measurables.size)
        var boxWidth = constraints.minWidth
        var boxHeight = constraints.minHeight

        val shouldUseSplit = splitProgress > 0f && foldContext.creaseTopPx > 0

        if (shouldUseSplit) {
            var maxUpperHeight = 0
            var maxLowerHeight = 0

            measurables.fastForEachIndexed { index, measurable ->
                val layoutId = measurable.folderStackChildData?.layoutId
                val isUpper = layoutId in upperItems
                val childConstraints = foldContext.computeChildConstraints(contentConstraints, isUpper)
                val placeable = measurable.measure(childConstraints)
                placeables[index] = placeable
                boxWidth = max(boxWidth, placeable.width)

                if (isUpper) {
                    maxUpperHeight = max(maxUpperHeight, placeable.height)
                } else {
                    maxLowerHeight = max(maxLowerHeight, placeable.height)
                }
            }

            val splitHeight = max(
                foldContext.creaseBottomPx + maxLowerHeight,
                max(foldContext.creaseTopPx, maxUpperHeight)
            )
            boxHeight = max(boxHeight, splitHeight)
        } else {
            measurables.fastForEachIndexed { index, measurable ->
                val childConstraints = foldContext.computeChildConstraints(contentConstraints, false)
                val placeable = measurable.measure(childConstraints)
                placeables[index] = placeable
                boxWidth = max(boxWidth, placeable.width)
                boxHeight = max(boxHeight, placeable.height)
            }
        }

        return layout(boxWidth, boxHeight) {
            placeables.forEachIndexed { index, placeable ->
                placeable as Placeable
                val measurable = measurables[index]
                val layoutId = measurable.folderStackChildData?.layoutId
                val isUpper = layoutId in upperItems
                placeInFolderStackAnimated(
                    placeable, layoutDirection,
                    boxWidth, boxHeight, alignment, foldContext, isUpper, splitProgress
                )
            }
        }
    }
}

private fun computeStackPosition(
    placeable: Placeable,
    boxWidth: Int,
    boxHeight: Int,
    alignment: Alignment,
    layoutDirection: LayoutDirection,
): IntOffset {
    return alignment.align(
        IntSize(placeable.width, placeable.height),
        IntSize(boxWidth, boxHeight),
        layoutDirection,
    )
}

private fun computeSplitPosition(
    placeable: Placeable,
    boxWidth: Int,
    boxHeight: Int,
    alignment: Alignment,
    layoutDirection: LayoutDirection,
    foldContext: FoldContext,
    isUpper: Boolean,
): IntOffset {
    if (isUpper && foldContext.creaseTopPx > 0) {
        val upperAreaHeight = foldContext.creaseTopPx
        val position = alignment.align(
            IntSize(placeable.width, placeable.height),
            IntSize(boxWidth, upperAreaHeight),
            layoutDirection,
        )
        return IntOffset(
            position.x,
            maxOf(minOf(position.y, upperAreaHeight - placeable.height), 0)
        )
    } else if (foldContext.creaseBottomPx > 0) {
        val lowerAreaHeight = maxOf(0, boxHeight - foldContext.creaseBottomPx)
        if (lowerAreaHeight > 0) {
            val position = alignment.align(
                IntSize(placeable.width, placeable.height),
                IntSize(boxWidth, lowerAreaHeight),
                layoutDirection,
            )
            return IntOffset(
                position.x,
                foldContext.creaseBottomPx + maxOf(
                    minOf(position.y, lowerAreaHeight - placeable.height),
                    0
                )
            )
        } else {
            return alignment.align(
                IntSize(placeable.width, placeable.height),
                IntSize(boxWidth, boxHeight),
                layoutDirection,
            )
        }
    } else {
        return alignment.align(
            IntSize(placeable.width, placeable.height),
            IntSize(boxWidth, boxHeight),
            layoutDirection,
        )
    }
}

private fun Placeable.PlacementScope.placeInFolderStackAnimated(
    placeable: Placeable,
    layoutDirection: LayoutDirection,
    boxWidth: Int,
    boxHeight: Int,
    alignment: Alignment,
    foldContext: FoldContext,
    isUpper: Boolean,
    splitProgress: Float,
) {
    if (splitProgress <= 0f) {
        val position = alignment.align(
            IntSize(placeable.width, placeable.height),
            IntSize(boxWidth, boxHeight),
            layoutDirection,
        )
        placeable.place(position)
    } else if (splitProgress >= 1f) {
        placeInFolderStack(
            placeable, layoutDirection,
            boxWidth, boxHeight, alignment, foldContext, isUpper
        )
    } else {
        val stackPos = computeStackPosition(
            placeable, boxWidth, boxHeight, alignment, layoutDirection
        )
        val splitPos = computeSplitPosition(
            placeable, boxWidth, boxHeight, alignment, layoutDirection, foldContext, isUpper
        )
        val x = (stackPos.x + (splitPos.x - stackPos.x) * splitProgress).roundToInt()
        val y = (stackPos.y + (splitPos.y - stackPos.y) * splitProgress).roundToInt()
        placeable.place(x, y)
    }
}

private fun Placeable.PlacementScope.placeInFolderStack(
    placeable: Placeable,
    layoutDirection: LayoutDirection,
    boxWidth: Int,
    boxHeight: Int,
    defaultAlignment: Alignment,
    foldContext: FoldContext,
    isUpper: Boolean,
) {
    if (foldContext.halfFolded && isUpper && foldContext.creaseTopPx > 0) {
        val upperAreaHeight = foldContext.creaseTopPx
        val position = defaultAlignment.align(
            IntSize(placeable.width, placeable.height),
            IntSize(boxWidth, upperAreaHeight),
            layoutDirection,
        )
        placeable.place(position.x, maxOf(minOf(position.y, upperAreaHeight - placeable.height),
            0
        ))
    } else if (foldContext.halfFolded && foldContext.creaseBottomPx > 0) {
        val lowerAreaHeight = maxOf(0, boxHeight - foldContext.creaseBottomPx)
        if (lowerAreaHeight > 0) {
            val position = defaultAlignment.align(
                IntSize(placeable.width, placeable.height),
                IntSize(boxWidth, lowerAreaHeight),
                layoutDirection,
            )
            placeable.place(position.x, foldContext.creaseBottomPx + maxOf(
                minOf(position.y, lowerAreaHeight - placeable.height),
                0
            ))
        } else {
            val position = defaultAlignment.align(
                IntSize(placeable.width, placeable.height),
                IntSize(boxWidth, boxHeight),
                layoutDirection,
            )
            placeable.place(position)
            return
        }
    } else {
        val position = defaultAlignment.align(
            IntSize(placeable.width, placeable.height),
            IntSize(boxWidth, boxHeight),
            layoutDirection,
        )
        placeable.place(position)
    }
}
