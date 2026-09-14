/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.navigation3.scene.SceneStrategy

/** Android implementation based on the current window size. */
@Composable
public actual fun <T : Any> rememberSplitModeSceneStrategy(
    config: SplitModeConfig
): SceneStrategy<T> {
    val configuration = LocalConfiguration.current
    return rememberSplitModeSceneStrategy(
        config = config,
        screenWidth = configuration.screenWidthDp.dp,
        screenHeight = configuration.screenHeightDp.dp
    )
}
