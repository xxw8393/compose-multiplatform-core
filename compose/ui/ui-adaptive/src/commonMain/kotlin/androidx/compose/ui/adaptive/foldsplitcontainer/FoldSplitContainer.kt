/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.foldsplitcontainer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.adaptive.foldcrease.FoldCreaseArea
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
import androidx.compose.ui.adaptive.folderstack.AutoHalfFoldOrientationEffect
import androidx.compose.ui.adaptive.screenorientation.rememberScreenOrientationInfo
import androidx.compose.ui.adaptive.window.getWindowStatus
import androidx.compose.ui.adaptive.window.WindowStatusType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.OnPlacedModifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeMeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

enum class FoldSplitLayoutMode {
    FOLDED,
    EXPANDED,
    HOVERING
}

data class HoverModeStatus(
    val foldStatus: FoldState = FoldState.FOLD_STATUS_FOLDED,
    val isHoverMode: Boolean = false,
    val appRotation: Int = 0,
    val windowStatusType: WindowStatusType = WindowStatusType.UNDEFINED,
)

internal data class RegionPlacement(
    val x: Int = 0,
    val y: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
)

internal data class LayoutPlacements(
    val primary: RegionPlacement,
    val secondary: RegionPlacement,
    val extra: RegionPlacement = RegionPlacement(),
    val extra2: RegionPlacement = RegionPlacement(),
    val layoutWidth: Int,
    val layoutHeight: Int,
)

private data class ContainerGeometry(val offsetInHostPx: IntOffset, val sizePx: IntSize)

private const val HOVER_EXIT_CONFIRM_MS = 450L

private fun lerpInt(a: Int, b: Int, t: Float): Int = (a + (b - a) * t).toInt()

private fun lerpPlacement(from: RegionPlacement, to: RegionPlacement, t: Float): RegionPlacement {
    return RegionPlacement(
        x = lerpInt(from.x, to.x, t),
        y = lerpInt(from.y, to.y, t),
        width = lerpInt(from.width, to.width, t),
        height = lerpInt(from.height, to.height, t),
    )
}

internal fun interpolatePlacements(from: LayoutPlacements, to: LayoutPlacements, progress: Float): LayoutPlacements {
    return LayoutPlacements(
        primary = lerpPlacement(from.primary, to.primary, progress),
        secondary = lerpPlacement(from.secondary, to.secondary, progress),
        extra = lerpPlacement(from.extra, to.extra, progress),
        extra2 = lerpPlacement(from.extra2, to.extra2, progress),
        layoutWidth = lerpInt(from.layoutWidth, to.layoutWidth, progress),
        layoutHeight = lerpInt(from.layoutHeight, to.layoutHeight, progress),
    )
}

private fun FoldSplitEasing.toEasing(): androidx.compose.animation.core.Easing = when (this) {
    FoldSplitEasing.LINEAR -> LinearEasing
    FoldSplitEasing.EASE_IN -> EaseIn
    FoldSplitEasing.EASE_OUT -> EaseOut
    FoldSplitEasing.EASE_IN_OUT -> EaseInOut
    FoldSplitEasing.FAST_OUT_SLOW_IN -> FastOutSlowInEasing
    FoldSplitEasing.FAST_OUT_LINEAR_IN -> FastOutLinearInEasing
    FoldSplitEasing.LINEAR_OUT_SLOW_IN -> LinearOutSlowInEasing
    FoldSplitEasing.SPRING -> FastOutSlowInEasing
}

internal fun FoldSplitContainerAnimationSpec.toAnimationSpec(): androidx.compose.animation.core.FiniteAnimationSpec<Float> {
    return if (easing == FoldSplitEasing.SPRING) {
        spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        )
    } else {
        tween(
            durationMillis = durationMillis,
            delayMillis = delayMillis,
            easing = easing.toEasing(),
        )
    }
}

private fun computeVerticalSplit(ratio: Float, totalHeight: Int): Int {
    val primaryRatio = 1.0f / (1.0f + ratio)
    return (totalHeight * primaryRatio).toInt()
}

private fun computeHorizontalSplit(ratio: Float, totalWidth: Int): Int {
    val mainRatio = 1.0f / (1.0f + ratio)
    return (totalWidth * (1.0f - mainRatio)).toInt()
}

