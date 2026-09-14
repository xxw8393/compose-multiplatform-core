/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar.internal

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.adaptive.sidebar.SideBarPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Controls all animations for SideBarContainer: width transitions, overlay fade, slide in/out.
 */
internal class AnimationController {

    @Composable
    fun animateSideBarWidth(
        targetWidth: Dp,
        showSideBar: Boolean,
        isDragging: Boolean = false
    ): State<Dp> {
        // During drag: no animation (instant follow). After drag release: spring bounce-back.
        val spec: AnimationSpec<Dp> = if (isDragging) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)
        }
        val finalTarget = if (isDragging) targetWidth else (if (showSideBar) targetWidth else 0.dp)
        return animateDpAsState(targetValue = finalTarget, animationSpec = spec, label = "sideBarWidth")
    }

    @Composable
    fun animateOverlayVisibility(visible: Boolean): State<Float> {
        val spec = remember { tween<Float>(durationMillis = 250, easing = LinearEasing) }
        return animateFloatAsState(
            targetValue = if (visible) 0.4f else 0f,
            animationSpec = spec,
            label = "overlayAlpha"
        )
    }

    fun animateSideBarSlide(position: SideBarPosition): EnterTransition {
        val slide = when (position) {
            SideBarPosition.Start -> slideInHorizontally(
                animationSpec = tween(300, easing = FastOutSlowInEasing),
                initialOffsetX = { -it }
            )
            SideBarPosition.End -> slideInHorizontally(
                animationSpec = tween(300, easing = FastOutSlowInEasing),
                initialOffsetX = { it }
            )
        }
        return slide + fadeIn(animationSpec = tween(300, easing = LinearEasing))
    }

    fun animateSideBarSlideOut(position: SideBarPosition): ExitTransition {
        val slide = when (position) {
            SideBarPosition.Start -> slideOutHorizontally(
                animationSpec = tween(300, easing = FastOutSlowInEasing),
                targetOffsetX = { -it }
            )
            SideBarPosition.End -> slideOutHorizontally(
                animationSpec = tween(300, easing = FastOutSlowInEasing),
                targetOffsetX = { it }
            )
        }
        return slide + fadeOut(animationSpec = tween(300, easing = LinearEasing))
    }
}
