/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.foldcrease

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