private fun determineLayoutMode(
    totalWidthPx: Int,
    foldThresholdWidthPx: Int,
    canHover: Boolean,
): FoldSplitLayoutMode {
    if (canHover) return FoldSplitLayoutMode.HOVERING
    return if (totalWidthPx > foldThresholdWidthPx) FoldSplitLayoutMode.EXPANDED
        else FoldSplitLayoutMode.FOLDED
}

private fun Density.calculateFoldedPlacements(
    totalWidth: Int,
    totalHeight: Int,
    layoutOptions: FoldSplitContainerLayoutOptions,
): LayoutPlacements {
    val foldedOpts = layoutOptions.foldedLayoutOptions
    val minPrimaryHeightPx = layoutOptions.minPrimaryViewportHeight.roundToPx()
    val minSecondaryHeightPx = layoutOptions.minSecondaryViewportHeight.roundToPx()

    var primaryHeight: Int

    if (layoutOptions.primaryFoldWidth > 0.dp && layoutOptions.secondaryFoldWidth > 0.dp) {
        val primaryFoldHeightPx = layoutOptions.primaryFoldWidth.roundToPx()
        val secondaryFoldHeightPx = layoutOptions.secondaryFoldWidth.roundToPx()
        val totalFoldHeight = primaryFoldHeightPx + secondaryFoldHeightPx

        if (totalFoldHeight <= totalHeight) {
            primaryHeight = computeVerticalSplit(foldedOpts.verticalSplitRatio, totalHeight)
            primaryHeight = min(primaryFoldHeightPx, primaryHeight)
        } else {
            val scale = totalHeight.toFloat() / totalFoldHeight.toFloat()
            primaryHeight = (primaryFoldHeightPx * scale).toInt()
        }
    } else {
        primaryHeight = computeVerticalSplit(foldedOpts.verticalSplitRatio, totalHeight)
        primaryHeight = min(primaryHeight, max(minPrimaryHeightPx, totalHeight - minSecondaryHeightPx))
    }

    var secondaryHeight = totalHeight - primaryHeight

    if (primaryHeight < minPrimaryHeightPx) {
        primaryHeight = minPrimaryHeightPx
        secondaryHeight = totalHeight - primaryHeight
    }

    if (secondaryHeight < minSecondaryHeightPx) {
        secondaryHeight = minSecondaryHeightPx
        primaryHeight = totalHeight - secondaryHeight
    }

    primaryHeight = max(0, primaryHeight)
    secondaryHeight = max(0, totalHeight - primaryHeight)

    return LayoutPlacements(
        primary = RegionPlacement(0, 0, totalWidth, primaryHeight),
        secondary = RegionPlacement(0, primaryHeight, totalWidth, secondaryHeight),
        layoutWidth = totalWidth,
        layoutHeight = totalHeight,
    )
}

private fun Density.calculateExpandedPlacements(
    totalWidth: Int,
    totalHeight: Int,
    layoutOptions: FoldSplitContainerLayoutOptions,
): LayoutPlacements {
    val expandedOpts = layoutOptions.expandedLayoutOptions
    val minExtraWidthPx = layoutOptions.minExtraViewportHeight.roundToPx()

    var extraWidth: Int = if (layoutOptions.extraFoldWidth > 0.dp) {
        layoutOptions.extraFoldWidth.roundToPx()
    } else {
        val calculated = computeHorizontalSplit(expandedOpts.horizontalSplitRatio, totalWidth)
        max(minExtraWidthPx, calculated)
    }

    val minLeftWidthPx = min(
        layoutOptions.minPrimaryViewportHeight.roundToPx(),
        layoutOptions.minSecondaryViewportHeight.roundToPx()
    )

    val leftColumnWidth = totalWidth - extraWidth
    if (leftColumnWidth < minLeftWidthPx && extraWidth > minExtraWidthPx) {
        extraWidth = max(minExtraWidthPx, totalWidth - minLeftWidthPx)
    }

    val adjustedLeftColumnWidth = max(0, totalWidth - extraWidth)
    val primaryHeight = computeVerticalSplit(expandedOpts.verticalSplitRatio, totalHeight)
    val secondaryHeight = totalHeight - primaryHeight

    val extraHeight = if (expandedOpts.isExtraRegionPerpendicular) totalHeight else primaryHeight
    val extraYOffset = if (expandedOpts.isExtraRegionPerpendicular ||
        expandedOpts.extraRegionPosition == ExtraRegionPosition.TOP) 0 else primaryHeight

    return LayoutPlacements(
        primary = RegionPlacement(0, 0, adjustedLeftColumnWidth, primaryHeight),
        secondary = RegionPlacement(0, primaryHeight, adjustedLeftColumnWidth, secondaryHeight),
        extra = RegionPlacement(adjustedLeftColumnWidth, extraYOffset, extraWidth, extraHeight),
        layoutWidth = totalWidth,
        layoutHeight = totalHeight,
    )
}

