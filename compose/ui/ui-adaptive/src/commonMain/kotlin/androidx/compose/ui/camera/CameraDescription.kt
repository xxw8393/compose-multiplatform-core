/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.runtime.Immutable

@Immutable
data class CameraDescription(
    val id: String,
    val name: String,
    val lensDirection: CameraLensDirection,
    val sensorOrientation: Int,
    val positionTag: String? = null,
    val cameraType: String? = null,
    val connectionType: String? = null,
    val hostDeviceName: String? = null,
)
