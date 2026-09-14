/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.platform.scheduleOhosSnapshotWrite
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Default timeout for fire-and-forget ArkTS RPCs (list cameras, controls). */
private const val ARKTS_RPC_TIMEOUT_MS = 5_000L

/** Longer timeout for media ops that may involve session rebuild. */
private const val ARKTS_MEDIA_TIMEOUT_MS = 15_000L

private const val CAMERA_ERROR_ARKTS_TIMEOUT = "camera-arkts-timeout"

/**
 * Await an ArkTS messenger callback with timeout and cancellation.
 *
 * Bare [kotlin.coroutines.suspendCoroutine] is not cancellable: wrapping it in
 * [withTimeoutOrNull] alone does not unblock hung waiters. This helper uses
 * [suspendCancellableCoroutine] so timeout/cancel actually completes the suspend.
 */
private suspend fun <T> awaitArkTsResult(
    timeoutMs: Long = ARKTS_RPC_TIMEOUT_MS,
    timeoutMessage: String = "Timed out waiting for camera ArkTS response.",
    // Must NOT be `suspend`: suspendCancellableCoroutine's builder is a regular lambda.
    // Call sites only register ArkTS callbacks + invokeOnCancellation (no suspend calls).
    block: CancellableContinuation<T>.() -> Unit,
): T {
    val value = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            continuation.block()
        }
    }
    return value ?: throw CameraException(
        code = CAMERA_ERROR_ARKTS_TIMEOUT,
        message = timeoutMessage,
    )
}

private fun <T> CancellableContinuation<T>.resumeActive(value: T) {
    if (isActive) {
        resume(value) {}
    }
}

private fun <T> CancellableContinuation<T>.resumeActiveWithException(error: Throwable) {
    if (isActive) {
        resumeWithException(error)
    }
}

actual suspend fun availableCameras(): List<CameraDescription> {
    // Non-composable API: resolve via host registration (ComposeArkUIViewContainer),
    // not a composition-written last-known cache (unsafe across multi-preview).
    val cameraManager = findRegisteredCameraManager()
        ?: throw CameraException(
            code = "camera-manager-unavailable",
            message = "Camera manager is unavailable. Call rememberCameraController/initialize first.",
        )
    if (!cameraManager.isLifecycleReady()) {
        throw failCameraNotInitialized()
    }
    return awaitArkTsResult(
        timeoutMs = ARKTS_RPC_TIMEOUT_MS,
        timeoutMessage = "Timed out waiting for available cameras from ArkTS.",
    ) {
        val requestId = cameraManager.getAvailableCameras { message ->
            val cameras = parseAvailableCameras(message)
            kLog.d("Camera", "availableCameras count=${cameras.size} messageLength=${message.length}")
            resumeActive(cameras)
        }
        invokeOnCancellation {
            cameraManager.clearAvailableCamerasCallback(requestId)
        }
    }
}

@OptIn(InternalComposeUiApi::class)
@Composable
actual fun rememberCameraController(): CameraController {
    val viewController = LocalArkUIViewController.current
    val cameraManager = remember(viewController) {
        obtainCameraManager(viewController as BasicArkUIViewController).also { retainCameraManager(it) }
    }
    val controller = remember(cameraManager) {
        OhosCameraController(cameraManager)
    }
    // Composition leave must release image stream / recording / preview. CameraPreview.onDispose
    // only stops preview (surface ownership), so streams would otherwise leak until process exit.
    // Use non-suspending best-effort cleanup: onDispose cannot safely block waiting for ArkTS.
    // Bridge teardown is ref-counted: last CameraController release destroys the shared proxy.
    DisposableEffect(controller) {
        onDispose {
            controller.disposeFromComposition()
        }
    }
    return controller
}

