/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.adaptive.sidebar.DividerStyle
import androidx.compose.ui.adaptive.sidebar.SideBarContainer
import androidx.compose.ui.adaptive.sidebar.SideBarContainerState
import androidx.compose.ui.adaptive.sidebar.SideBarContainerType
import androidx.compose.ui.adaptive.sidebar.SideBarPosition
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Split-mode layout.
 *
 * Per the design document, this layout reuses [SideBarContainer] in [SideBarContainerType.Embed]
 * mode rather than re-implementing the side-by-side layout, the divider, the drag gesture and
 * the width constraints. NavigationSplitContainer focuses on mode resolution and routing
 * integration; the embed layout itself is delegated to SideBarContainer.
 *
 * Bridging notes:
 * - [navBarPosition] is mapped to [SideBarPosition].
 * - [SideBarContainer]'s built-in toggle button is hidden ([showControlButton] = false) because
 *   NavigationSplitContainer never collapses the navigation pane in Split mode.
 * - [SideBarContainerState.autoHide] is forced to false so that dragging the divider toward the
 *   minimum never auto-hides the navigation pane.
 * - The divider uses a 21dp [DividerStyle.touchSlop], matching the HarmonyOS spec.
 * - [SideBarContainerState.currentSideBarWidth] is synchronized into [navBarWidth] via
 *   [onNavBarWidthChange] so that the outer state stays consistent with the user's drag.
 */
@Composable
internal fun SplitLayout(
    navBarPosition: NavBarPosition,
    navBarWidth: Dp,
    navBarWidthRange: DpRange,
    minContentWidth: Dp,
    onNavBarWidthChange: (Dp) -> Unit,
    modifier: Modifier = Modifier,
    navigationPane: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    // Build (and remember) a SideBarContainerState that mirrors the NavigationSplitState.
    val sideBarState = remember(
        navBarWidthRange.min,
        navBarWidthRange.max,
        minContentWidth,
    ) {
        SideBarContainerState(
            initialShowSideBar = true,
            sideBarWidth = navBarWidth,
            minSideBarWidth = navBarWidthRange.min,
            maxSideBarWidth = navBarWidthRange.max,
            minContentWidth = minContentWidth,
            // Disable auto-hide: in Split mode the navigation pane is always visible.
            autoHide = false,
        )
    }

    // External -> Internal: when the outer NavigationSplitState.navBarWidth changes (for
    // example because the parameter was updated), push the new width into the SideBarContainer.
    LaunchedEffect(sideBarState, navBarWidth) {
        if (sideBarState.currentSideBarWidth != navBarWidth) {
            sideBarState.updateSideBarWidth(navBarWidth)
        }
    }

    // Internal -> External: forward the SideBarContainer's live width (including drag updates)
    // back to NavigationSplitState through the callback.
    LaunchedEffect(sideBarState, onNavBarWidthChange) {
        snapshotFlow { sideBarState.currentSideBarWidth }
            .distinctUntilChanged()
            .collect { width ->
                onNavBarWidthChange(width)
            }
    }

    // 21dp touch slop matches the HarmonyOS NavigationSplit divider spec.
    val divider = remember { DividerStyle(touchSlop = DividerTouchSlop) }

    Box(modifier = modifier.fillMaxSize()) {
        SideBarContainer(
            modifier = Modifier.fillMaxSize(),
            type = SideBarContainerType.Embed,
            state = sideBarState,
            showControlButton = false,
            sideBarPosition = navBarPosition.toSideBarPosition(),
            divider = divider,
            sideBarContent = navigationPane,
            content = content,
        )
    }
}

private fun NavBarPosition.toSideBarPosition(): SideBarPosition = when (this) {
    NavBarPosition.Start -> SideBarPosition.Start
    NavBarPosition.End -> SideBarPosition.End
}

private val DividerTouchSlop: Dp = 21.dp
