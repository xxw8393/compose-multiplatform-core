/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset

interface CameraController {
    val value: CameraValue

    suspend fun initialize()

    suspend fun dispose()

    suspend fun setDescription(description: CameraDescription)

    @Composable
    fun buildPreview(
        modifier: Modifier,
        content: (@Composable () -> Unit)?,
    ) {
        CameraPreview(
            controller = this,
            modifier = modifier,
            content = content,
        )
    }

    @Composable
    fun buildPreview(modifier: Modifier) {
        buildPreview(
            modifier = modifier,
            content = null,
        )
    }

    @Composable
    fun buildPreview(content: @Composable () -> Unit) {
        buildPreview(
            modifier = Modifier,
            content = content,
        )
    }

    @Composable
    fun buildPreview() {
        buildPreview(
            modifier = Modifier,
            content = null,
        )
    }

    suspend fun pausePreview()

    suspend fun resumePreview()

    suspend fun takePicture(): XFile

    suspend fun startVideoRecording(
        onAvailable: ((XFile) -> Unit)? = null,
    )

    suspend fun stopVideoRecording(): XFile

    suspend fun pauseVideoRecording()

    suspend fun resumeVideoRecording()

    suspend fun startImageStream(
        onAvailable: (CameraImage) -> Unit,
    )

    suspend fun stopImageStream()

    suspend fun setFlashMode(flashMode: FlashMode)

    suspend fun setFocusMode(focusMode: FocusMode)

    suspend fun setFocusPoint(point: Offset?)

    suspend fun setExposureMode(exposureMode: ExposureMode)

    suspend fun setExposurePoint(point: Offset?)

    suspend fun setExposureOffset(offset: Double): Double

    suspend fun getMinExposureOffset(): Double

    suspend fun getMaxExposureOffset(): Double

    suspend fun getExposureOffsetStepSize(): Double

    suspend fun setZoomLevel(zoom: Double)

    suspend fun getMinZoomLevel(): Double

    suspend fun getMaxZoomLevel(): Double

    suspend fun lockCaptureOrientation(orientation: DeviceOrientation? = null)

    suspend fun unlockCaptureOrientation()
}

expect suspend fun availableCameras(): List<CameraDescription>

@Composable
expect fun rememberCameraController(): CameraController

internal interface MutableCameraStateController : CameraController {
    fun updateValue(transform: (CameraValue) -> CameraValue)

    /** True after a successful [CameraController.initialize]; distinct from [CameraValue.isInitialized]. */
    fun isLifecycleReady(): Boolean
}

internal const val CAMERA_ERROR_NOT_INITIALIZED = "camera-not-initialized"
internal const val CAMERA_ERROR_TAKE_PICTURE_IN_PROGRESS = "take-picture-in-progress"
internal const val CAMERA_ERROR_TAKE_PICTURE_NOT_READY = "take-picture-not-ready"
internal const val CAMERA_ERROR_TAKE_PICTURE_FAILED = "take-picture-failed"
internal const val CAMERA_ERROR_VIDEO_RECORDING_IN_PROGRESS = "video-recording-in-progress"
internal const val CAMERA_ERROR_VIDEO_RECORDING_NOT_READY = "video-recording-not-ready"
internal const val CAMERA_ERROR_VIDEO_RECORDING_NOT_ACTIVE = "video-recording-not-active"
internal const val CAMERA_ERROR_VIDEO_RECORDING_ALREADY_PAUSED = "video-recording-already-paused"
internal const val CAMERA_ERROR_VIDEO_RECORDING_NOT_PAUSED = "video-recording-not-paused"
internal const val CAMERA_ERROR_START_VIDEO_RECORDING_FAILED = "start-video-recording-failed"
internal const val CAMERA_ERROR_STOP_VIDEO_RECORDING_FAILED = "stop-video-recording-failed"
internal const val CAMERA_ERROR_IMAGE_STREAM_ALREADY_ACTIVE = "image-stream-already-active"
internal const val CAMERA_ERROR_IMAGE_STREAM_NOT_READY = "image-stream-not-ready"
internal const val CAMERA_ERROR_IMAGE_STREAM_NOT_ACTIVE = "image-stream-not-active"
internal const val CAMERA_ERROR_START_IMAGE_STREAM_FAILED = "start-image-stream-failed"
internal const val CAMERA_ERROR_STOP_IMAGE_STREAM_FAILED = "stop-image-stream-failed"
internal const val CAMERA_ERROR_SET_FLASH_MODE_NOT_READY = "set-flash-mode-not-ready"
internal const val CAMERA_ERROR_SET_FLASH_MODE_FAILED = "set-flash-mode-failed"
internal const val CAMERA_ERROR_CAMERA_CONTROL = "camera-control-error"
internal const val CAMERA_ERROR_FRONT_UNAVAILABLE = "camera-front-unavailable"

