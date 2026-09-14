/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.screenorientation

import androidx.compose.runtime.Composable

data class ScreenOrientationInfo(
    val isLandscape: Boolean = false,
    val rotationDegrees: Int = 0,
) {
    companion object {
        val Portrait = ScreenOrientationInfo(isLandscape = false, rotationDegrees = 0)
        val PortraitUpsideDown = ScreenOrientationInfo(isLandscape = false, rotationDegrees = 180)
        val LandscapeLeft = ScreenOrientationInfo(isLandscape = true, rotationDegrees = 90)
        val LandscapeRight = ScreenOrientationInfo(isLandscape = true, rotationDegrees = 270)
    }
}

@Composable
internal expect fun rememberScreenOrientationInfo(): ScreenOrientationInfo