private fun Density.calculateHoveringPlacements(
    totalWidth: Int,
    totalHeight: Int,
    layoutOptions: FoldSplitContainerLayoutOptions,
    crease: LocalHorizontalCrease,
): LayoutPlacements {
    val hoverOpts = layoutOptions.hoverModeLayoutOptions
    val creaseTopPx = crease.topPx
    val creaseBottomPx = crease.bottomPx

    if (creaseTopPx <= 0 || creaseBottomPx >= totalHeight || creaseTopPx >= totalHeight) {
        return calculateExpandedPlacements(totalWidth, totalHeight, layoutOptions)
    }

    val avoidancePx = layoutOptions.creaseAvoidancePadding.roundToPx()
    val upperAreaHeight = max(0, creaseTopPx - avoidancePx)
    val lowerAreaTop = creaseBottomPx + avoidancePx
    val lowerAreaHeight = max(0, totalHeight - lowerAreaTop)

    val showExtra = hoverOpts.showExtraRegion

    if (showExtra) {
        val minExtraWidthPx = layoutOptions.minExtraViewportHeight.roundToPx()

        val extraWidth: Int = if (layoutOptions.extraFoldWidth > 0.dp) {
            layoutOptions.extraFoldWidth.roundToPx()
        } else {
            val calculated = computeHorizontalSplit(hoverOpts.horizontalSplitRatio, totalWidth)
            max(minExtraWidthPx, calculated)
        }

        val leftColumnWidth = max(0, totalWidth - extraWidth)

        return LayoutPlacements(
            primary = RegionPlacement(0, 0, leftColumnWidth, upperAreaHeight),
            secondary = RegionPlacement(0, lowerAreaTop, leftColumnWidth, lowerAreaHeight),
            extra = RegionPlacement(leftColumnWidth, 0, extraWidth, upperAreaHeight),
            extra2 = RegionPlacement(leftColumnWidth, lowerAreaTop, extraWidth, lowerAreaHeight),
            layoutWidth = totalWidth,
            layoutHeight = totalHeight,
        )
    } else {
        return LayoutPlacements(
            primary = RegionPlacement(0, 0, totalWidth, upperAreaHeight),
            secondary = RegionPlacement(0, lowerAreaTop, totalWidth, lowerAreaHeight),
            layoutWidth = totalWidth,
            layoutHeight = totalHeight,
        )
    }
}

internal fun Density.calculatePlacements(
    layoutMode: FoldSplitLayoutMode,
    totalWidth: Int,
    totalHeight: Int,
    layoutOptions: FoldSplitContainerLayoutOptions,
    crease: LocalHorizontalCrease?,
): LayoutPlacements {
    return when (layoutMode) {
        FoldSplitLayoutMode.FOLDED -> calculateFoldedPlacements(totalWidth, totalHeight, layoutOptions)
        FoldSplitLayoutMode.EXPANDED -> calculateExpandedPlacements(totalWidth, totalHeight, layoutOptions)
        FoldSplitLayoutMode.HOVERING -> if (crease != null) {
            calculateHoveringPlacements(totalWidth, totalHeight, layoutOptions, crease)
        } else calculateExpandedPlacements(totalWidth, totalHeight, layoutOptions)
    }
}