internal fun failCameraNotInitialized(
    message: String = "Call CameraController.initialize() before using the camera.",
): CameraException = CameraException(
    code = CAMERA_ERROR_NOT_INITIALIZED,
    message = message,
)

internal fun MutableCameraStateController.failFrontCameraUnavailable(
    message: String = "Front camera is unavailable in the current fold state.",
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_FRONT_UNAVAILABLE,
        message = message,
    )
}

internal fun CameraValue.resolvePreviewPauseOrientation(): DeviceOrientation {
    return lockedCaptureOrientation ?: deviceOrientation
}

internal fun CameraValue.resolveRecordingOrientation(): DeviceOrientation {
    return lockedCaptureOrientation ?: deviceOrientation
}

internal fun MutableCameraStateController.beginTakePictureOrThrow() {
    if (value.isTakingPicture) {
        throw CameraException(
            code = CAMERA_ERROR_TAKE_PICTURE_IN_PROGRESS,
            message = "A picture capture is already in progress.",
        )
    }
    if (!value.isInitialized) {
        throw failTakePictureNotReady()
    }
    updateValue { cameraValue ->
        cameraValue.copy(
            isTakingPicture = true,
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.finishTakePictureSuccess() {
    updateValue { cameraValue ->
        cameraValue.copy(
            isTakingPicture = false,
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.failTakePictureNotReady(
    message: String = "Camera is not ready. Open preview and grant camera permission first.",
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isTakingPicture = false,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_TAKE_PICTURE_NOT_READY,
        message = message,
    )
}

internal fun MutableCameraStateController.failTakePicture(
    message: String,
    cause: Throwable? = null,
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isTakingPicture = false,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_TAKE_PICTURE_FAILED,
        message = message,
        cause = cause,
    )
}

internal fun MutableCameraStateController.beginStartVideoRecordingOrThrow() {
    if (value.isRecordingVideo) {
        throw CameraException(
            code = CAMERA_ERROR_VIDEO_RECORDING_IN_PROGRESS,
            message = "A video recording is already in progress.",
        )
    }
    if (!value.isInitialized) {
        throw failVideoRecordingNotReady()
    }
    updateValue { cameraValue ->
        cameraValue.copy(
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.finishStartVideoRecording() {
    updateValue { cameraValue ->
        cameraValue.copy(
            isInitialized = true,
            isRecordingVideo = true,
            isRecordingPaused = false,
            recordingOrientation = cameraValue.resolveRecordingOrientation(),
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.finishStopVideoRecordingSuccess() {
    updateValue { cameraValue ->
        cameraValue.copy(
            isRecordingVideo = false,
            isRecordingPaused = false,
            recordingOrientation = null,
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.finishPauseVideoRecording() {
    updateValue { cameraValue ->
        cameraValue.copy(
            isRecordingVideo = true,
            isRecordingPaused = true,
            recordingOrientation = cameraValue.recordingOrientation ?: cameraValue.resolveRecordingOrientation(),
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.finishResumeVideoRecording() {
    updateValue { cameraValue ->
        cameraValue.copy(
            isRecordingVideo = true,
            isRecordingPaused = false,
            recordingOrientation = cameraValue.recordingOrientation ?: cameraValue.resolveRecordingOrientation(),
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.failVideoRecordingNotReady(
    message: String = "Camera is not ready for video recording.",
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isRecordingVideo = false,
            isRecordingPaused = false,
            recordingOrientation = null,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_VIDEO_RECORDING_NOT_READY,
        message = message,
    )
}

internal fun MutableCameraStateController.failStartVideoRecording(
    message: String,
    cause: Throwable? = null,
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isRecordingVideo = false,
            isRecordingPaused = false,
            recordingOrientation = null,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_START_VIDEO_RECORDING_FAILED,
        message = message,
        cause = cause,
    )
}

internal fun MutableCameraStateController.failStopVideoRecording(
    message: String,
    cause: Throwable? = null,
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isRecordingVideo = false,
            isRecordingPaused = false,
            recordingOrientation = null,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_STOP_VIDEO_RECORDING_FAILED,
        message = message,
        cause = cause,
    )
}

internal fun MutableCameraStateController.failVideoRecordingControl(
    message: String,
    cause: Throwable? = null,
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_START_VIDEO_RECORDING_FAILED,
        message = message,
        cause = cause,
    )
}

internal fun MutableCameraStateController.failVideoRecordingAlreadyPaused(): CameraException {
    return CameraException(
        code = CAMERA_ERROR_VIDEO_RECORDING_ALREADY_PAUSED,
        message = "Video recording is already paused.",
    )
}

internal fun MutableCameraStateController.failVideoRecordingNotPaused(): CameraException {
    return CameraException(
        code = CAMERA_ERROR_VIDEO_RECORDING_NOT_PAUSED,
        message = "Video recording is not paused.",
    )
}

internal fun MutableCameraStateController.beginStartImageStreamOrThrow() {
    if (value.isStreamingImages) {
        throw CameraException(
            code = CAMERA_ERROR_IMAGE_STREAM_ALREADY_ACTIVE,
            message = "An image stream is already active.",
        )
    }
    if (!value.isInitialized || value.isRecordingVideo) {
        throw failImageStreamNotReady()
    }
    updateValue { cameraValue ->
        cameraValue.copy(
            isStreamingImages = true,
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.finishStartImageStream() {
    updateValue { cameraValue ->
        cameraValue.copy(
            isStreamingImages = true,
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.finishStopImageStreamSuccess() {
    updateValue { cameraValue ->
        cameraValue.copy(
            isStreamingImages = false,
            hasError = false,
            errorDescription = null,
        )
    }
}

internal fun MutableCameraStateController.failImageStreamNotReady(
    message: String = "Camera is not ready for image stream.",
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isStreamingImages = false,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_IMAGE_STREAM_NOT_READY,
        message = message,
    )
}

internal fun MutableCameraStateController.failSetFLashModeNotReady(
    message: String,
    cause: Throwable? = null
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(

        )
    }
    return CameraException(
        code = CAMERA_ERROR_SET_FLASH_MODE_FAILED,
        message = message,
        cause = cause,
    )
}

internal fun MutableCameraStateController.failStartImageStream(
    message: String,
    cause: Throwable? = null,
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isStreamingImages = false,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_START_IMAGE_STREAM_FAILED,
        message = message,
        cause = cause,
    )
}

internal fun MutableCameraStateController.failStopImageStream(
    message: String,
    cause: Throwable? = null,
): CameraException {
    updateValue { cameraValue ->
        cameraValue.copy(
            isStreamingImages = false,
            hasError = true,
            errorDescription = message,
        )
    }
    return CameraException(
        code = CAMERA_ERROR_STOP_IMAGE_STREAM_FAILED,
        message = message,
        cause = cause,
    )
}

internal fun cameraFeatureNotImplemented(feature: String): Nothing {
    throw CameraException(
        code = "camera-feature-not-implemented",
        message = "$feature is not implemented yet.",
    )
}