internal class OhosCameraController(
    private val cameraManager: CameraManager
) : MutableCameraStateController {
    /** Published snapshot state observed by composition. */
    private var cameraValue by mutableStateOf(CameraValue())
    /**
     * Latest value applied via [updateValue] but not yet written to [cameraValue].
     * Sync readers of [value] see this immediately; composition notifies on next vsync publish.
     */
    private var pendingCameraValue: CameraValue? = null
    private var publishScheduled = false
    private var isLifecycleInitialized by mutableStateOf(false)
    private var pendingVideoAvailableCallback: ((XFile) -> Unit)? = null
    private var imageStreamFrameCallback: ((CameraImage) -> Unit)? = null
    /** Ensures dispose() and disposeFromComposition() only release the shared bridge once. */
    private var bridgeReleased = false

    override val value: CameraValue
        get() {
            // Read published first so composition still observes the snapshot state.
            val published = cameraValue
            return pendingCameraValue ?: published
        }

    override fun updateValue(transform: (CameraValue) -> CameraValue) {
        val current = pendingCameraValue ?: cameraValue
        val next = transform(current)
        // Structural equality: skip schedule when fields are unchanged.
        if (next == current) return
        pendingCameraValue = next
        scheduleCameraValuePublish()
    }

    private fun scheduleCameraValuePublish() {
        if (publishScheduled) return
        publishScheduled = true
        scheduleOhosSnapshotWrite {
            flushPendingCameraValue()
        }
    }

    private fun flushPendingCameraValue() {
        publishScheduled = false
        if (bridgeReleased) {
            pendingCameraValue = null
            return
        }
        val pending = pendingCameraValue ?: return
        pendingCameraValue = null
        if (pending != cameraValue) {
            cameraValue = pending
        }
    }

    private fun clearPendingCameraValuePublish() {
        publishScheduled = false
        pendingCameraValue = null
    }

    /** Lifecycle-boundary write: drop deferred publish and assign snapshot immediately. */
    private fun publishCameraValueNow(next: CameraValue) {
        clearPendingCameraValuePublish()
        if (next != cameraValue) {
            cameraValue = next
        }
    }

    override fun isLifecycleReady(): Boolean = isLifecycleInitialized

    override suspend fun initialize() {
        // Build ArkTS CameraProxy (Flutter create/initialize equivalent). Required before Preview/RPCs.
        cameraManager.ensureBridge()
        cameraManager.markLifecycleReady()
        isLifecycleInitialized = true
        publishCameraValueNow(
            value.copy(
                isPreviewPaused = false,
                previewPauseOrientation = null,
                hasError = false,
                errorDescription = null,
            )
        )
    }

    override suspend fun dispose() {
        isLifecycleInitialized = false
        releaseCameraResources()
        releaseBridge()
        pendingVideoAvailableCallback = null
        publishCameraValueNow(CameraValue())
    }

    /**
     * Best-effort release when leaving composition. Must not suspend or block the UI thread:
     * ArkTS stop callbacks may need the same thread, so waiting here can deadlock.
     */
    internal fun disposeFromComposition() {
        isLifecycleInitialized = false
        imageStreamFrameCallback = null
        pendingVideoAvailableCallback = null
        val wasRecording = value.isRecordingVideo
        // Always stop image stream so ArkTS drops any retained frame callback.
        cameraManager.stopImageStream { /* best-effort */ }
        if (wasRecording) {
            cameraManager.stopVideoRecording { /* best-effort */ }
        }
        cameraManager.stopPreview()
        // Ref-counted: last CameraController release tears down ArkTS CameraProxy.
        releaseBridge()
        publishCameraValueNow(CameraValue())
    }

    private fun releaseBridge() {
        if (bridgeReleased) {
            return
        }
        bridgeReleased = true
        cameraManager.destroy()
    }

    internal suspend fun releaseCameraResources() {
        imageStreamFrameCallback = null
        if (value.isRecordingVideo) {
            awaitArkTsResult(
                timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
                timeoutMessage = "Timed out stopping video recording on dispose.",
            ) {
                cameraManager.stopVideoRecording {
                    finishStopVideoRecordingSuccess()
                    resumeActive(Unit)
                }
                invokeOnCancellation { cameraManager.clearStopVideoRecordingCallback() }
            }
        }
        awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out stopping image stream on dispose.",
        ) {
            cameraManager.stopImageStream {
                finishStopImageStreamSuccess()
                resumeActive(Unit)
            }
            invokeOnCancellation { cameraManager.clearStopImageStreamCallback() }
        }
        cameraManager.stopPreview()
        updateValue { value ->
            value.copy(
                isInitialized = false,
                isStreamingImages = false,
                isRecordingVideo = false,
                isRecordingPaused = false,
                recordingOrientation = null,
            )
        }
    }

    override suspend fun setDescription(description: CameraDescription) {
        requireLifecycleReady()
        // Reject the caller's requested lens before resolveCameraSelection can silently
        // remap FRONT → BACK when availableCameras is non-empty.
        val current = value
        if (description.lensDirection == CameraLensDirection.FRONT &&
            !current.isFrontCameraAvailable
        ) {
            throw failFrontCameraUnavailable()
        }
        val resolved = if (current.availableCameras.isNotEmpty()) {
            FoldableOrientationHelper.resolveCameraSelection(
                current = description,
                availableCameras = current.availableCameras,
                isFrontCameraAvailable = current.isFrontCameraAvailable,
            ) ?: description
        } else {
            description
        }
        updateValue {
            it.copy(description = resolved, hasError = false, errorDescription = null)
        }
    }

    internal suspend fun autoSwitchToCamera(target: CameraDescription) {
        if (value.description?.id == target.id) {
            return
        }
        setDescription(target)
    }

    /**
     * Wait for preview ready, pre-request media-library permissions, then wait again so a
     * permission dialog cannot interrupt Photo→Video session rebuild (SESSION_NOT_CONFIG).
     */
    private suspend fun ensureReadyForVideoRecording() {
        // Wait for preview ready before showing any media-permission dialog.
        awaitPreviewInitializedOrThrow()
        // Permission dialogs are user-driven; do not apply a short RPC timeout.
        val captureGranted = suspendCancellableCoroutine { continuation ->
            cameraManager.requestCapturePermission { granted ->
                if (continuation.isActive) {
                    continuation.resume(granted) {}
                }
            }
        }
        if (!captureGranted) {
            throw failVideoRecordingNotReady(
                "Media library permission denied. Grant album access before recording video."
            )
        }
        // Permission dialog may pause/resume the Ability and tear down preview — wait again.
        awaitPreviewInitializedOrThrow()
        updateValue {
            it.copy(
                hasError = false,
                errorDescription = null,
            )
        }
    }

    private suspend fun awaitPreviewInitializedOrThrow() {
        val becameReady = withTimeoutOrNull(PREPARE_VIDEO_READY_TIMEOUT_MS) {
            while (!value.isInitialized) {
                delay(PREPARE_VIDEO_READY_POLL_MS)
            }
            true
        } == true
        if (!becameReady) {
            throw failVideoRecordingNotReady(
                "Camera is not ready for video recording (preview not initialized within timeout)."
            )
        }
    }

    override suspend fun pausePreview() {
        requireLifecycleReady()
        cameraManager.stopPreview()
        publishCameraValueNow(
            value.copy(
                isPreviewPaused = true,
                previewPauseOrientation = value.resolvePreviewPauseOrientation(),
            )
        )
    }

    override suspend fun resumePreview() {
        requireLifecycleReady()
        publishCameraValueNow(
            value.copy(
                isPreviewPaused = false,
                previewPauseOrientation = null,
            )
        )
    }

    override suspend fun takePicture(): XFile {
        requireLifecycleReady()
        beginTakePictureOrThrow()
        return awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out waiting for takePicture result.",
        ) {
            cameraManager.takePicture { result ->
                result.onSuccess { path ->
                    finishTakePictureSuccess()
                    resumeActive(XFile(path = path, mimeType = "image/jpeg"))
                }.onFailure { throwable ->
                    resumeActiveWithException(
                        failTakePicture(
                            message = throwable.message ?: "Take picture failed.",
                            cause = throwable,
                        )
                    )
                }
            }
            invokeOnCancellation { cameraManager.clearTakePictureCallback() }
        }
    }

    override suspend fun startVideoRecording(onAvailable: ((XFile) -> Unit)?) {
        requireLifecycleReady()
        ensureReadyForVideoRecording()
        beginStartVideoRecordingOrThrow()
        pendingVideoAvailableCallback = onAvailable
        return awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out waiting for startVideoRecording result.",
        ) {
            cameraManager.startVideoRecording { result ->
                result.onSuccess {
                    finishStartVideoRecording()
                    resumeActive(Unit)
                }.onFailure { throwable ->
                    pendingVideoAvailableCallback = null
                    resumeActiveWithException(
                        failStartVideoRecording(
                            message = throwable.message ?: "Start video recording failed.",
                            cause = throwable,
                        )
                    )
                }
            }
            invokeOnCancellation {
                pendingVideoAvailableCallback = null
                cameraManager.clearStartVideoRecordingCallback()
            }
        }
    }

    override suspend fun stopVideoRecording(): XFile {
        if (!value.isRecordingVideo) {
            throw CameraException(
                code = CAMERA_ERROR_VIDEO_RECORDING_NOT_ACTIVE,
                message = "No active video recording to stop.",
            )
        }
        return awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out waiting for stopVideoRecording result.",
        ) {
            cameraManager.stopVideoRecording { result ->
                result.onSuccess { path ->
                    val videoFile = XFile(path = path, mimeType = "video/mp4")
                    finishStopVideoRecordingSuccess()
                    pendingVideoAvailableCallback?.invoke(videoFile)
                    pendingVideoAvailableCallback = null
                    resumeActive(videoFile)
                }.onFailure { throwable ->
                    pendingVideoAvailableCallback = null
                    resumeActiveWithException(
                        failStopVideoRecording(
                            message = throwable.message ?: "Stop video recording failed.",
                            cause = throwable,
                        )
                    )
                }
            }
            invokeOnCancellation {
                pendingVideoAvailableCallback = null
                cameraManager.clearStopVideoRecordingCallback()
            }
        }
    }

    override suspend fun pauseVideoRecording() {
        if (!value.isRecordingVideo) {
            throw CameraException(
                code = CAMERA_ERROR_VIDEO_RECORDING_NOT_ACTIVE,
                message = "No active video recording to pause.",
            )
        }
        if (value.isRecordingPaused) {
            throw failVideoRecordingAlreadyPaused()
        }
        return awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out waiting for pauseVideoRecording result.",
        ) {
            cameraManager.pauseVideoRecording { result ->
                result.onSuccess {
                    finishPauseVideoRecording()
                    resumeActive(Unit)
                }.onFailure { throwable ->
                    resumeActiveWithException(
                        failVideoRecordingControl(
                            message = throwable.message ?: "Pause video recording failed.",
                            cause = throwable,
                        )
                    )
                }
            }
            invokeOnCancellation { cameraManager.clearPauseVideoRecordingCallback() }
        }
    }

    override suspend fun resumeVideoRecording() {
        if (!value.isRecordingVideo) {
            throw CameraException(
                code = CAMERA_ERROR_VIDEO_RECORDING_NOT_ACTIVE,
                message = "No active video recording to resume.",
            )
        }
        if (!value.isRecordingPaused) {
            throw failVideoRecordingNotPaused()
        }
        return awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out waiting for resumeVideoRecording result.",
        ) {
            cameraManager.resumeVideoRecording { result ->
                result.onSuccess {
                    finishResumeVideoRecording()
                    resumeActive(Unit)
                }.onFailure { throwable ->
                    resumeActiveWithException(
                        failVideoRecordingControl(
                            message = throwable.message ?: "Resume video recording failed.",
                            cause = throwable,
                        )
                    )
                }
            }
            invokeOnCancellation { cameraManager.clearResumeVideoRecordingCallback() }
        }
    }

    override suspend fun startImageStream(onAvailable: (CameraImage) -> Unit) {
        requireLifecycleReady()
        beginStartImageStreamOrThrow()
        imageStreamFrameCallback = onAvailable
        return awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out waiting for startImageStream result.",
        ) {
            cameraManager.startImageStream(
                onFrame = { payload ->
                    parseCameraImage(payload)?.let { frame ->
                        imageStreamFrameCallback?.invoke(frame)
                    }
                },
                onResult = { result ->
                    result.onSuccess {
                        finishStartImageStream()
                        resumeActive(Unit)
                    }.onFailure { throwable ->
                        imageStreamFrameCallback = null
                        resumeActiveWithException(
                            failStartImageStream(
                                message = throwable.message ?: "Start image stream failed.",
                                cause = throwable,
                            )
                        )
                    }
                },
            )
            invokeOnCancellation {
                imageStreamFrameCallback = null
                cameraManager.clearStartImageStreamCallback()
            }
        }
    }

    override suspend fun stopImageStream() {
        imageStreamFrameCallback = null
        return awaitArkTsResult(
            timeoutMs = ARKTS_MEDIA_TIMEOUT_MS,
            timeoutMessage = "Timed out waiting for stopImageStream result.",
        ) {
            cameraManager.stopImageStream {
                finishStopImageStreamSuccess()
                resumeActive(Unit)
            }
            invokeOnCancellation { cameraManager.clearStopImageStreamCallback() }
        }
    }

    override suspend fun setFlashMode(flashMode: FlashMode) {
        requireLifecycleReady()
        if (!value.isInitialized) {
            throw CameraException(
                code = CAMERA_ERROR_SET_FLASH_MODE_NOT_READY,
                message = "Camera hasn't been initialized before set flash mode.",
            )
        }
        awaitControlResult { onResult ->
            cameraManager.setFlashMode(flashMode.name.lowercase(), onResult)
        }
        updateValue { it.copy(flashMode = flashMode) }
    }

    override suspend fun setFocusMode(focusMode: FocusMode) {
        requireLifecycleReady()
        ensureCameraControlReady()
        awaitControlResult { onResult ->
            cameraManager.setFocusMode(focusMode.name.lowercase(), onResult)
        }
        updateValue { it.copy(focusMode = focusMode) }
    }

    override suspend fun setFocusPoint(point: Offset?) {
        requireLifecycleReady()
        ensureCameraControlReady()
        awaitControlResult { onResult ->
            cameraManager.setFocusPoint(
                x = point?.x?.toDouble(),
                y = point?.y?.toDouble(),
                reset = point == null,
                onResult = onResult,
            )
        }
    }

    override suspend fun setExposureMode(exposureMode: ExposureMode) {
        requireLifecycleReady()
        ensureCameraControlReady()
        awaitControlResult { onResult ->
            cameraManager.setExposureMode(exposureMode.name.lowercase(), onResult)
        }
        updateValue { it.copy(exposureMode = exposureMode) }
    }

    override suspend fun setExposurePoint(point: Offset?) {
        requireLifecycleReady()
        ensureCameraControlReady()
        awaitControlResult { onResult ->
            cameraManager.setExposurePoint(
                x = point?.x?.toDouble(),
                y = point?.y?.toDouble(),
                reset = point == null,
                onResult = onResult,
            )
        }
    }

    override suspend fun setExposureOffset(offset: Double): Double {
        requireLifecycleReady()
        ensureCameraControlReady()
        return awaitArkTsResult(
            timeoutMessage = "Timed out waiting for setExposureOffset result.",
        ) {
            val requestId = cameraManager.setExposureOffset(offset) { result ->
                result.onSuccess { resumeActive(it) }
                    .onFailure { resumeActiveWithException(mapControlError(it)) }
            }
            invokeOnCancellation { cameraManager.cancelControlRequest(requestId) }
        }
    }

    override suspend fun getMinExposureOffset(): Double =
        queryExposureOffsetRange().min

    override suspend fun getMaxExposureOffset(): Double =
        queryExposureOffsetRange().max

    override suspend fun getExposureOffsetStepSize(): Double =
        queryExposureOffsetRange().step

    override suspend fun setZoomLevel(zoom: Double) {
        requireLifecycleReady()
        ensureCameraControlReady()
        awaitControlResult { onResult ->
            cameraManager.setZoomLevel(zoom, onResult)
        }
    }

    override suspend fun getMinZoomLevel(): Double =
        queryZoomRange().min

    override suspend fun getMaxZoomLevel(): Double =
        queryZoomRange().max

    private fun requireLifecycleReady() {
        if (!isLifecycleInitialized) {
            throw failCameraNotInitialized()
        }
    }

    private fun ensureCameraControlReady() {
        if (!value.isInitialized) {
            throw CameraException(
                code = CAMERA_ERROR_CAMERA_CONTROL,
                message = "Camera is not ready for control operations.",
            )
        }
    }

    private suspend fun awaitControlResult(
        register: (onResult: (Result<Unit>) -> Unit) -> Int,
    ) {
        awaitArkTsResult(timeoutMessage = "Timed out waiting for camera control result.") {
            val requestId = register { result ->
                result.onSuccess { resumeActive(Unit) }
                    .onFailure { resumeActiveWithException(mapControlError(it)) }
            }
            invokeOnCancellation { cameraManager.cancelControlRequest(requestId) }
        }
    }

    private suspend fun queryExposureOffsetRange(): ExposureOffsetRange {
        if (value.isInitialized && value.maxExposureOffset > value.minExposureOffset) {
            return ExposureOffsetRange(
                min = value.minExposureOffset,
                max = value.maxExposureOffset,
                step = value.exposureOffsetStepSize,
                current = 0.0,
            )
        }
        return awaitArkTsResult(
            timeoutMessage = "Timed out waiting for exposure offset range.",
        ) {
            cameraManager.getExposureOffsetRange { result ->
                result.onSuccess { range ->
                    updateValue {
                        it.copy(
                            minExposureOffset = range.min,
                            maxExposureOffset = range.max,
                            exposureOffsetStepSize = range.step,
                        )
                    }
                    resumeActive(range)
                }.onFailure { throwable ->
                    resumeActiveWithException(mapControlError(throwable))
                }
            }
            invokeOnCancellation { cameraManager.clearExposureOffsetRangeCallback() }
        }
    }

    private suspend fun queryZoomRange(): ZoomRange {
        if (value.isInitialized && value.maxZoomLevel > value.minZoomLevel) {
            return ZoomRange(
                min = value.minZoomLevel,
                max = value.maxZoomLevel,
                current = 1.0,
            )
        }
        return awaitArkTsResult(
            timeoutMessage = "Timed out waiting for zoom range.",
        ) {
            cameraManager.getZoomRange { result ->
                result.onSuccess { range ->
                    updateValue {
                        it.copy(
                            minZoomLevel = range.min,
                            maxZoomLevel = range.max,
                        )
                    }
                    resumeActive(range)
                }.onFailure { throwable ->
                    resumeActiveWithException(mapControlError(throwable))
                }
            }
            invokeOnCancellation { cameraManager.clearZoomRangeCallback() }
        }
    }

    private fun mapControlError(throwable: Throwable): CameraException {
        return CameraException(
            code = CAMERA_ERROR_CAMERA_CONTROL,
            message = throwable.message ?: "Camera control operation failed.",
            cause = throwable,
        )
    }

    override suspend fun lockCaptureOrientation(orientation: DeviceOrientation?) {
        requireLifecycleReady()
        val locked = orientation ?: value.deviceOrientation
        updateValue {
            it.copy(
                isCaptureOrientationLocked = true,
                lockedCaptureOrientation = locked,
            )
        }
        cameraManager.setCaptureOrientationLocked(locked.name.lowercase())
    }

    override suspend fun unlockCaptureOrientation() {
        requireLifecycleReady()
        updateValue {
            it.copy(
                isCaptureOrientationLocked = false,
                lockedCaptureOrientation = null,
            )
        }
        cameraManager.setCaptureOrientationLocked(null)
    }

    private companion object {
        private const val PREPARE_VIDEO_READY_TIMEOUT_MS = 5_000L
        private const val PREPARE_VIDEO_READY_POLL_MS = 50L
    }
}

