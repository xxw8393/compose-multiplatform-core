/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.foldcrease

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/**
 * Represents the fold state of a foldable device
 */
enum class FoldState(val value: Int) {
    FOLD_STATUS_UNKNOWN(0),
    FOLD_STATUS_EXPANDED(1),
    FOLD_STATUS_FOLDED(2),
    FOLD_STATUS_HALF_FOLDED(3),
    FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED(11),
    FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED(21),
    FOLD_STATUS_FOLDED_WITH_SECOND_EXPANDED(12),
    FOLD_STATUS_FOLDED_WITH_SECOND_HALF_FOLDED(22),
    FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED(13),
    FOLD_STATUS_HALF_FOLDED_WITH_SECOND_HALF_FOLDED(23);

    companion object {
        fun fromValue(value: Int): FoldState {
            return entries.find { it.value == value } ?: FOLD_STATUS_UNKNOWN
        }
    }
}

/**
 * Represents a single fold crease region
 *
 * @param left Left position of the crease area in dp
 * @param top Top position of the crease area in dp
 * @param width Width of the crease area in dp
 * @param height Height of the crease area in dp
 */
data class CreaseRegion(
    val left: Dp = 0.dp,
    val top: Dp = 0.dp,
    val width: Dp = 0.dp,
    val height: Dp = 0.dp
)

/**
 * Represents fold crease area information
 *
 * @param state Current fold state
 * @param creases List of crease regions (can contain 0, 1, or 2 creases)
 */
data class FoldCreaseArea(
    val state: FoldState = FoldState.FOLD_STATUS_UNKNOWN,
    val creases: List<CreaseRegion> = emptyList(),
    /**
     * Result of HarmonyOS [display.isFoldable].
     * false = small-fold (outer screen is auxiliary-only), true = large/triple fold, null = unknown.
     */
    val isFoldable: Boolean? = null,
) {
    companion object {
        val Zero = FoldCreaseArea(FoldState.FOLD_STATUS_UNKNOWN, emptyList())
    }

    /**
     * Get the first crease region, or null if no creases exist
     */
    val firstCrease: CreaseRegion?
        get() = creases.getOrNull(0)

    /**
     * Get the second crease region, or null if less than 2 creases exist
     */
    val secondCrease: CreaseRegion?
        get() = creases.getOrNull(1)

    /**
     * Legacy compatibility: left position of the first crease
     */
    @Deprecated("Use firstCrease?.left instead", ReplaceWith("firstCrease?.left ?: 0.dp"))
    val left: Dp
        get() = firstCrease?.left ?: 0.dp

    /**
     * Legacy compatibility: top position of the first crease
     */
    @Deprecated("Use firstCrease?.top instead", ReplaceWith("firstCrease?.top ?: 0.dp"))
    val top: Dp
        get() = firstCrease?.top ?: 0.dp

    /**
     * Legacy compatibility: width of the first crease
     */
    @Deprecated("Use firstCrease?.width instead", ReplaceWith("firstCrease?.width ?: 0.dp"))
    val width: Dp
        get() = firstCrease?.width ?: 0.dp

    /**
     * Legacy compatibility: height of the first crease
     */
    @Deprecated("Use firstCrease?.height instead", ReplaceWith("firstCrease?.height ?: 0.dp"))
    val height: Dp
        get() = firstCrease?.height ?: 0.dp
}

/**
 * Get fold crease area information
 *
 * Returns the fold crease area data for foldable devices.
 * On platforms that don't support foldable devices, returns a default FoldCreaseArea
 * with FOLD_STATUS_UNKNOWN state.
 *
 * @return FoldCreaseArea: Fold crease area data
 */
@Composable
expect fun rememberFoldCreaseArea(): FoldCreaseArea

/** Origin of the Compose host in the display coordinates used by fold creases. */
@Composable
internal expect fun rememberFoldDisplayOriginPx(): IntOffset?

/** Current display dimensions used to map a rotated multi-crease layout. */
@Composable
internal expect fun rememberFoldDisplaySizePx(): IntSize?

internal data class LocalHorizontalCrease(val topPx: Int, val bottomPx: Int)

internal data class HorizontalCreaseGeometry(
    val containerOriginOnDisplayPx: IntOffset?,
    val containerSizePx: IntSize?,
    val hostOriginOnDisplayPx: IntOffset?,
    val displaySizePx: IntSize?,
    val rotationDegrees: Int,
    val density: Float,
    val minUpperPx: Int,
    val minLowerPx: Int,
    val avoidancePx: Int,
)

internal data class CachedHorizontalCrease(
    val geometry: HorizontalCreaseGeometry,
    val crease: LocalHorizontalCrease,
    val foldState: FoldState,
)

