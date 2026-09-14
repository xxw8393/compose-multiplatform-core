/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

actual suspend fun availableCameras(): List<CameraDescription> = emptyList()

@Composable
actual fun rememberCameraController(): CameraController = remember {
    UnsupportedCameraController
}