private fun parseAvailableCameras(message: String): List<CameraDescription> {
    val camerasArrayRegex = Regex("\"cameras\"\\s*:\\s*\\[(.*)]", RegexOption.DOT_MATCHES_ALL)
    val camerasArrayBody = camerasArrayRegex.find(message)?.groupValues?.getOrNull(1) ?: run {
        kLog.w("Camera", "availableCameras parse failed: cameras array missing, messageLength=${message.length}")
        return emptyList()
    }
    val objectRegex = Regex("\\{[^{}]*}")
    val matches = objectRegex.findAll(camerasArrayBody).toList()
    return matches.mapNotNull { match ->
        val objectText = match.value
        val id = parseStringField(objectText, "id") ?: run {
            kLog.d("Camera", "availableCameras skip object without id, objectLength=${objectText.length}")
            return@mapNotNull null
        }
        val name = parseStringField(objectText, "label")
            ?: parseStringField(objectText, "name")
            ?: "Camera"
        val facingRaw = parseStringField(objectText, "facing")
        val orientation = parseIntField(objectText, "orientation") ?: 0
        val positionTag = parseStringField(objectText, "positionTag")
        val cameraType = parseStringField(objectText, "cameraType")
        val connectionType = parseStringField(objectText, "connectionType")
        val hostDeviceName = parseStringField(objectText, "hostDeviceName")
        CameraDescription(
            id = id,
            name = name,
            lensDirection = when (facingRaw?.lowercase()) {
                "front" -> CameraLensDirection.FRONT
                "back" -> CameraLensDirection.BACK
                "external" -> CameraLensDirection.EXTERNAL
                else -> CameraLensDirection.UNKNOWN
            },
            sensorOrientation = orientation,
            positionTag = positionTag,
            cameraType = cameraType,
            connectionType = connectionType,
            hostDeviceName = hostDeviceName,
        )
    }.toList()
}

