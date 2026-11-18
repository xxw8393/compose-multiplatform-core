/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The resolved split-pane settings for one window form factor.
 *
 * [ratio] is the left pane's share of the container and is always kept within
 * the supported 1:2 to 2:1 range. JSON parsing happens before this value reaches
 * the layout, so the layout never needs to interpret configuration strings.
 *
 * When [isDraggable] is true, [ratio] is completely ignored — the split starts
 * at 1:1, follows the user's drag gesture, and snaps to 1:2 / 1:1 / 2:1 on
 * release. The configured [ratio] does not participate as the initial or
 * resting position in that case.
 */
@Immutable
public data class SplitPaneOptions(
    val ratio: Float = SplitModeConfig.SPLIT_RATIO,
    val isDraggable: Boolean = false,
)

/**
 * Split divider color pair supporting light/dark modes.
 *
 * Mirrors the native easy_go.json `splitDividerColor` object structure
 * with `light` and `dark` hex color fields.
 */
@Immutable
public data class SplitDividerColor(
    /** Divider color used in light theme. Null falls back to [dark], then the built-in default. */
    val light: Color? = null,

    /** Divider color used in dark theme. Null falls back to [light], then the built-in default. */
    val dark: Color? = null,
)

/**
 * Split mode configuration for Navigation3.
 *
 * Controls when a large-screen layout should render home content on the left
 * and detail content on the right.
 *
 * Current constraints:
 * - Split ratio can be configured independently for wide and square windows.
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
    val supportLandscapeFullscreen: Boolean = false,

    /** Split-pane settings used for wide windows. */
    val wideSplit: SplitPaneOptions = SplitPaneOptions(),

    /** Split-pane settings used for square-like windows. */
    val squareSplit: SplitPaneOptions = SplitPaneOptions(),

    /**
     * Identifier of the home Navigation component that should serve as the
     * split-pane host. Null uses the outermost NavDisplay (default).
     *
     * Mirrors the native easy_go.json `navigationSplitOptions.homeNavigationId`.
     */
    val homeNavigationId: String? = null,

    /**
     * When true, hides the placeholder page shown in the right pane when no
     * detail entry is available.
     *
     * Mirrors the native easy_go.json `navigationSplitOptions.disablePlaceholder`.
     */
    val disablePlaceholder: Boolean = false,

    /**
     * When true, hides the divider between the home and detail panes.
     *
     * Mirrors the native easy_go.json `navigationSplitOptions.disableDivider`.
     */
    val disableDivider: Boolean = false,

    /**
     * Custom divider color for light/dark themes. Null uses the built-in
     * default colors.
     *
     * Mirrors the native easy_go.json `navigationSplitOptions.splitDividerColor`.
     */
    val splitDividerColor: SplitDividerColor? = null,

    /**
     * Page flow routing mode: [SplitModePageFlow.MODE_SHOPPING] (0) or
     * [MODE_NAVIGATION] (1, default).
     */
    val mode: Int = MODE_NAVIGATION,

    /** Optional related page name. Requires a non-null [homePage] and no params. */
    val relatedPage: String? = null,

    /** Transition pages (shopping mode only). */
    val transPages: List<String> = emptyList(),

    /** Directed page pairs (navigation mode only). */
    val pagePairs: List<SplitModePagePair> = emptyList(),

    /** Allows two-pane mode while the window is in system split screen. */
    val enableInSplitScreen: Boolean = false,
) {
    public companion object {
        /** Page-flow routing mode: shopping (left = second-newest, right = newest). */
        public const val MODE_SHOPPING: Int = 0

        /** Page-flow routing mode: navigation (pagePairs matching; default). */
        public const val MODE_NAVIGATION: Int = 1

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

        /** Default 1:1 split ratio. */
        public const val SPLIT_RATIO: Float = 0.5f

        /** Smallest supported left-pane share (1:2). */
        internal const val MIN_SPLIT_RATIO: Float = 1f / 3f

        /** Largest supported left-pane share (2:1). */
        internal const val MAX_SPLIT_RATIO: Float = 2f / 3f

        /** Disabled split mode configuration. */
        public val Disabled: SplitModeConfig = SplitModeConfig()
    }
}

/**
 * A directed page pair for navigation mode split.
 *
 * `from` is the source page, `to` is the destination. `to` may be `"*"` to match
 * any direct target of `from`.
 */
@Immutable
public data class SplitModePagePair(
    val from: String,
    val to: String,
) {
    public companion object {
        /** Wildcard matching any direct target page for the given `from`. */
        public const val WILDCARD: String = "*"
    }
}
