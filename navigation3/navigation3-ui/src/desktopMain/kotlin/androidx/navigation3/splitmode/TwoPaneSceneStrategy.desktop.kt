/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.navigation3.scene.SceneStrategy

/** Desktop split-mode strategy based on the current window size. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
public actual fun <T : Any> rememberSplitModeSceneStrategy(
    config: SplitModeConfig
): SceneStrategy<T> {
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val screenWidth = with(density) { windowInfo.containerSize.width.toDp() }
    val screenHeight = with(density) { windowInfo.containerSize.height.toDp() }
    return rememberSplitModeSceneStrategy(
        config = config,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
    )
}