private fun parseStringField(message: String, field: String): String? {
    val regex = Regex("\"" + field + "\"\\s*:\\s*\"([^\"]*)\"")
    val match = regex.find(message) ?: return null
    return match.groupValues.getOrNull(1)
}

private fun parseIntField(message: String, field: String): Int? {
    val regex = Regex("\"" + field + "\"\\s*:\\s*(-?\\d+)")
    val match = regex.find(message) ?: return null
    return match.groupValues.getOrNull(1)?.toIntOrNull()
}

private fun parseCameraImage(message: String): CameraImage? {
    val width = parseIntField(message, "width") ?: return null
    val height = parseIntField(message, "height") ?: return null
    val rawFormat = parseIntField(message, "format") ?: -1
    val planes = buildList {
        parseCameraImagePlane(message, "y")?.let(::add)
        parseCameraImagePlane(message, "u")?.let(::add)
        parseCameraImagePlane(message, "v")?.let(::add)
        parseCameraImagePlane(message, "jpeg")?.let(::add)
    }
    if (planes.isEmpty()) {
        return null
    }
    return CameraImage(
        width = width,
        height = height,
        format = when (rawFormat) {
            2000 -> ImageFormatGroup.JPEG
            1003, 1000 -> ImageFormatGroup.YUV420
            3 -> ImageFormatGroup.BGRA8888
            else -> ImageFormatGroup.UNKNOWN
        },
        planes = planes,
    )
}

