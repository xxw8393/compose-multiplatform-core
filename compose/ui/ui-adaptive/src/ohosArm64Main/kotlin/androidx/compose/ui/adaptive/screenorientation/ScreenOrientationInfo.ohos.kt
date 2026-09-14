/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.screenorientation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.platform.InterfaceOrientation
import androidx.compose.ui.platform.LocalInterfaceOrientation

@OptIn(InternalComposeApi::class)
@Composable
internal actual fun rememberScreenOrientationInfo(): ScreenOrientationInfo {
    val orientation = LocalInterfaceOrientation.current
    return when (orientation) {
        InterfaceOrientation.Portrait -> ScreenOrientationInfo.Portrait
        InterfaceOrientation.PortraitUpsideDown -> ScreenOrientationInfo.PortraitUpsideDown
        InterfaceOrientation.LandscapeLeft -> ScreenOrientationInfo.LandscapeLeft
        InterfaceOrientation.LandscapeRight -> ScreenOrientationInfo.LandscapeRight
    }
}