private enum class ActiveFoldAxis { FIRST, SECOND, BOTH }

private fun FoldState.activeFoldAxis(): ActiveFoldAxis? = when (this) {
    FoldState.FOLD_STATUS_HALF_FOLDED,
    FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED -> ActiveFoldAxis.FIRST
    FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
    FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_HALF_FOLDED -> ActiveFoldAxis.SECOND
    FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_HALF_FOLDED -> ActiveFoldAxis.BOTH
    else -> null
}

internal fun FoldState.isHalfFolded(): Boolean = activeFoldAxis() != null

internal fun retainedHorizontalCrease(
    liveCrease: LocalHorizontalCrease?,
    cachedCrease: CachedHorizontalCrease?,
    geometry: HorizontalCreaseGeometry,
    foldState: FoldState,
    keepPrevious: Boolean,
): LocalHorizontalCrease? {
    if (liveCrease != null) return liveCrease
    val cached = cachedCrease ?: return null
    val currentAxis = foldState.activeFoldAxis()
    // A non-half-folded state may use the old axis for its exit animation;
    // another active half-folded axis must wait for its own crease data.
    return cached.takeIf {
        keepPrevious && it.geometry == geometry &&
            (currentAxis == null || currentAxis == it.foldState.activeFoldAxis())
    }?.crease
}

/** Map a display-space crease to this container; device rotation is not its orientation. */
internal fun Density.resolveHorizontalCrease(
    area: FoldCreaseArea,
    containerOriginOnDisplayPx: IntOffset?,
    containerSizePx: IntSize,
    minUpperPx: Int,
    minLowerPx: Int,
    avoidancePx: Int = 0,
    rotationDegrees: Int = 0,
    displaySizePx: IntSize? = null,
): LocalHorizontalCrease? {
    val origin = containerOriginOnDisplayPx ?: return null
    if (containerSizePx.width <= 0 || containerSizePx.height <= 0) return null
    // On the observed three-panel display the two regions retain natural-screen
    // coordinates across a 180-degree rotation. Their list order is opposite to
    // the numbered physical axes in both orientations. Keep single-crease devices
    // on their existing path.
    val hasTwoAxisPosture = when (area.state) {
        FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED,
        FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
        FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_HALF_FOLDED,
        FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_HALF_FOLDED -> true
        else -> false
    }
    val invertedDisplaySize = displaySizePx?.takeIf {
        hasTwoAxisPosture && rotationDegrees == 180 && area.creases.size == 2 &&
            area.creases.all { crease -> crease.width > crease.height }
    }
    val screenOrderedAxes = area.creases.takeIf { creases ->
        hasTwoAxisPosture && creases.size == 2 &&
            creases.all { it.width > it.height }
    }?.sortedBy { it.top }
    val first = screenOrderedAxes?.getOrNull(1) ?: area.firstCrease
    val second = screenOrderedAxes?.getOrNull(0) ?: area.secondCrease
    val candidates = when (area.state) {
        FoldState.FOLD_STATUS_HALF_FOLDED,
        FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED ->
            listOfNotNull(first)
        FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
        FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_HALF_FOLDED ->
            listOfNotNull(if (area.creases.size == 1) first else second)
        FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_HALF_FOLDED -> area.creases
        else -> emptyList()
    }
    val valid = candidates.mapNotNull { crease ->
        val width = crease.width.roundToPx()
        val height = crease.height.roundToPx()
        val left = (if (invertedDisplaySize != null) {
            invertedDisplaySize.width - crease.left.roundToPx() - width
        } else crease.left.roundToPx()) - origin.x
        val mappedTop = if (invertedDisplaySize != null) {
            invertedDisplaySize.height - crease.top.roundToPx() - height
        } else crease.top.roundToPx()
        // At 180 degrees the first physical axis follows the reflected
        // rectangle by one crease height. The container origin is subtracted
        // exactly once regardless of its position inside the Compose host.
        val firstHingeOffset = when {
            area.state != FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED -> 0
            invertedDisplaySize != null -> height
            else -> 0
        }
        val top = mappedTop - origin.y + firstHingeOffset
        val overlap = max(0, min(left + width, containerSizePx.width) - max(left, 0))
        val bottom = top + height
        if (width > height && height > 0 &&
            overlap >= containerSizePx.width * 9 / 10 &&
            top - avoidancePx >= minUpperPx &&
            containerSizePx.height - bottom - avoidancePx >= minLowerPx
        ) LocalHorizontalCrease(top, bottom) else null
    }
    // A two-pane component cannot safely choose between two matching fold axes.
    return valid.singleOrNull()
}
