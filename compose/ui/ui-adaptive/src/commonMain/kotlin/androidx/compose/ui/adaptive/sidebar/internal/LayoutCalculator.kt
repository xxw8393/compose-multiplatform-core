/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar.internal

import androidx.compose.ui.adaptive.sidebar.DisplayMode
import androidx.compose.ui.adaptive.sidebar.SideBarContainerType
import androidx.compose.ui.adaptive.sidebar.internal.utils.DisplayModeCalculator
import androidx.compose.ui.adaptive.sidebar.internal.utils.WidthConstraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pure-function layout calculator for SideBarContainer dimensions and display mode.
 */
internal class LayoutCalculator {

    fun calculateDisplayMode(
        containerWidth: Dp,
        type: SideBarContainerType,
        minSideBarWidth: Dp,
        minContentWidth: Dp,
        showSideBar: Boolean
    ): DisplayMode {
        return DisplayModeCalculator.calculate(
            containerWidth, type, minSideBarWidth, minContentWidth, showSideBar
        )
    }

    fun calculateSideBarWidth(
        currentWidth: Dp,
        minWidth: Dp,
        maxWidth: Dp,
        containerWidth: Dp,
        contentMinWidth: Dp,
        mode: DisplayMode,
        isDragging: Boolean = false
    ): Dp {
        // During drag: pass through raw value (allows damping overshoot to be visible)
        if (isDragging) return currentWidth

        val constrained = WidthConstraints.constrain(currentWidth, minWidth, maxWidth)
        if (DisplayModeCalculator.isOverlayMode(mode)) return minOf(constrained, containerWidth)
        val maxAvailable = containerWidth - contentMinWidth
        return if (maxAvailable > 0.dp) minOf(constrained, maxAvailable) else 0.dp
    }

    fun calculateContentWidth(
        containerWidth: Dp,
        sideBarWidth: Dp,
        showSideBar: Boolean,
        mode: DisplayMode
    ): Dp {
        return when (mode) {
            DisplayMode.EmbedVisible -> (containerWidth - sideBarWidth).coerceAtLeast(0.dp)
            DisplayMode.EmbedHidden -> containerWidth
            DisplayMode.OverlayVisible, DisplayMode.OverlayHidden -> containerWidth
        }
    }
}
