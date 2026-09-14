/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.screenorientation

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration

@Composable
internal actual fun rememberScreenOrientationInfo(): ScreenOrientationInfo {
    val configuration = LocalConfiguration.current
    return remember(configuration.orientation) {
        when (configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> ScreenOrientationInfo.LandscapeRight
            Configuration.ORIENTATION_PORTRAIT -> ScreenOrientationInfo.Portrait
            else -> ScreenOrientationInfo.Portrait
        }
    }
}
