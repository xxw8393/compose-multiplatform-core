/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.foldsplitcontainer

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Easing curves for fold split container animations. */
enum class FoldSplitEasing {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    FAST_OUT_SLOW_IN,
    FAST_OUT_LINEAR_IN,
    LINEAR_OUT_SLOW_IN,
    SPRING,
}

/** Animation specification for fold split container transitions. */
data class FoldSplitContainerAnimationSpec(
    val durationMillis: Int = 800,
    val delayMillis: Int = 0,
    val easing: FoldSplitEasing = FoldSplitEasing.EASE_IN_OUT,
    val onFinish: (() -> Unit)? = null,
)

/** Preset split ratios for common layout proportions. */
object PresetSplitRatio {
    const val LAYOUT_1V1: Float = 1.0f
    const val LAYOUT_3V2: Float = 1.5f
    const val LAYOUT_2V3: Float = 0.6667f
}

/** Position of the extra region relative to the primary/secondary content. */
enum class ExtraRegionPosition {
    TOP,
    BOTTOM
}

/** Layout options for the folded device state. */
data class FoldedRegionLayoutOptions(
    val verticalSplitRatio: Float = PresetSplitRatio.LAYOUT_1V1,
)

/** Layout options for the expanded (fully opened) device state. */
data class ExpandedRegionLayoutOptions(
    val verticalSplitRatio: Float = PresetSplitRatio.LAYOUT_1V1,
    val horizontalSplitRatio: Float = PresetSplitRatio.LAYOUT_3V2,
    val isExtraRegionPerpendicular: Boolean = true,
    val extraRegionPosition: ExtraRegionPosition = ExtraRegionPosition.TOP,
)

/** Layout options for the hover (half-opened) device state. */
data class HoverModeRegionLayoutOptions(
    val showExtraRegion: Boolean = false,
    val horizontalSplitRatio: Float = PresetSplitRatio.LAYOUT_3V2,
    val extraRegionPosition: ExtraRegionPosition = ExtraRegionPosition.TOP,
)

/** Comprehensive layout options for the fold split container across all device fold states. */
data class FoldSplitContainerLayoutOptions(
    val foldedLayoutOptions: FoldedRegionLayoutOptions = FoldedRegionLayoutOptions(),
    val expandedLayoutOptions: ExpandedRegionLayoutOptions = ExpandedRegionLayoutOptions(),
    val hoverModeLayoutOptions: HoverModeRegionLayoutOptions = HoverModeRegionLayoutOptions(),
    val minPrimaryViewportHeight: Dp = 200.dp,
    val minSecondaryViewportHeight: Dp = 200.dp,
    val minExtraViewportHeight: Dp = 200.dp,
    val primaryFoldWidth: Dp = 0.dp,
    val secondaryFoldWidth: Dp = 0.dp,
    val extraFoldWidth: Dp = 0.dp,
    val creaseAvoidancePadding: Dp = 0.dp,
    val foldThresholdWidth: Dp = 600.dp,
)