private fun SubcomposeMeasureScope.createMeasureResultFromPlacements(
    placements: LayoutPlacements,
    constraints: Constraints,
    primaryContent: @Composable () -> Unit,
    secondaryContent: @Composable () -> Unit,
    extraContent: @Composable () -> Unit,
): MeasureResult {
    val primaryPlaceable = subcompose("primary", primaryContent)
        .firstOrNull()
        ?.measure(Constraints.fixed(max(0, placements.primary.width), max(0, placements.primary.height)))
    val secondaryPlaceable = subcompose("secondary", secondaryContent)
        .firstOrNull()
        ?.measure(Constraints.fixed(max(0, placements.secondary.width), max(0, placements.secondary.height)))

    val extraVisible = placements.extra.width > 0 && placements.extra.height > 0
    val extra2Visible = placements.extra2.width > 0 && placements.extra2.height > 0

    val extraPlaceable = if (extraVisible) {
        subcompose("extra", extraContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(placements.extra.width, placements.extra.height))
    } else {
        subcompose("extra_hidden", extraContent)
        null
    }

    val extra2Placeable = if (extra2Visible) {
        subcompose("extra2", extraContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(placements.extra2.width, placements.extra2.height))
    } else null

    val layoutWidth = max(constraints.minWidth, placements.layoutWidth)
    val layoutHeight = max(constraints.minHeight, placements.layoutHeight)

    return layout(layoutWidth, layoutHeight) {
        primaryPlaceable?.place(placements.primary.x, placements.primary.y)
        secondaryPlaceable?.place(placements.secondary.x, placements.secondary.y)
        extraPlaceable?.place(placements.extra.x, placements.extra.y)
        extra2Placeable?.place(placements.extra2.x, placements.extra2.y)
    }
}

