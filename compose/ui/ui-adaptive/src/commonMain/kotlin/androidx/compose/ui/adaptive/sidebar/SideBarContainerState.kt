/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar

import androidx.compose.ui.adaptive.sidebar.internal.utils.WidthConstraints
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * State holder for SideBarContainer, matching HarmonyOS SideBarContainerState.
 */
@Stable
class SideBarContainerState(
    initialShowSideBar: Boolean = true,
    sideBarWidth: Dp = 240.dp,
    minSideBarWidth: Dp = 240.dp,
    maxSideBarWidth: Dp = 280.dp,
    minContentWidth: Dp = 360.dp,
    val autoHide: Boolean = true
) {
    val minSideBarWidth: Dp = if (minSideBarWidth < 0.dp) 240.dp else minSideBarWidth
    val maxSideBarWidth: Dp = run {
        val min = if (minSideBarWidth < 0.dp) 240.dp else minSideBarWidth
        val max = if (maxSideBarWidth < 0.dp) 280.dp else maxSideBarWidth
        if (max < min) min else max
    }
    val minContentWidth: Dp = if (minContentWidth < 0.dp) 360.dp else minContentWidth

    var showSideBar: Boolean by mutableStateOf(initialShowSideBar)
        private set

    var currentSideBarWidth: Dp by mutableStateOf(
        if (sideBarWidth < 0.dp) 240.dp else sideBarWidth
    )
        private set

    var isDragging: Boolean by mutableStateOf(false)
        internal set

    fun toggleSideBar() { showSideBar = !showSideBar }
    fun setSideBarVisible(visible: Boolean) { showSideBar = visible }

    fun updateSideBarWidth(width: Dp): Dp {
        currentSideBarWidth = WidthConstraints.constrain(width, minSideBarWidth, maxSideBarWidth)
        return currentSideBarWidth
    }

    internal fun updateSideBarWidthDuringDrag(width: Dp) { currentSideBarWidth = width }
    internal fun startDragging() { isDragging = true }
    internal fun stopDragging() { isDragging = false }

    companion object {
        val Saver: Saver<SideBarContainerState, *> = Saver(
            save = { state ->
                listOf(
                    state.showSideBar,
                    state.currentSideBarWidth.value,
                    state.minSideBarWidth.value,
                    state.maxSideBarWidth.value,
                    state.minContentWidth.value,
                    state.autoHide
                )
            },
            restore = { list ->
                SideBarContainerState(
                    initialShowSideBar = list[0] as Boolean,
                    sideBarWidth = (list[1] as Float).dp,
                    minSideBarWidth = (list[2] as Float).dp,
                    maxSideBarWidth = (list[3] as Float).dp,
                    minContentWidth = (list[4] as Float).dp,
                    autoHide = list[5] as Boolean
                )
            }
        )
    }
}

/**
 * Creates and remembers a [SideBarContainerState] that survives configuration changes.
 */
@Composable
fun rememberSideBarContainerState(
    initialShowSideBar: Boolean = true,
    sideBarWidth: Dp = 240.dp,
    minSideBarWidth: Dp = 240.dp,
    maxSideBarWidth: Dp = 280.dp,
    minContentWidth: Dp = 360.dp,
    autoHide: Boolean = true
): SideBarContainerState {
    return rememberSaveable(saver = SideBarContainerState.Saver, key = "SideBarContainerState") {
        SideBarContainerState(initialShowSideBar, sideBarWidth, minSideBarWidth, maxSideBarWidth, minContentWidth, autoHide)
    }
}