private fun parseCameraImagePlane(message: String, prefix: String): CameraImagePlane? {
    val bytesBase64 = parseStringField(message, "${prefix}Bytes") ?: return null
    val bytes = decodeBase64(bytesBase64)
    if (bytes.isEmpty()) {
        return null
    }
    return CameraImagePlane(
        bytes = bytes,
        bytesPerRow = parseIntField(message, "${prefix}RowStride") ?: 0,
        bytesPerPixel = parseIntField(message, "${prefix}PixelStride"),
        height = parseIntField(message, "${prefix}Height"),
        width = parseIntField(message, "${prefix}Width"),
    )
}

private fun decodeBase64(value: String): ByteArray {
    if (value.isEmpty()) {
        return ByteArray(0)
    }
    val normalized = value.filterNot(Char::isWhitespace)
    val base64Chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val decodeTable = IntArray(256) { -1 }
    base64Chars.forEachIndexed { index, ch ->
        decodeTable[ch.code] = index
    }
    val output = ByteArray((normalized.length * 3) / 4)
    var outputIndex = 0
    var cursor = 0
    while (cursor < normalized.length) {
        val c0 = normalized[cursor++]
        val c1 = normalized.getOrNull(cursor++) ?: '='
        val c2 = normalized.getOrNull(cursor++) ?: '='
        val c3 = normalized.getOrNull(cursor++) ?: '='

        val b0 = decodeTable.getOrElse(c0.code) { -1 }
        val b1 = decodeTable.getOrElse(c1.code) { -1 }
        val b2 = if (c2 == '=') -1 else decodeTable.getOrElse(c2.code) { -1 }
        val b3 = if (c3 == '=') -1 else decodeTable.getOrElse(c3.code) { -1 }
        if (b0 < 0 || b1 < 0) {
            break
        }
        val triple = (b0 shl 18) or (b1 shl 12) or ((maxOf(b2, 0)) shl 6) or maxOf(b3, 0)
        output[outputIndex++] = ((triple shr 16) and 0xFF).toByte()
        if (c2 != '=') {
            output[outputIndex++] = ((triple shr 8) and 0xFF).toByte()
        }
        if (c3 != '=') {
            output[outputIndex++] = (triple and 0xFF).toByte()
        }
    }
    return output.copyOf(min(outputIndex, output.size))
}