@OptIn(InternalComposeApi::class)
@Composable
fun FoldSplitContainer(
    modifier: Modifier = Modifier,
    layoutOptions: FoldSplitContainerLayoutOptions = FoldSplitContainerLayoutOptions(),
    animationSpec: FoldSplitContainerAnimationSpec? = null,
    autoHalfFold: Boolean = true,
    onHoverStatusChange: ((HoverModeStatus) -> Unit)? = null,
    primaryContent: @Composable () -> Unit,
    secondaryContent: @Composable () -> Unit,
    extraContent: @Composable () -> Unit = {},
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
    val minUpperPx = with(density) { layoutOptions.minPrimaryViewportHeight.roundToPx() }
    val minLowerPx = with(density) { layoutOptions.minSecondaryViewportHeight.roundToPx() }
    val avoidancePx = with(density) { layoutOptions.creaseAvoidancePadding.roundToPx() }
    val creaseGeometry = HorizontalCreaseGeometry(
        containerOrigin, containerGeometry.value?.sizePx, hostDisplayOriginPx,
        displaySizePx, screenOrientationInfo.rotationDegrees, density.density,
        minUpperPx, minLowerPx, avoidancePx,
    )
    val localCrease = containerGeometry.value?.let { geometry ->
        with(density) {
            resolveHorizontalCrease(
                foldCreaseArea, containerOrigin, geometry.sizePx,
                minUpperPx, minLowerPx, avoidancePx,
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
            delay(HOVER_EXIT_CONFIRM_MS)
            hoverLatched.value = false
        } else if (canHover) {
            hoverLatched.value = true
        }
    }

    AutoHalfFoldOrientationEffect(
        autoHalfFold = autoHalfFold,
        foldState = foldCreaseArea.state,
    )

    val appRotation = screenOrientationInfo.rotationDegrees

    val isHoverMode = hoverLatched.value && hoverCrease != null
    val windowStatusType = getWindowStatus()

    if (onHoverStatusChange != null) {
        val previousHoverMode = remember { mutableStateOf(isHoverMode) }
        val previousFoldStatus = remember { mutableStateOf(foldCreaseArea.state) }
        if (previousHoverMode.value != isHoverMode ||
            previousFoldStatus.value != foldCreaseArea.state
        ) {
            previousHoverMode.value = isHoverMode
            previousFoldStatus.value = foldCreaseArea.state
            SideEffect {
                onHoverStatusChange(
                    HoverModeStatus(
                        foldStatus = foldCreaseArea.state,
                        isHoverMode = isHoverMode,
                        appRotation = appRotation,
                        windowStatusType = windowStatusType,
                    )
                )
            }
        }
    }

    val animatable = remember { Animatable(1f) }
    val coroutineScope = rememberCoroutineScope()
    val animFromMode = remember { mutableStateOf<FoldSplitLayoutMode?>(null) }
    val animTargetMode = remember { mutableStateOf<FoldSplitLayoutMode?>(null) }
    val lastMeasuredLayoutMode = remember { mutableStateOf<FoldSplitLayoutMode?>(null) }
    val animationPending = remember { mutableStateOf(false) }
    val layoutCrease = retainedHorizontalCrease(
        localCrease, cachedCrease.value, creaseGeometry, foldCreaseArea.state,
        isHoverMode || (animationSpec != null && animFromMode.value == FoldSplitLayoutMode.HOVERING),
    )

    val positionModifier = Modifier.then(object : OnPlacedModifier {
        override fun onPlaced(coordinates: LayoutCoordinates) {
            // localToRoot: offset within the Compose host (localToWindow would add the host's
            // positionInWindow again — hostDisplayOriginPx already contains it once).
            val posInHost = coordinates.localToRoot(Offset.Zero)
            val geometry = ContainerGeometry(
                IntOffset(posInHost.x.toInt(), posInHost.y.toInt()), coordinates.size,
            )
            if (containerGeometry.value != geometry) {
                containerGeometry.value = geometry
            }
        }
    })

    SubcomposeLayout(modifier = modifier.then(positionModifier)) { constraints ->
        val totalWidth = constraints.maxWidth
        val totalHeight = constraints.maxHeight

        if (totalWidth == Constraints.Infinity || totalHeight == Constraints.Infinity) {
            val primaryPlaceable = subcompose("primary", primaryContent)
                .firstOrNull()
                ?.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val secondaryPlaceable = subcompose("secondary", secondaryContent)
                .firstOrNull()
                ?.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val extraPlaceable = subcompose("extra", extraContent)
                .firstOrNull()
                ?.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val primaryHeight = primaryPlaceable?.height ?: 0
            val secondaryHeight = secondaryPlaceable?.height ?: 0
            val contentMaxWidth = max(
                primaryPlaceable?.width ?: 0,
                max(secondaryPlaceable?.width ?: 0, extraPlaceable?.width ?: 0)
            )
            val layoutWidth = max(constraints.minWidth, contentMaxWidth)
            val layoutHeight = max(constraints.minHeight, primaryHeight + secondaryHeight + (extraPlaceable?.height ?: 0))
            return@SubcomposeLayout layout(layoutWidth, layoutHeight) {
                primaryPlaceable?.place(0, 0)
                secondaryPlaceable?.place(0, primaryHeight)
                extraPlaceable?.place(0, primaryHeight + secondaryHeight)
            }
        }

        val foldThresholdWidthPx = layoutOptions.foldThresholdWidth.roundToPx()
        val layoutMode = determineLayoutMode(totalWidth, foldThresholdWidthPx, isHoverMode)

        if (animFromMode.value == null) {
            animFromMode.value = layoutMode
            lastMeasuredLayoutMode.value = layoutMode
        }

        if (lastMeasuredLayoutMode.value != layoutMode && animationSpec != null) {
            val currentSpec = animationSpec
            lastMeasuredLayoutMode.value = layoutMode
            animTargetMode.value = layoutMode
            animationPending.value = true
            coroutineScope.launch {
                animatable.snapTo(0f)
                animationPending.value = false
                val result = animatable.animateTo(
                    1f,
                    animationSpec = currentSpec.toAnimationSpec()
                )
                if (result.endReason == AnimationEndReason.Finished) {
                    animFromMode.value = animTargetMode.value
                    currentSpec.onFinish?.invoke()
                }
            }
        } else if (lastMeasuredLayoutMode.value != layoutMode) {
            lastMeasuredLayoutMode.value = layoutMode
            animFromMode.value = layoutMode
        }

        val targetPlacements = calculatePlacements(
            layoutMode, totalWidth, totalHeight, layoutOptions, layoutCrease
        )

        val progress = if (animationPending.value) 0f else animatable.value
        val fromMode = animFromMode.value

        val finalPlacements = if (animationSpec != null && progress < 1f && fromMode != null && fromMode != layoutMode) {
            val fromPlacements = calculatePlacements(
                fromMode, totalWidth, totalHeight, layoutOptions, layoutCrease
            )
            interpolatePlacements(fromPlacements, targetPlacements, progress)
        } else {
            targetPlacements
        }

        createMeasureResultFromPlacements(
            finalPlacements, constraints, primaryContent, secondaryContent, extraContent
        )
    }
}

private fun SubcomposeMeasureScope.subcomposeFolded(
    totalWidth: Int,
    totalHeight: Int,
    constraints: Constraints,
    layoutOptions: FoldSplitContainerLayoutOptions,
    primaryContent: @Composable () -> Unit,
    secondaryContent: @Composable () -> Unit,
): MeasureResult {
    val foldedOpts = layoutOptions.foldedLayoutOptions
    val minPrimaryHeightPx = layoutOptions.minPrimaryViewportHeight.roundToPx()
    val minSecondaryHeightPx = layoutOptions.minSecondaryViewportHeight.roundToPx()

    var primaryHeight: Int

    if (layoutOptions.primaryFoldWidth > 0.dp && layoutOptions.secondaryFoldWidth > 0.dp) {
        val primaryFoldHeightPx = layoutOptions.primaryFoldWidth.roundToPx()
        val secondaryFoldHeightPx = layoutOptions.secondaryFoldWidth.roundToPx()
        val totalFoldHeight = primaryFoldHeightPx + secondaryFoldHeightPx

        if (totalFoldHeight <= totalHeight) {
            primaryHeight = computeVerticalSplit(foldedOpts.verticalSplitRatio, totalHeight)
            primaryHeight = min(primaryFoldHeightPx, primaryHeight)
        } else {
            val scale = totalHeight.toFloat() / totalFoldHeight.toFloat()
            primaryHeight = (primaryFoldHeightPx * scale).toInt()
        }
    } else {
        primaryHeight = computeVerticalSplit(foldedOpts.verticalSplitRatio, totalHeight)
        primaryHeight = min(primaryHeight, max(minPrimaryHeightPx, totalHeight - minSecondaryHeightPx))
    }

    var secondaryHeight = totalHeight - primaryHeight

    if (primaryHeight < minPrimaryHeightPx) {
        primaryHeight = minPrimaryHeightPx
        secondaryHeight = totalHeight - primaryHeight
    }

    if (secondaryHeight < minSecondaryHeightPx) {
        secondaryHeight = minSecondaryHeightPx
        primaryHeight = totalHeight - secondaryHeight
    }

    primaryHeight = max(0, primaryHeight)
    secondaryHeight = max(0, totalHeight - primaryHeight)

    val primaryPlaceable = subcompose("primary", primaryContent)
        .firstOrNull()
        ?.measure(Constraints.fixed(totalWidth, primaryHeight))
    val secondaryPlaceable = subcompose("secondary", secondaryContent)
        .firstOrNull()
        ?.measure(Constraints.fixed(totalWidth, secondaryHeight))

    val layoutWidth = max(constraints.minWidth, totalWidth)
    val layoutHeight = max(constraints.minHeight, totalHeight)

    return layout(layoutWidth, layoutHeight) {
        primaryPlaceable?.place(0, 0)
        secondaryPlaceable?.place(0, primaryHeight)
    }
}

private fun SubcomposeMeasureScope.subcomposeExpanded(
    totalWidth: Int,
    totalHeight: Int,
    constraints: Constraints,
    layoutOptions: FoldSplitContainerLayoutOptions,
    primaryContent: @Composable () -> Unit,
    secondaryContent: @Composable () -> Unit,
    extraContent: @Composable () -> Unit,
): MeasureResult {
    val expandedOpts = layoutOptions.expandedLayoutOptions
    val minExtraWidthPx = layoutOptions.minExtraViewportHeight.roundToPx()

    var extraWidth: Int = if (layoutOptions.extraFoldWidth > 0.dp) {
        layoutOptions.extraFoldWidth.roundToPx()
    } else {
        val calculated = computeHorizontalSplit(expandedOpts.horizontalSplitRatio, totalWidth)
        max(minExtraWidthPx, calculated)
    }

    val minLeftWidthPx = min(
        layoutOptions.minPrimaryViewportHeight.roundToPx(),
        layoutOptions.minSecondaryViewportHeight.roundToPx()
    )

    val leftColumnWidth = totalWidth - extraWidth
    if (leftColumnWidth < minLeftWidthPx && extraWidth > minExtraWidthPx) {
        extraWidth = max(minExtraWidthPx, totalWidth - minLeftWidthPx)
    }

    val adjustedLeftColumnWidth = max(0, totalWidth - extraWidth)
    val primaryHeight = computeVerticalSplit(expandedOpts.verticalSplitRatio, totalHeight)
    val secondaryHeight = totalHeight - primaryHeight

    val primaryPlaceable = subcompose("primary", primaryContent)
        .firstOrNull()
        ?.measure(Constraints.fixed(adjustedLeftColumnWidth, primaryHeight))
    val secondaryPlaceable = subcompose("secondary", secondaryContent)
        .firstOrNull()
        ?.measure(Constraints.fixed(adjustedLeftColumnWidth, secondaryHeight))

    val extraHeight = if (expandedOpts.isExtraRegionPerpendicular) totalHeight else primaryHeight
    val extraPlaceable = subcompose("extra", extraContent)
        .firstOrNull()
        ?.measure(Constraints.fixed(extraWidth, extraHeight))

    val layoutWidth = max(constraints.minWidth, totalWidth)
    val layoutHeight = max(constraints.minHeight, totalHeight)

    val extraYOffset = if (expandedOpts.isExtraRegionPerpendicular ||
        expandedOpts.extraRegionPosition == ExtraRegionPosition.TOP) 0 else primaryHeight

    return layout(layoutWidth, layoutHeight) {
        primaryPlaceable?.place(0, 0)
        secondaryPlaceable?.place(0, primaryHeight)
        extraPlaceable?.place(adjustedLeftColumnWidth, extraYOffset)
    }
}

private fun SubcomposeMeasureScope.subcomposeHovering(
    totalWidth: Int,
    totalHeight: Int,
    constraints: Constraints,
    layoutOptions: FoldSplitContainerLayoutOptions,
    foldCreaseArea: FoldCreaseArea,
    containerOffsetYPx: Int,
    primaryContent: @Composable () -> Unit,
    secondaryContent: @Composable () -> Unit,
    extraContent: @Composable () -> Unit,
): MeasureResult {
    val hoverOpts = layoutOptions.hoverModeLayoutOptions
    val crease = foldCreaseArea.firstCrease
    val creaseTopPx = if (crease != null) (crease.top.roundToPx() - containerOffsetYPx).coerceAtLeast(0) else 0
    val creaseHeightPx = if (crease != null) crease.height.roundToPx() else 0
    val creaseBottomPx = creaseTopPx + creaseHeightPx

    if (creaseTopPx <= 0 || creaseBottomPx >= totalHeight || creaseTopPx >= totalHeight) {
        return subcomposeExpanded(
            totalWidth, totalHeight, constraints, layoutOptions,
            primaryContent, secondaryContent, extraContent,
        )
    }

    val avoidancePx = layoutOptions.creaseAvoidancePadding.roundToPx()
    val upperAreaHeight = max(0, creaseTopPx - avoidancePx)
    val lowerAreaTop = creaseBottomPx + avoidancePx
    val lowerAreaHeight = max(0, totalHeight - lowerAreaTop)

    val showExtra = hoverOpts.showExtraRegion

    if (showExtra) {
        val minExtraWidthPx = layoutOptions.minExtraViewportHeight.roundToPx()

        val extraWidth: Int = if (layoutOptions.extraFoldWidth > 0.dp) {
            layoutOptions.extraFoldWidth.roundToPx()
        } else {
            val calculated = computeHorizontalSplit(hoverOpts.horizontalSplitRatio, totalWidth)
            max(minExtraWidthPx, calculated)
        }

        val leftColumnWidth = max(0, totalWidth - extraWidth)

        val primaryPlaceable = subcompose("primary", primaryContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(leftColumnWidth, upperAreaHeight))
        val secondaryPlaceable = subcompose("secondary", secondaryContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(leftColumnWidth, lowerAreaHeight))
        val upperExtraPlaceable = subcompose("upperExtra", extraContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(extraWidth, upperAreaHeight))
        val lowerExtraPlaceable = subcompose("lowerExtra", extraContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(extraWidth, lowerAreaHeight))
        val layoutWidth = max(constraints.minWidth, totalWidth)
        val layoutHeight = max(constraints.minHeight, totalHeight)

        return layout(layoutWidth, layoutHeight) {
            primaryPlaceable?.place(0, 0)
            secondaryPlaceable?.place(0, lowerAreaTop)
            upperExtraPlaceable?.place(leftColumnWidth, 0)
            lowerExtraPlaceable?.place(leftColumnWidth, lowerAreaTop)
        }
    } else {
        val primaryPlaceable = subcompose("primary", primaryContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(totalWidth, upperAreaHeight))
        val secondaryPlaceable = subcompose("secondary", secondaryContent)
            .firstOrNull()
            ?.measure(Constraints.fixed(totalWidth, lowerAreaHeight))
        subcompose("extra_hidden", extraContent)

        val layoutWidth = max(constraints.minWidth, totalWidth)
        val layoutHeight = max(constraints.minHeight, totalHeight)

        return layout(layoutWidth, layoutHeight) {
            primaryPlaceable?.place(0, 0)
            secondaryPlaceable?.place(0, lowerAreaTop)
        }
    }
}
