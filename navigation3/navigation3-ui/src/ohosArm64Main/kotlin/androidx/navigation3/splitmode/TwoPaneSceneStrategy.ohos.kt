/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.arkui.device.LocalDeviceInfoManager
import androidx.compose.ui.arkui.window.WindowOrientationManager
import androidx.compose.ui.arkui.window.isLandscape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SinglePaneSceneStrategy

private const val DEVICE_TYPE_2IN1 = "2in1"

/**
 * HarmonyOS implementation backed by [LocalWindowInfo].
 *
 * Uses the current container size in pixels and converts it to dp through
 * [LocalDensity], so the strategy updates with window size changes.
 *
 * 2-in-1 desktop-style devices always fall back to [SinglePaneSceneStrategy].
 */
@Composable
public actual fun <T : Any> rememberSplitModeSceneStrategy(
    config: SplitModeConfig
): SceneStrategy<T> {
    // Wrap in remember so the delegate is registered only once on first composition,
    // not on every recomposition (avoids writing to a global var on every recompose).
    remember { registerOhosSplitModePageComplexityDelegate() }
    val deviceInfoManager = LocalDeviceInfoManager.current
    val deviceType = remember { deviceInfoManager.getDeviceType() }
    if (deviceType == DEVICE_TYPE_2IN1) {
        return remember { SinglePaneSceneStrategy() }
    }

    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val containerSize = windowInfo.containerSize

    val screenWidth = with(density) { containerSize.width.toDp() }
    val screenHeight = with(density) { containerSize.height.toDp() }

    // supportLandscapeFullscreen is based on preferredOrientationState by design.
    // setPreferredOrientation updates this state and triggers recomposition.
    val landscapeForce =
        if (config.supportLandscapeFullscreen) {
            val windowOrientation by WindowOrientationManager.preferredOrientation
            windowOrientation.isLandscape
        } else {
            false
        }
    val systemSplitForce = rememberSystemSplitForce(config.enableInSplitScreen)
    val forceSinglePane = landscapeForce || systemSplitForce

    // Must be recomputed from current window size. Caching this value with remember { ... }
    // can make split-mode decisions stale after fold/unfold or freeform resize.
    val treatAsSquareDevice = run {
        val widthValue = screenWidth.value
        val heightValue = screenHeight.value
        val longSide = maxOf(widthValue, heightValue)
        val shortSide = minOf(widthValue, heightValue)
        shortSide > 0f && longSide / shortSide <= SplitModeConfig.ASPECT_RATIO_THRESHOLD
    }

    val strategy = rememberSplitModeSceneStrategy<T>(
        config = config,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        treatAsSquareDevice = treatAsSquareDevice,
        forceSinglePane = forceSinglePane,
    )
    return strategy
}
