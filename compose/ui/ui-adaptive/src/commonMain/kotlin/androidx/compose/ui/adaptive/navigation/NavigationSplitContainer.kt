/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Adaptive navigation split container.
 *
 * Reads the container width via [BoxWithConstraints] and resolves the actual mode using [mode]
 * and [threshold]:
 * - [NavigationSplitMode.Stack]: single pane; [content] fills the container; [navigationPane]
 *   is shown as an overlay only when [NavigationSplitState.isNavBarVisible] is true.
 * - [NavigationSplitMode.Split]: two panes; [navigationPane] and [content] are placed side by
 *   side based on [navBarPosition]; the divider can be dragged and the width is constrained by
 *   both [navBarWidthRange] and [minContentWidth].
 * - [NavigationSplitMode.Auto]: resolves to Split when the container width is at least
 *   [threshold], otherwise Stack.
 *
 * Mode and visibility changes are reported via [onModeChange] and [onNavBarStateChange].
 *
 * @param state state holder; defaults to one created by [rememberNavigationSplitState]
 * @param mode declared mode
 * @param navBarWidth initial navigation bar width in Split mode (synced into [state] on first
 *   composition and whenever this parameter changes)
 * @param navBarWidthRange allowed navigation bar width range in Split mode
 * @param minContentWidth minimum content width in Split mode; further constrains the maximum
 *   draggable navigation bar width
 * @param navBarPosition position of the navigation pane relative to the content pane in Split
 *   mode
 * @param threshold breakpoint for Auto mode
 * @param onModeChange callback fired when the resolved mode changes
 * @param onNavBarStateChange callback fired when navigation visibility changes (only meaningful
 *   in Stack mode)
 * @param navigationPane navigation slot (may host a NavHost / NavigationRail / etc.)
 * @param content main content slot (may host a NavHost)
 */
@Composable
fun NavigationSplitContainer(
    modifier: Modifier = Modifier,
    state: NavigationSplitState = rememberNavigationSplitState(
        initialNavBarWidth = 240.dp,
        initialIsNavBarVisible = false,
        initialMode = NavigationSplitMode.Auto,
    ),
    mode: NavigationSplitMode = NavigationSplitMode.Auto,
    navBarWidth: Dp = 240.dp,
    navBarWidthRange: DpRange = DpRange.Default,
    minContentWidth: Dp = 360.dp,
    navBarPosition: NavBarPosition = NavBarPosition.Start,
    threshold: Dp = 600.dp,
    onModeChange: ((NavigationSplitMode) -> Unit)? = null,
    onNavBarStateChange: ((Boolean) -> Unit)? = null,
    navigationPane: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    // Defensive normalization for invalid parameters.
    val safeRange = remember(navBarWidthRange) {
        val safeMin = if (navBarWidthRange.min < 0.dp) 0.dp else navBarWidthRange.min
        val safeMax =
            if (navBarWidthRange.max < safeMin) safeMin else navBarWidthRange.max
        DpRange(min = safeMin, max = safeMax)
    }
    val safeMinContent = if (minContentWidth < 0.dp) 0.dp else minContentWidth
    val safeThreshold = if (threshold < 0.dp) 0.dp else threshold

    // Sync the input navBarWidth into state on first composition and whenever it changes.
    LaunchedEffect(navBarWidth) {
        state.navBarWidth = safeRange.coerceIn(navBarWidth)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerWidth = maxWidth
        val guardedContent: @Composable () -> Unit = {
            CompositionLocalProvider(
                LocalNestedSplitPolicy provides NestedSplitPolicy.ForceSinglePane
            ) {
                content()
            }
        }

        val actualMode by remember(mode, safeThreshold) {
            derivedStateOf {
                ModeCalculator.calculateActualMode(
                    declared = mode,
                    containerWidth = containerWidth,
                    threshold = safeThreshold,
                )
            }
        }

        // Sync the resolved mode to state and notify listeners.
        LaunchedEffect(state, onModeChange) {
            snapshotFlow { actualMode }
                .distinctUntilChanged()
                .collect { resolved ->
                    state.currentMode = resolved
                    onModeChange?.invoke(resolved)
                }
        }

        // Notify navigation visibility changes (only meaningful in Stack mode).
        LaunchedEffect(state, onNavBarStateChange) {
            snapshotFlow { state.isNavBarVisible }
                .distinctUntilChanged()
                .collect { visible ->
                    onNavBarStateChange?.invoke(visible)
                }
        }

        // Mode switching animation: cross-fade between layouts.
        AnimatedContent(
            targetState = actualMode,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "NavigationSplitContainer-mode",
        ) { resolved ->
            when (resolved) {
                NavigationSplitMode.Split -> SplitLayout(
                    navBarPosition = navBarPosition,
                    navBarWidth = state.navBarWidth,
                    navBarWidthRange = safeRange,
                    minContentWidth = safeMinContent,
                    onNavBarWidthChange = { state.navBarWidth = it },
                    navigationPane = navigationPane,
                    content = guardedContent,
                )

                NavigationSplitMode.Stack -> StackLayout(
                    isNavBarVisible = state.isNavBarVisible,
                    navBarPosition = navBarPosition,
                    navBarWidth = state.navBarWidth,
                    navigationPane = navigationPane,
                    content = guardedContent,
                )

                NavigationSplitMode.Auto -> {
                    // Auto is a declared value and never appears as the resolved mode;
                    // the branch is kept to make the when exhaustive.
                }
            }
        }
    }
}
