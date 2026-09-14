/*
 * Copyright 2026 Eazytec Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.compose.ui.adaptive.breakpoint

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

/**
 * Returns the global [BreakpointManager] and binds it to the current window size.
 *
 * Must be called in any Composable that uses breakpoint APIs. Uses [SideEffect] (not
 * [LaunchedEffect]) to ensure the breakpoint state is updated synchronously within the
 * same frame as [LocalWindowInfo], avoiding layout flicker.
 */
@Composable
fun rememberBreakpointManager(): BreakpointManager {
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current

    val widthDp = with(density) { windowInfo.containerSize.width.toDp().value }
    val heightDp = with(density) { windowInfo.containerSize.height.toDp().value }

    SideEffect {
        if (widthDp > 0f || heightDp > 0f) {
            BreakpointManager.updateBreakpoints(widthDp, heightDp)
        }
    }

    return BreakpointManager
}

/**
 * Returns a value selected by the current width breakpoint, with fallback to smaller breakpoints.
 *
 * ```kotlin
 * val columns = rememberBreakpointValue(xs = 1, sm = 2, md = 3, lg = 4, xl = 6, base = 2)
 * ```
 *
 * @param referenceWidth Optional width in dp to use instead of the current window width.
 */
@Composable
fun <T> rememberBreakpointValue(
    xs: T? = null,
    sm: T? = null,
    md: T? = null,
    lg: T? = null,
    xl: T? = null,
    base: T,
    referenceWidth: Float? = null
): T {
    rememberBreakpointManager()
    val currentBp = BreakpointManager.currentWidthBreakpoint.value
    val breakpoint = if (referenceWidth != null) {
        val thresholdVer = BreakpointManager.thresholdVersion.value
        remember(referenceWidth, thresholdVer) {
            BreakpointManager.calculateWidthBreakpoint(referenceWidth)
        }
    } else {
        currentBp
    }
    return when (breakpoint) {
        WidthBreakpoint.XL -> xl ?: lg ?: md ?: sm ?: xs ?: base
        WidthBreakpoint.LG -> lg ?: md ?: sm ?: xs ?: base
        WidthBreakpoint.MD -> md ?: sm ?: xs ?: base
        WidthBreakpoint.SM -> sm ?: xs ?: base
        WidthBreakpoint.XS -> xs ?: base
    }
}

/**
 * Returns a value selected by the current height breakpoint, with fallback to smaller breakpoints.
 *
 * ```kotlin
 * val padding = rememberHeightBreakpointValue(sm = 8.dp, md = 16.dp, lg = 24.dp, base = 16.dp)
 * ```
 *
 * @param referenceHeight Optional aspect ratio (height/width) to use instead of the current window aspect ratio.
 */
@Composable
fun <T> rememberHeightBreakpointValue(
    sm: T? = null,
    md: T? = null,
    lg: T? = null,
    base: T,
    referenceHeight: Float? = null
): T {
    rememberBreakpointManager()
    val currentBp = BreakpointManager.currentHeightBreakpoint.value
    val breakpoint = if (referenceHeight != null) {
        val thresholdVer = BreakpointManager.thresholdVersion.value
        remember(referenceHeight, thresholdVer) {
            BreakpointManager.calculateHeightBreakpoint(referenceHeight)
        }
    } else {
        currentBp
    }
    return when (breakpoint) {
        HeightBreakpoint.LG -> lg ?: md ?: sm ?: base
        HeightBreakpoint.MD -> md ?: sm ?: base
        HeightBreakpoint.SM -> sm ?: base
    }
}

/**
 * Returns the current width and height breakpoints as a [Pair].
 *
 * ```kotlin
 * val (widthBp, heightBp) = rememberBreakpointState()
 * ```
 */
@Composable
fun rememberBreakpointState(): Pair<WidthBreakpoint, HeightBreakpoint> {
    rememberBreakpointManager()
    val widthBp by BreakpointManager.currentWidthBreakpoint
    val heightBp by BreakpointManager.currentHeightBreakpoint
    return remember(widthBp, heightBp) { widthBp to heightBp }
}

/**
 * Subscribes to breakpoint changes and automatically cancels when the Composable leaves the tree.
 *
 * Requires [rememberBreakpointManager] to be active in the composition to drive state updates.
 *
 * ```kotlin
 * RememberBreakpointSubscription { widthBp, heightBp ->
 *     println("breakpoint changed: $widthBp x $heightBp")
 * }
 * ```
 */
@Composable
fun RememberBreakpointSubscription(
    onBreakpointChange: (widthBreakpoint: WidthBreakpoint, heightBreakpoint: HeightBreakpoint) -> Unit
) {
    rememberBreakpointManager()
    val currentCallback by rememberUpdatedState(onBreakpointChange)
    LaunchedEffect(Unit) {
        BreakpointManager.breakpointFlow.collect { (widthBp, heightBp) ->
            currentCallback(widthBp, heightBp)
        }
    }
}
