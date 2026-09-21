/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar.internal

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.adaptive.sidebar.SideBarContainerState
import androidx.compose.ui.adaptive.sidebar.SideBarPosition
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Handles drag gestures on the divider and tap-to-dismiss on the overlay mask.
 */
internal class GestureHandler(
    private val state: SideBarContainerState,
    private val position: SideBarPosition,
    private val onAutoHide: () -> Unit
) {
    private var isDragging by mutableStateOf(false)
    private var dragStartWidth by mutableStateOf(0.dp)
    private var accumulatedDrag by mutableStateOf(0f)

    @Composable
    fun createDragModifier(): Modifier {
        val density = LocalDensity.current
        val interactionSource = remember { MutableInteractionSource() }
        return Modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interactionSource)
            .pointerInput(position) {
                detectDragGestures(
                    onDragStart = { _ -> handleDragStart(density) },
                    onDrag = { _, dragAmount -> handleDrag(dragAmount, density) },
                    onDragEnd = { handleDragEnd() }
                )
            }
    }

    fun createMaskClickModifier(): Modifier {
        return Modifier.pointerInput(Unit) {
            detectTapGestures {
                if (!state.isDragging) state.setSideBarVisible(false)
            }
        }
    }

    private fun handleDragStart(density: androidx.compose.ui.unit.Density) {
        isDragging = true
        dragStartWidth = state.currentSideBarWidth
        accumulatedDrag = 0f
        state.startDragging()
    }

    private fun handleDrag(dragAmount: Offset, density: androidx.compose.ui.unit.Density) {
        val dragDelta = when (position) {
            SideBarPosition.Start -> dragAmount.x
            SideBarPosition.End -> -dragAmount.x
        }
        accumulatedDrag += dragDelta

        val dragDp = (accumulatedDrag / density.density).dp
        val newWidth = dragStartWidth + dragDp

        // Damping effect: allow overshoot beyond min/max with reduced response
        val constrained = when {
            newWidth < state.minSideBarWidth -> {
                // Below min: apply damping (30% of overshoot)
                val overshoot = state.minSideBarWidth - newWidth
                state.minSideBarWidth - overshoot * 0.3f
            }
            newWidth > state.maxSideBarWidth -> {
                // Above max: apply damping (30% of overshoot)
                val overshoot = newWidth - state.maxSideBarWidth
                state.maxSideBarWidth + overshoot * 0.3f
            }
            else -> newWidth
        }

        if (abs(constrained.value - state.currentSideBarWidth.value) > 0.5f) {
            state.updateSideBarWidthDuringDrag(constrained)
        }

        // Check autoHide threshold (based on actual min, not damped value)
        if (state.autoHide && newWidth < state.minSideBarWidth * 0.5f) {
            onAutoHide()
        }
    }

    private fun handleDragEnd() {
        isDragging = false
        accumulatedDrag = 0f
        state.stopDragging()

        // Snap back to valid range after damping overshoot
        val current = state.currentSideBarWidth
        if (current < state.minSideBarWidth || current > state.maxSideBarWidth) {
            val snapped = maxOf(state.minSideBarWidth, minOf(state.maxSideBarWidth, current))
            state.updateSideBarWidthDuringDrag(snapped)
        }
    }
}
