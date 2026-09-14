/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.ui.geometry.Offset

/**
 * Thin compile-time placeholder for platforms that do not deliver camera capability yet
 * (Android / iOS). Lifecycle APIs are no-ops; capture and control APIs throw
 * [cameraFeatureNotImplemented].
 */
internal object UnsupportedCameraController : CameraController {
    override val value: CameraValue = CameraValue()

    override suspend fun initialize() {}

    override suspend fun dispose() {}

    override suspend fun setDescription(description: CameraDescription) {}

    override suspend fun pausePreview() {}

    override suspend fun resumePreview() {}

    override suspend fun takePicture(): XFile =
        cameraFeatureNotImplemented("takePicture")

    override suspend fun startVideoRecording(onAvailable: ((XFile) -> Unit)?) =
        cameraFeatureNotImplemented("startVideoRecording")

    override suspend fun stopVideoRecording(): XFile =
        cameraFeatureNotImplemented("stopVideoRecording")

    override suspend fun pauseVideoRecording() =
        cameraFeatureNotImplemented("pauseVideoRecording")

    override suspend fun resumeVideoRecording() =
        cameraFeatureNotImplemented("resumeVideoRecording")

    override suspend fun startImageStream(onAvailable: (CameraImage) -> Unit) =
        cameraFeatureNotImplemented("startImageStream")

    override suspend fun stopImageStream() =
        cameraFeatureNotImplemented("stopImageStream")

    override suspend fun setFlashMode(flashMode: FlashMode) =
        cameraFeatureNotImplemented("setFlashMode")

    override suspend fun setFocusMode(focusMode: FocusMode) =
        cameraFeatureNotImplemented("setFocusMode")

    override suspend fun setFocusPoint(point: Offset?) =
        cameraFeatureNotImplemented("setFocusPoint")

    override suspend fun setExposureMode(exposureMode: ExposureMode) =
        cameraFeatureNotImplemented("setExposureMode")

    override suspend fun setExposurePoint(point: Offset?) =
        cameraFeatureNotImplemented("setExposurePoint")

    override suspend fun setExposureOffset(offset: Double): Double =
        cameraFeatureNotImplemented("setExposureOffset")

    override suspend fun getMinExposureOffset(): Double = value.minExposureOffset

    override suspend fun getMaxExposureOffset(): Double = value.maxExposureOffset

    override suspend fun getExposureOffsetStepSize(): Double = value.exposureOffsetStepSize

    override suspend fun setZoomLevel(zoom: Double) =
        cameraFeatureNotImplemented("setZoomLevel")

    override suspend fun getMinZoomLevel(): Double = value.minZoomLevel

    override suspend fun getMaxZoomLevel(): Double = value.maxZoomLevel

    override suspend fun lockCaptureOrientation(orientation: DeviceOrientation?) =
        cameraFeatureNotImplemented("lockCaptureOrientation")

    override suspend fun unlockCaptureOrientation() =
        cameraFeatureNotImplemented("unlockCaptureOrientation")
}
