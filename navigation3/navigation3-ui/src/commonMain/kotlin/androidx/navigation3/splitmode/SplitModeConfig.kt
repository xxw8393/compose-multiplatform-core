/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Split mode configuration for Navigation3.
 *
 * Controls when a large-screen layout should render home content on the left
 * and detail content on the right.
 *
 * Current constraints:
 * - Split ratio is fixed to 1:1 to match HarmonyOS behavior.
 * - Width threshold is fixed at 600dp.
 * - Aspect ratio threshold is fixed at 1.2.
 */
@Immutable
public data class SplitModeConfig(
    /** Enables split mode for wide non-square windows. */
    val enableWideWindowSplit: Boolean = false,

    /** Enables split mode for square-like windows. */
    val enableSquareWindowSplit: Boolean = false,

    /** Explicit home page name. Null uses framework heuristics. */
    val homePage: String? = null,

    /** Page names that should always render fullscreen. */
    val fullScreenPages: List<String> = emptyList(),

    /** Uses split-pane width as the container width in split mode. */
    val enableReducedContainerSize: Boolean = false,

    /** Allows fullscreen fallback for landscape-only pages. */
    val supportLandscapeFullscreen: Boolean = false
) {
    public companion object {
        /** Minimum width required for split mode. */
        public val WIDTH_THRESHOLD: Dp = 600.dp

        /**
         * Minimum height required for split mode.
         *
         * Filters out folded-state landscape devices (e.g. large foldable folded landscape ~300dp,
         * tri-fold single-screen landscape ~250dp) while allowing unfolded foldables and tablets
         * (typically 600dp+). 480dp sits in the clear gap between these two groups and aligns with
         * the Android WindowSizeClass.Medium height lower bound.
         */
        public val HEIGHT_THRESHOLD: Dp = 480.dp

        /** Threshold used to separate portrait and wide/square windows. */
        public const val ASPECT_RATIO_THRESHOLD: Float = 1.2f

        /** Fixed 1:1 split ratio. */
        public const val SPLIT_RATIO: Float = 0.5f

        /** Disabled split mode configuration. */
        public val Disabled: SplitModeConfig = SplitModeConfig()
    }
}
