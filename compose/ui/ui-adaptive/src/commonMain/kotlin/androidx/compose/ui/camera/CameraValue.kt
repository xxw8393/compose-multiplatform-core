/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size

@Immutable
data class CameraValue(
    val isInitialized: Boolean = false,
    val isTakingPicture: Boolean = false,
    val isRecordingVideo: Boolean = false,
    val isStreamingImages: Boolean = false,
    val isRecordingPaused: Boolean = false,
    val isPreviewPaused: Boolean = false,
    val hasError: Boolean = false,
    val errorDescription: String? = null,
    val previewSize: Size = Size.Unspecified,
    val aspectRatio: Float = 1f,
    val flashMode: FlashMode = FlashMode.OFF,
    val hasFlash: Boolean = false,
    val supportedFlashModes: List<FlashMode> = emptyList(),
    val exposureMode: ExposureMode = ExposureMode.AUTO,
    val focusMode: FocusMode = FocusMode.AUTO,
    val supportedFocusModes: List<FocusMode> = listOf(FocusMode.AUTO, FocusMode.LOCKED),
    val exposurePointSupported: Boolean = false,
    val focusPointSupported: Boolean = false,
    val minZoomLevel: Double = 1.0,
    val maxZoomLevel: Double = 1.0,
    val minExposureOffset: Double = 0.0,
    val maxExposureOffset: Double = 0.0,
    val exposureOffsetStepSize: Double = 0.5,
    val deviceOrientation: DeviceOrientation = DeviceOrientation.PORTRAIT_UP,
    val lockedCaptureOrientation: DeviceOrientation? = null,
    val isCaptureOrientationLocked: Boolean = false,
    val recordingOrientation: DeviceOrientation? = null,
    val previewPauseOrientation: DeviceOrientation? = null,
    val description: CameraDescription? = null,
    val isFrontCameraAvailable: Boolean = true,
    val availableCameras: List<CameraDescription> = emptyList(),
)

