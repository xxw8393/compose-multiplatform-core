/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * State holder for [NavigationSplitContainer].
 *
 * Holds observable navigation bar width, visibility and the currently resolved mode (after
 * [NavigationSplitMode.Auto] has been mapped to [NavigationSplitMode.Stack] or
 * [NavigationSplitMode.Split]).
 *
 * @param initialNavBarWidth initial navigation bar width
 * @param initialIsNavBarVisible initial visibility, only meaningful in
 *   [NavigationSplitMode.Stack]
 * @param initialMode initial mode (typically the declared one; [NavigationSplitMode.Auto] will
 *   be resolved during layout)
 */
@Stable
class NavigationSplitState internal constructor(
    initialNavBarWidth: Dp,
    initialIsNavBarVisible: Boolean,
    initialMode: NavigationSplitMode,
) {
    /** Current navigation bar width (effective in Split mode; updated live while dragging). */
    var navBarWidth: Dp by mutableStateOf(initialNavBarWidth)
        internal set

    /**
     * Whether the navigation pane is visible.
     * - Split mode: always treated as visible.
     * - Stack mode: toggled by the application to show/hide the overlay navigation pane.
     */
    var isNavBarVisible: Boolean by mutableStateOf(initialIsNavBarVisible)

    /**
     * Currently resolved mode.
     * When the declared mode is [NavigationSplitMode.Auto], this is resolved to
     * [NavigationSplitMode.Stack] or [NavigationSplitMode.Split] based on the container width;
     * otherwise it matches the declared mode.
     */
    var currentMode: NavigationSplitMode by mutableStateOf(initialMode)
        internal set

    /** Show the overlay navigation pane (used in Stack mode). */
    fun showNavBar() {
        isNavBarVisible = true
    }

    /** Hide the overlay navigation pane (used in Stack mode). */
    fun hideNavBar() {
        isNavBarVisible = false
    }

    /** Toggle the visibility of the overlay navigation pane (used in Stack mode). */
    fun toggleNavBar() {
        isNavBarVisible = !isNavBarVisible
    }

    companion object {
        /** [Saver] used by [rememberSaveable]. */
        internal val Saver: Saver<NavigationSplitState, Any> = listSaver(
            save = { state ->
                listOf(
                    state.navBarWidth.value,
                    state.isNavBarVisible,
                    state.currentMode.name,
                )
            },
            restore = { saved ->
                NavigationSplitState(
                    initialNavBarWidth = (saved[0] as Float).dp,
                    initialIsNavBarVisible = saved[1] as Boolean,
                    initialMode = NavigationSplitMode.valueOf(saved[2] as String),
                )
            },
        )
    }
}

/**
 * Creates and remembers a [NavigationSplitState].
 *
 * @param initialNavBarWidth initial navigation bar width, default 240dp
 * @param initialIsNavBarVisible initial visibility, default false (overlay is hidden in Stack
 *   mode by default)
 * @param initialMode initial mode, default [NavigationSplitMode.Auto]
 */
@Composable
fun rememberNavigationSplitState(
    initialNavBarWidth: Dp = 240.dp,
    initialIsNavBarVisible: Boolean = false,
    initialMode: NavigationSplitMode = NavigationSplitMode.Auto,
): NavigationSplitState = rememberSaveable(saver = NavigationSplitState.Saver) {
    NavigationSplitState(
        initialNavBarWidth = initialNavBarWidth,
        initialIsNavBarVisible = initialIsNavBarVisible,
        initialMode = initialMode,
    )
}
