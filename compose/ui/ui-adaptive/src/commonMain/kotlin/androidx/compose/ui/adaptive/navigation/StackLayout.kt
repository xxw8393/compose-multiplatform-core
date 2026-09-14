/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * Stack-mode layout:
 * - The content pane always fills the whole container.
 * - The navigation pane is rendered on top of the content with the given width only when
 *   [isNavBarVisible] is true, anchored to the [NavBarPosition.Start] / [NavBarPosition.End]
 *   side as configured by [navBarPosition].
 *
 * Visibility changes are animated with horizontal slide-in / slide-out.
 */
@Composable
internal fun StackLayout(
    isNavBarVisible: Boolean,
    navBarPosition: NavBarPosition,
    navBarWidth: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    navigationPane: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        // Content pane fills the container.
        Box(modifier = Modifier.fillMaxSize()) {
            content()
        }

        // Overlay navigation pane: slides in from the anchored side.
        val alignment = when (navBarPosition) {
            NavBarPosition.Start -> Alignment.CenterStart
            NavBarPosition.End -> Alignment.CenterEnd
        }
        val slideFromStart = navBarPosition == NavBarPosition.Start
        AnimatedVisibility(
            visible = isNavBarVisible,
            modifier = Modifier
                .align(alignment)
                .fillMaxHeight()
                .width(navBarWidth),
            enter = slideInHorizontally(
                initialOffsetX = { fullWidth -> if (slideFromStart) -fullWidth else fullWidth },
            ),
            exit = slideOutHorizontally(
                targetOffsetX = { fullWidth -> if (slideFromStart) -fullWidth else fullWidth },
            ),
        ) {
            navigationPane()
        }
    }
}
