/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.ui.arkui.messenger.MessengerOwner
import androidx.compose.ui.arkui.messenger.onReceive
import androidx.compose.ui.arkui.messenger.send
import androidx.compose.ui.graphics.kLog

data class CameraCapabilities(
    val hasFlash: Boolean = false,
    val flashModes: List<String> = emptyList(),
    val focusModes: List<String> = emptyList(),
    val exposurePointSupported: Boolean = false,
    val focusPointSupported: Boolean = false,
    val minZoom: Double = 1.0,
    val maxZoom: Double = 1.0,
    val minExposureOffset: Double = 0.0,
    val maxExposureOffset: Double = 0.0,
    val exposureOffsetStep: Double = 0.5,
)

data class CameraReadyInfo(
    val cameraId: String?,
    val capabilities: CameraCapabilities?,
)

data class ExposureOffsetRange(
    val min: Double,
    val max: Double,
    val step: Double,
    val current: Double,
)

data class ZoomRange(
    val min: Double,
    val max: Double,
    val current: Double,
)

class CameraManager internal constructor(
    messengerOwner: MessengerOwner
) : MessengerOwner by messengerOwner {

    /**
     * Set by [CameraController.initialize] after [ensureBridge]; cleared on dispose/destroy.
     * Distinct from preview-ready ([CameraReadyInfo] / EVENT_READY).
     */
    private var lifecycleReady: Boolean = false

    fun markLifecycleReady() {
        lifecycleReady = true
    }

    fun clearLifecycleReady() {
        lifecycleReady = false
    }

    fun isLifecycleReady(): Boolean = lifecycleReady

    private var permissionCallback: ((Boolean) -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null
    private var readyCallback: ((CameraReadyInfo) -> Unit)? = null
    private var pictureTakenCallback: ((Result<String>) -> Unit)? = null
    private var availableCamerasRequestId = 0
    private var availableCamerasCallback: Pair<Int, (String) -> Unit>? = null
    private var videoRecordingStartedCallback: ((Result<Unit>) -> Unit)? = null
    private var videoRecordingPausedCallback: ((Result<Unit>) -> Unit)? = null
    private var videoRecordingResumedCallback: ((Result<Unit>) -> Unit)? = null
    private var videoRecordingStoppedCallback: ((Result<String>) -> Unit)? = null
    private var imageStreamStartedCallback: ((Result<Unit>) -> Unit)? = null
    private var imageStreamStoppedCallback: ((Result<Unit>) -> Unit)? = null
    private var imageStreamFrameCallback: ((String) -> Unit)? = null

    private val pendingControlCallbacks = mutableMapOf<Int, (Result<Unit>) -> Unit>()
    private val pendingExposureOffsetCallbacks = mutableMapOf<Int, (Result<Double>) -> Unit>()
    private var pendingExposureRangeCallback: ((Result<ExposureOffsetRange>) -> Unit)? = null
    private var pendingZoomRangeCallback: ((Result<ZoomRange>) -> Unit)? = null
    private var nextRequestId = 0

    init {
        messenger.onReceive(EVENT_PERMISSION_RESULT) { message ->
            val granted = parseBooleanField(message, "granted") ?: (message == "true")
            kLog.d("CameraManager", "EVENT_PERMISSION_RESULT granted=$granted")
            val callback = permissionCallback
            permissionCallback = null
            callback?.invoke(granted)
            ""
        }
        messenger.onReceive(EVENT_PICTURE_TAKEN) { message ->
            val path = parseStringField(message, "path")
                ?: parseStringField(message, "uri")
                ?: message
            pictureTakenCallback?.invoke(Result.success(path))
            pictureTakenCallback = null
            ""
        }
        messenger.onReceive(EVENT_ERROR) { message ->
            val parsedDetail = parseStringField(message, "message")
            val errorMessage = parsedDetail ?: message
            when {
                parsedDetail != null ->
                    kLog.e("CameraManager", "EVENT_ERROR detail=$parsedDetail")
                !message.trimStart().startsWith("{") ->
                    kLog.e("CameraManager", "EVENT_ERROR detail=$message")
                else ->
                    kLog.e("CameraManager", "EVENT_ERROR messageLength=${message.length}")
            }
            val failure = Result.failure<Nothing>(IllegalStateException(errorMessage))
            when {
                videoRecordingStartedCallback != null -> {
                    videoRecordingStartedCallback?.invoke(failure)
                    videoRecordingStartedCallback = null
                }
                videoRecordingPausedCallback != null -> {
                    videoRecordingPausedCallback?.invoke(failure)
                    videoRecordingPausedCallback = null
                }
                videoRecordingResumedCallback != null -> {
                    videoRecordingResumedCallback?.invoke(failure)
                    videoRecordingResumedCallback = null
                }
                videoRecordingStoppedCallback != null -> {
                    videoRecordingStoppedCallback?.invoke(failure)
                    videoRecordingStoppedCallback = null
                }
                imageStreamStartedCallback != null -> {
                    imageStreamStartedCallback?.invoke(failure)
                    imageStreamStartedCallback = null
                }
                imageStreamStoppedCallback != null -> {
                    imageStreamStoppedCallback?.invoke(failure)
                    imageStreamStoppedCallback = null
                }
                pictureTakenCallback != null -> {
                    pictureTakenCallback?.invoke(failure)
                    pictureTakenCallback = null
                }
                availableCamerasCallback != null -> {
                    // ArkTS getAvailableCameras failures emit ERROR without RESULT; resume so
                    // suspend waiters do not hang forever.
                    availableCamerasCallback?.second?.invoke("""{"cameras":[]}""")
                    availableCamerasCallback = null
                }
                else -> errorCallback?.invoke(errorMessage)
            }
            ""
        }
        messenger.onReceive(EVENT_READY) { message ->
            val cameraId = parseStringField(message, "cameraId")
            val capabilities = parseCapabilities(message)
            kLog.d("CameraManager", "EVENT_READY cameraId=$cameraId hasCapabilities=${capabilities != null}")
            readyCallback?.invoke(CameraReadyInfo(cameraId = cameraId, capabilities = capabilities))
            ""
        }
        messenger.onReceive(EVENT_AVAILABLE_CAMERAS_RESULT) { message ->
            kLog.d("CameraManager", "EVENT_AVAILABLE_CAMERAS_RESULT messageLength=${message.length}")
            availableCamerasCallback?.second?.invoke(message)
            availableCamerasCallback = null
            ""
        }
        messenger.onReceive(EVENT_VIDEO_RECORDING_STARTED) { _ ->
            videoRecordingStartedCallback?.invoke(Result.success(Unit))
            videoRecordingStartedCallback = null
            ""
        }
        messenger.onReceive(EVENT_VIDEO_RECORDING_PAUSED) { _ ->
            videoRecordingPausedCallback?.invoke(Result.success(Unit))
            videoRecordingPausedCallback = null
            ""
        }
        messenger.onReceive(EVENT_VIDEO_RECORDING_RESUMED) { _ ->
            videoRecordingResumedCallback?.invoke(Result.success(Unit))
            videoRecordingResumedCallback = null
            ""
        }
        messenger.onReceive(EVENT_VIDEO_RECORDING_STOPPED) { message ->
            val path = parseStringField(message, "path")
                ?: parseStringField(message, "uri")
                ?: message
            videoRecordingStoppedCallback?.invoke(Result.success(path))
            videoRecordingStoppedCallback = null
            ""
        }
        messenger.onReceive(EVENT_IMAGE_STREAM_STARTED) { _ ->
            imageStreamStartedCallback?.invoke(Result.success(Unit))
            imageStreamStartedCallback = null
            ""
        }
        messenger.onReceive(EVENT_IMAGE_STREAM_STOPPED) { _ ->
            imageStreamStoppedCallback?.invoke(Result.success(Unit))
            imageStreamStoppedCallback = null
            ""
        }
        messenger.onReceive(EVENT_IMAGE_STREAM_FRAME) { message ->
            imageStreamFrameCallback?.invoke(message)
            ""
        }
        messenger.onReceive(EVENT_CONTROL_RESULT) { message ->
            val requestId = parseIntField(message, "requestId") ?: return@onReceive ""
            val success = parseBooleanField(message, "success") == true
            val errorCode = parseNestedIntField(message, "error", "code")
            val errorMessage = parseNestedStringField(message, "error", "message")
                ?: "Camera control operation failed."
            val detailedMessage = if (errorCode != null && !errorMessage.contains("code=")) {
                "$errorMessage (code=$errorCode)"
            } else {
                errorMessage
            }
            if (!success) {
                kLog.e("CameraManager", "EVENT_CONTROL_RESULT requestId=$requestId failed: $detailedMessage")
            }

            pendingExposureOffsetCallbacks.remove(requestId)?.let { callback ->
                if (success) {
                    val value = parseDoubleField(message, "value") ?: 0.0
                    callback(Result.success(value))
                } else {
                    callback(Result.failure(IllegalStateException(detailedMessage)))
                }
                return@onReceive ""
            }

            val callback = pendingControlCallbacks.remove(requestId)
            if (callback != null) {
                if (success) {
                    callback(Result.success(Unit))
                } else {
                    callback(Result.failure(IllegalStateException(detailedMessage)))
                }
            }
            ""
        }
        messenger.onReceive(EVENT_EXPOSURE_OFFSET_RANGE_RESULT) { message ->
            val range = ExposureOffsetRange(
                min = parseDoubleField(message, "min") ?: 0.0,
                max = parseDoubleField(message, "max") ?: 0.0,
                step = parseDoubleField(message, "step") ?: 0.5,
                current = parseDoubleField(message, "current") ?: 0.0,
            )
            pendingExposureRangeCallback?.invoke(Result.success(range))
            pendingExposureRangeCallback = null
            ""
        }
        messenger.onReceive(EVENT_ZOOM_RANGE_RESULT) { message ->
            val range = ZoomRange(
                min = parseDoubleField(message, "min") ?: 1.0,
                max = parseDoubleField(message, "max") ?: 1.0,
                current = parseDoubleField(message, "current") ?: 1.0,
            )
            pendingZoomRangeCallback?.invoke(Result.success(range))
            pendingZoomRangeCallback = null
            ""
        }
    }

    /**
     * Flutter-style: create ArkTS CameraProxy. Must be called from [CameraController.initialize]
     * before preview or other camera RPCs.
     */
    fun ensureBridge() {
        messenger.send(SEND_ENSURE_BRIDGE, "")
    }

    fun updateLayout(visible: Boolean, x: Float, y: Float, width: Float, height: Float) {
        val payload = jsonString(
            "visible" to visible,
            "x" to x,
            "y" to y,
            "width" to width,
            "height" to height
        )
        messenger.send(SEND_UPDATE_LAYOUT, payload)
    }

    fun startPreview(cameraId: String?) {
        val payload = if (cameraId.isNullOrBlank()) {
            "{}"
        } else {
            jsonString("cameraId" to cameraId)
        }
        messenger.send(SEND_INIT, payload)
        messenger.send(SEND_START_PREVIEW)
    }

    fun stopPreview() {
        messenger.send(SEND_STOP_PREVIEW)
    }

    fun requestPermission(onResult: (Boolean) -> Unit) {
        permissionCallback = onResult
        messenger.send(SEND_REQUEST_PERMISSION)
    }

    fun requestCapturePermission(onResult: (Boolean) -> Unit) {
        permissionCallback = onResult
        messenger.send(SEND_REQUEST_CAPTURE_PERMISSION)
    }

    fun setOnErrorListener(listener: ((String) -> Unit)?) {
        errorCallback = listener
    }

    fun setOnReadyListener(listener: ((CameraReadyInfo) -> Unit)?) {
        readyCallback = listener
    }

    fun takePicture(onResult: (Result<String>) -> Unit) {
        pictureTakenCallback = onResult
        messenger.send(SEND_TAKE_PICTURE)
    }

    fun clearTakePictureCallback() {
        pictureTakenCallback = null
    }

    /**
     * Registers [onResult] for the next available-cameras reply.
     * @return request id used with [clearAvailableCamerasCallback] on cancel/timeout.
     */
    fun getAvailableCameras(onResult: (String) -> Unit): Int {
        val requestId = ++availableCamerasRequestId
        availableCamerasCallback = requestId to onResult
        messenger.send(SEND_GET_AVAILABLE_CAMERAS)
        return requestId
    }

    /** Drops a pending available-cameras waiter only when [requestId] is still current. */
    fun clearAvailableCamerasCallback(requestId: Int) {
        val pending = availableCamerasCallback
        if (pending != null && pending.first == requestId) {
            availableCamerasCallback = null
        }
    }

    fun startVideoRecording(onResult: (Result<Unit>) -> Unit) {
        videoRecordingStartedCallback = onResult
        messenger.send(SEND_START_VIDEO_RECORDING)
    }

    fun clearStartVideoRecordingCallback() {
        videoRecordingStartedCallback = null
    }

    fun pauseVideoRecording(onResult: (Result<Unit>) -> Unit) {
        videoRecordingPausedCallback = onResult
        messenger.send(SEND_PAUSE_VIDEO_RECORDING)
    }

    fun clearPauseVideoRecordingCallback() {
        videoRecordingPausedCallback = null
    }

    fun resumeVideoRecording(onResult: (Result<Unit>) -> Unit) {
        videoRecordingResumedCallback = onResult
        messenger.send(SEND_RESUME_VIDEO_RECORDING)
    }

    fun clearResumeVideoRecordingCallback() {
        videoRecordingResumedCallback = null
    }

    fun stopVideoRecording(onResult: (Result<String>) -> Unit) {
        videoRecordingStoppedCallback = onResult
        messenger.send(SEND_STOP_VIDEO_RECORDING)
    }

    fun clearStopVideoRecordingCallback() {
        videoRecordingStoppedCallback = null
    }

    fun startImageStream(
        onFrame: (String) -> Unit,
        onResult: (Result<Unit>) -> Unit,
    ) {
        imageStreamFrameCallback = onFrame
        imageStreamStartedCallback = onResult
        messenger.send(SEND_START_IMAGE_STREAM)
    }

    fun clearStartImageStreamCallback() {
        imageStreamStartedCallback = null
    }

    fun stopImageStream(onResult: (Result<Unit>) -> Unit) {
        imageStreamFrameCallback = null
        imageStreamStartedCallback = null
        imageStreamStoppedCallback = onResult
        messenger.send(SEND_STOP_IMAGE_STREAM)
    }

    fun clearStopImageStreamCallback() {
        imageStreamStoppedCallback = null
    }

    fun setFlashMode(mode: String, onResult: (Result<Unit>) -> Unit): Int =
        sendControlRequest(SEND_SET_FLASH_MODE, onResult, "mode" to mode)

    fun setExposureMode(mode: String, onResult: (Result<Unit>) -> Unit): Int =
        sendControlRequest(SEND_SET_EXPOSURE_MODE, onResult, "mode" to mode)

    fun setExposurePoint(
        x: Double?,
        y: Double?,
        reset: Boolean,
        onResult: (Result<Unit>) -> Unit,
    ): Int {
        val pairs = buildList {
            if (reset) add("reset" to true)
            if (x != null) add("x" to x)
            if (y != null) add("y" to y)
        }
        return sendControlRequest(SEND_SET_EXPOSURE_POINT, onResult, pairs)
    }

    fun setExposureOffset(offset: Double, onResult: (Result<Double>) -> Unit): Int {
        val requestId = allocateRequestId()
        pendingExposureOffsetCallbacks[requestId] = onResult
        messenger.send(SEND_SET_EXPOSURE_OFFSET, jsonString("requestId" to requestId, "offset" to offset))
        return requestId
    }

    fun getExposureOffsetRange(onResult: (Result<ExposureOffsetRange>) -> Unit) {
        pendingExposureRangeCallback = onResult
        val requestId = allocateRequestId()
        messenger.send(SEND_GET_EXPOSURE_OFFSET_RANGE, jsonString("requestId" to requestId))
    }

    fun clearExposureOffsetRangeCallback() {
        pendingExposureRangeCallback = null
    }

    fun setFocusMode(mode: String, onResult: (Result<Unit>) -> Unit): Int =
        sendControlRequest(SEND_SET_FOCUS_MODE, onResult, "mode" to mode)

    fun setFocusPoint(
        x: Double?,
        y: Double?,
        reset: Boolean,
        onResult: (Result<Unit>) -> Unit,
    ): Int {
        val pairs = buildList {
            if (reset) add("reset" to true)
            if (x != null) add("x" to x)
            if (y != null) add("y" to y)
        }
        return sendControlRequest(SEND_SET_FOCUS_POINT, onResult, pairs)
    }

    fun setZoomLevel(zoom: Double, onResult: (Result<Unit>) -> Unit): Int =
        sendControlRequest(SEND_SET_ZOOM_LEVEL, onResult, "zoom" to zoom)

    fun getZoomRange(onResult: (Result<ZoomRange>) -> Unit) {
        pendingZoomRangeCallback = onResult
        val requestId = allocateRequestId()
        messenger.send(SEND_GET_ZOOM_RANGE, jsonString("requestId" to requestId))
    }

    fun clearZoomRangeCallback() {
        pendingZoomRangeCallback = null
    }

    fun cancelControlRequest(requestId: Int) {
        pendingControlCallbacks.remove(requestId)
        pendingExposureOffsetCallbacks.remove(requestId)
    }

    fun updateOrientation(payload: String) {
        messenger.send(SEND_UPDATE_ORIENTATION, payload)
    }

    fun setCaptureOrientationLocked(orientation: String?) {
        val payload = if (orientation != null) {
            jsonString("orientation" to orientation)
        } else {
            "{}"
        }
        messenger.send(SEND_LOCK_CAPTURE_ORIENTATION, payload)
    }

    /**
     * Release one retain on the process-global bridge. Teardown (callbacks + ArkTS
     * [SEND_RELEASE]) runs only when this is the last retain.
     */
    fun destroy() {
        releaseCameraManager(this) {
            clearLifecycleReady()
            pictureTakenCallback = null
            availableCamerasCallback = null
            videoRecordingStartedCallback = null
            videoRecordingPausedCallback = null
            videoRecordingResumedCallback = null
            videoRecordingStoppedCallback = null
            imageStreamStartedCallback = null
            imageStreamStoppedCallback = null
            imageStreamFrameCallback = null
            pendingControlCallbacks.clear()
            pendingExposureOffsetCallbacks.clear()
            pendingExposureRangeCallback = null
            pendingZoomRangeCallback = null
            messenger.send(SEND_RELEASE)
        }
    }

    private fun allocateRequestId(): Int = ++nextRequestId

    private fun sendControlRequest(
        event: String,
        onResult: (Result<Unit>) -> Unit,
        vararg pairs: Pair<String, Any?>,
    ): Int = sendControlRequest(event, onResult, pairs.asList())

    private fun sendControlRequest(
        event: String,
        onResult: (Result<Unit>) -> Unit,
        pairs: List<Pair<String, Any?>>,
    ): Int {
        val requestId = allocateRequestId()
        pendingControlCallbacks[requestId] = onResult
        val payloadPairs = buildList(pairs.size + 1) {
            add("requestId" to requestId)
            addAll(pairs)
        }
        messenger.send(event, jsonString(payloadPairs))
        return requestId
    }

    private fun jsonString(vararg pairs: Pair<String, Any?>): String =
        jsonString(pairs.asList())

    private fun jsonString(pairs: List<Pair<String, Any?>>): String {
        val sb = StringBuilder()
        sb.append('{')
        pairs.forEachIndexed { index, (key, value) ->
            if (index > 0) sb.append(',')
            sb.append('"').append(key).append('"').append(':')
            when (value) {
                null -> sb.append("null")
                is Boolean, is Number -> sb.append(value.toString())
                else -> sb.append('"').append(escapeJson(value.toString())).append('"')
            }
        }
        sb.append('}')
        return sb.toString()
    }

    private fun escapeJson(value: String): String = buildString(value.length + 8) {
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun parseBooleanField(message: String, field: String): Boolean? {
        val regex = Regex("\"" + field + "\"\\s*:\\s*(true|false)")
        val match = regex.find(message) ?: return null
        return match.groupValues.getOrNull(1)?.toBoolean()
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

    private fun parseDoubleField(message: String, field: String): Double? {
        val regex = Regex("\"" + field + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)")
        val match = regex.find(message) ?: return null
        return match.groupValues.getOrNull(1)?.toDoubleOrNull()
    }

    private fun parseNestedStringField(message: String, parent: String, field: String): String? {
        val parentRegex = Regex("\"" + parent + "\"\\s*:\\s*\\{([^}]*)\\}")
        val parentBody = parentRegex.find(message)?.groupValues?.getOrNull(1) ?: return null
        return parseStringField("{$parentBody}", field)
    }

    private fun parseNestedIntField(message: String, parent: String, field: String): Int? {
        val parentRegex = Regex("\"" + parent + "\"\\s*:\\s*\\{([^}]*)\\}")
        val parentBody = parentRegex.find(message)?.groupValues?.getOrNull(1) ?: return null
        return parseIntField("{$parentBody}", field)
    }

    private fun parseStringArrayField(message: String, field: String): List<String> {
        val regex = Regex("\"" + field + "\"\\s*:\\s*\\[([^\\]]*)]")
        val body = regex.find(message)?.groupValues?.getOrNull(1) ?: return emptyList()
        val itemRegex = Regex("\"([^\"]*)\"")
        return itemRegex.findAll(body).mapNotNull { it.groupValues.getOrNull(1) }.toList()
    }

    private fun parseCapabilities(message: String): CameraCapabilities? {
        val capabilitiesRegex = Regex("\"capabilities\"\\s*:\\s*\\{([^}]*)\\}")
        val body = capabilitiesRegex.find(message)?.groupValues?.getOrNull(1) ?: return null
        val capabilitiesMessage = "{$body}"
        return CameraCapabilities(
            hasFlash = parseBooleanField(capabilitiesMessage, "hasFlash") == true,
            flashModes = parseStringArrayField(capabilitiesMessage, "flashModes"),
            focusModes = parseStringArrayField(capabilitiesMessage, "focusModes"),
            exposurePointSupported = parseBooleanField(capabilitiesMessage, "exposurePointSupported") == true,
            focusPointSupported = parseBooleanField(capabilitiesMessage, "focusPointSupported") == true,
            minZoom = parseDoubleField(capabilitiesMessage, "minZoom") ?: 1.0,
            maxZoom = parseDoubleField(capabilitiesMessage, "maxZoom") ?: 1.0,
            minExposureOffset = parseDoubleField(capabilitiesMessage, "minExposureOffset") ?: 0.0,
            maxExposureOffset = parseDoubleField(capabilitiesMessage, "maxExposureOffset") ?: 0.0,
            exposureOffsetStep = parseDoubleField(capabilitiesMessage, "exposureOffsetStep") ?: 0.5,
        )
    }

    companion object {
        private const val SEND_ENSURE_BRIDGE = "compose.camera:ensureBridge"
        private const val SEND_INIT = "compose.camera:init"
        private const val SEND_UPDATE_LAYOUT = "compose.camera:updateLayout"
        private const val SEND_START_PREVIEW = "compose.camera:startPreview"
        private const val SEND_STOP_PREVIEW = "compose.camera:stopPreview"
        private const val SEND_TAKE_PICTURE = "compose.camera:takePicture"
        private const val SEND_GET_AVAILABLE_CAMERAS = "compose.camera:getAvailableCameras"
        private const val SEND_START_VIDEO_RECORDING = "compose.camera:startVideoRecording"
        private const val SEND_PAUSE_VIDEO_RECORDING = "compose.camera:pauseVideoRecording"
        private const val SEND_RESUME_VIDEO_RECORDING = "compose.camera:resumeVideoRecording"
        private const val SEND_STOP_VIDEO_RECORDING = "compose.camera:stopVideoRecording"
        private const val SEND_START_IMAGE_STREAM = "compose.camera:startImageStream"
        private const val SEND_STOP_IMAGE_STREAM = "compose.camera:stopImageStream"
        private const val SEND_SET_FLASH_MODE = "compose.camera:setFlashMode"
        private const val SEND_SET_EXPOSURE_MODE = "compose.camera:setExposureMode"
        private const val SEND_SET_EXPOSURE_POINT = "compose.camera:setExposurePoint"
        private const val SEND_SET_EXPOSURE_OFFSET = "compose.camera:setExposureOffset"
        private const val SEND_GET_EXPOSURE_OFFSET_RANGE = "compose.camera:getExposureOffsetRange"
        private const val SEND_SET_FOCUS_MODE = "compose.camera:setFocusMode"
        private const val SEND_SET_FOCUS_POINT = "compose.camera:setFocusPoint"
        private const val SEND_SET_ZOOM_LEVEL = "compose.camera:setZoomLevel"
        private const val SEND_GET_ZOOM_RANGE = "compose.camera:getZoomRange"
        private const val SEND_UPDATE_ORIENTATION = "compose.camera:updateOrientation"
        private const val SEND_LOCK_CAPTURE_ORIENTATION = "compose.camera:lockCaptureOrientation"
        private const val SEND_RELEASE = "compose.camera:release"
        private const val SEND_REQUEST_PERMISSION = "compose.camera:requestPermission"
        private const val SEND_REQUEST_CAPTURE_PERMISSION = "compose.camera:requestCapturePermission"

        private const val EVENT_PICTURE_TAKEN = "compose.camera:pictureTaken"
        private const val EVENT_ERROR = "compose.camera:error"
        private const val EVENT_READY = "compose.camera:ready"
        private const val EVENT_PERMISSION_RESULT = "compose.camera:permissionResult"
        private const val EVENT_AVAILABLE_CAMERAS_RESULT = "compose.camera:availableCamerasResult"
        private const val EVENT_VIDEO_RECORDING_STARTED = "compose.camera:videoRecordingStarted"
        private const val EVENT_VIDEO_RECORDING_PAUSED = "compose.camera:videoRecordingPaused"
        private const val EVENT_VIDEO_RECORDING_RESUMED = "compose.camera:videoRecordingResumed"
        private const val EVENT_VIDEO_RECORDING_STOPPED = "compose.camera:videoRecordingStopped"
        private const val EVENT_IMAGE_STREAM_STARTED = "compose.camera:imageStreamStarted"
        private const val EVENT_IMAGE_STREAM_STOPPED = "compose.camera:imageStreamStopped"
        private const val EVENT_IMAGE_STREAM_FRAME = "compose.camera:imageStreamFrame"
        private const val EVENT_CONTROL_RESULT = "compose.camera:controlResult"
        private const val EVENT_EXPOSURE_OFFSET_RANGE_RESULT = "compose.camera:exposureOffsetRangeResult"
        private const val EVENT_ZOOM_RANGE_RESULT = "compose.camera:zoomRangeResult"
    }
}
