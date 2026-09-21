/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

enum class FlashMode {
    OFF,
    AUTO,
    ALWAYS,
    TORCH,
}

internal fun parseFlashModeName(name: String): FlashMode? = when (name.lowercase()) {
    "off" -> FlashMode.OFF
    "auto" -> FlashMode.AUTO
    "always" -> FlashMode.ALWAYS
    "torch" -> FlashMode.TORCH
    else -> null
}

enum class FocusMode {
    AUTO,
    LOCKED,
}

enum class ExposureMode {
    AUTO,
    LOCKED,
}

enum class ResolutionPreset {
    LOW,
    MEDIUM,
    HIGH,
    VERY_HIGH,
    ULTRA_HIGH,
    MAX,
}

enum class ImageFormatGroup {
    YUV420,
    BGRA8888,
    JPEG,
    NV21,
    UNKNOWN,
}

enum class DeviceOrientation {
    PORTRAIT_UP,
    LANDSCAPE_LEFT,
    PORTRAIT_DOWN,
    LANDSCAPE_RIGHT,
}

enum class CameraLensDirection {
    FRONT,
    BACK,
    EXTERNAL,
    UNKNOWN,
}

