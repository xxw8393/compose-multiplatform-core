/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar.internal.utils

import androidx.compose.ui.adaptive.sidebar.DisplayMode
import androidx.compose.ui.adaptive.sidebar.SideBarContainerType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Calculates the effective display mode based on container width, type, and state.
 */
internal object DisplayModeCalculator {

    fun calculate(
        containerWidth: Dp,
        type: SideBarContainerType,
        minSideBarWidth: Dp,
        minContentWidth: Dp,
        showSideBar: Boolean
    ): DisplayMode {
        return when (type) {
            SideBarContainerType.Embed -> {
                val breakpoint = minSideBarWidth + minContentWidth
                if (containerWidth < breakpoint) {
                    if (showSideBar) DisplayMode.OverlayVisible
                    else DisplayMode.EmbedHidden
                } else {
                    if (showSideBar) DisplayMode.EmbedVisible
                    else DisplayMode.EmbedHidden
                }
            }
            SideBarContainerType.Overlay -> {
                if (showSideBar) DisplayMode.OverlayVisible
                else DisplayMode.OverlayHidden
            }
            SideBarContainerType.Auto -> {
                val breakpoint = calculateBreakpoint(minSideBarWidth, minContentWidth)
                if (containerWidth >= breakpoint) {
                    if (showSideBar) DisplayMode.EmbedVisible
                    else DisplayMode.EmbedHidden
                } else {
                    if (showSideBar) DisplayMode.OverlayVisible
                    else DisplayMode.OverlayHidden
                }
            }
        }
    }

    private fun calculateBreakpoint(minSideBarWidth: Dp, minContentWidth: Dp): Dp {
        val calculated = minSideBarWidth + minContentWidth
        return maxOf(calculated, 600.dp)
    }

    fun isEmbedMode(mode: DisplayMode): Boolean =
        mode == DisplayMode.EmbedVisible || mode == DisplayMode.EmbedHidden

    fun isOverlayMode(mode: DisplayMode): Boolean =
        mode == DisplayMode.OverlayVisible || mode == DisplayMode.OverlayHidden

    fun isVisible(mode: DisplayMode): Boolean =
        mode == DisplayMode.EmbedVisible || mode == DisplayMode.OverlayVisible
}
