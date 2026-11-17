/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.adaptive.foldcrease.rememberFoldCreaseArea
import androidx.compose.ui.adaptive.screenorientation.rememberScreenOrientationInfo
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.ArkUIView2
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.js
import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner

@OptIn(InternalComposeApi::class, InternalComposeUiApi::class)
@Composable
actual fun CameraPreview(
    controller: CameraController,
    modifier: Modifier,
    content: (@Composable () -> Unit)?,
) {
    val stateController = controller as? MutableCameraStateController
    val lifecycleReady = stateController?.isLifecycleReady() == true
    val cameraId = controller.value.description?.id
    val isPreviewPaused = controller.value.isPreviewPaused
    val viewController = LocalArkUIViewController.current
    // Lookup/create only — retain/release of the shared bridge is owned by rememberCameraController.
    val cameraManager = remember(viewController) {
        obtainCameraManager(viewController as BasicArkUIViewController)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val compositionKey = currentCompositeKeyHash
    val previewComponentId = remember(controller, compositionKey) {
        "camera_preview_$compositionKey"
    }

    SideEffect {
        if (!lifecycleReady) {
            val message = "Call CameraController.initialize() before using CameraPreview."
            kLog.e("CameraPreview", message)
            stateController?.updateValue { value ->
                value.copy(
                    hasError = true,
                    errorDescription = message,
                )
            }
        }
    }

    val foldCreaseArea = rememberFoldCreaseArea()
    val screenOrientation = rememberScreenOrientationInfo()
    val description = controller.value.description
    val lockedOrientation = controller.value.lockedCaptureOrientation
    val isOrientationLocked = controller.value.isCaptureOrientationLocked

    var currentAvailableCameras by remember { mutableStateOf<List<CameraDescription>?>(null) }
    LaunchedEffect(foldCreaseArea.state, lifecycleReady) {
        if (!lifecycleReady) return@LaunchedEffect
        // Keep the last successful list on timeout/failure so fold thrashing does not
        // clear availableCameras and disable lens switching.
        runCatching { availableCameras() }
            .onSuccess { currentAvailableCameras = it }
            .onFailure { error ->
                kLog.w("CameraPreview", "availableCameras refresh failed: ${error.message}")
            }
    }

    val orientationParams = remember(
        foldCreaseArea.state,
        foldCreaseArea.creases.size,
        foldCreaseArea.isFoldable,
        screenOrientation.rotationDegrees,
        description,
        lockedOrientation,
        isOrientationLocked,
        currentAvailableCameras,
    ) {
        FoldableOrientationHelper.compute(
            foldState = foldCreaseArea.state,
            creaseCount = foldCreaseArea.creases.size,
            screenOrientation = screenOrientation,
            description = description,
            lockedCaptureOrientation = if (isOrientationLocked) lockedOrientation else null,
            isFoldable = foldCreaseArea.isFoldable,
            availableCameras = currentAvailableCameras,
        )
    }

    // Orientation / availableCameras: do not write CameraValue from SideEffect/apply mid-frame.
    // OhosCameraController.updateValue defers snapshot publish to the next Choreographer vsync
    // (not BroadcastFrameClock / withFrameNanos), so a plain updateValue here is safe.
    LaunchedEffect(
        orientationParams.deviceOrientation,
        orientationParams.isFrontCameraAvailable,
        currentAvailableCameras,
        lifecycleReady,
    ) {
        if (!lifecycleReady) return@LaunchedEffect
        val deviceOrientation = orientationParams.deviceOrientation
        val isFrontCameraAvailable = orientationParams.isFrontCameraAvailable
        val availableCameras = currentAvailableCameras
        stateController?.updateValue { value ->
            value.copy(
                deviceOrientation = deviceOrientation,
                isFrontCameraAvailable = isFrontCameraAvailable,
                // Keep last list when refresh has not succeeded yet (do not clear on null).
                availableCameras = availableCameras ?: value.availableCameras,
            )
        }
    }

    LaunchedEffect(orientationParams, lifecycleReady) {
        if (!lifecycleReady) return@LaunchedEffect
        cameraManager.updateOrientation(orientationParams.toOrientationJson())
    }

    LaunchedEffect(
        currentAvailableCameras,
        orientationParams.isFrontCameraAvailable,
        description?.id,
        description?.lensDirection,
        lifecycleReady,
    ) {
        if (!lifecycleReady) return@LaunchedEffect
        val available = currentAvailableCameras ?: return@LaunchedEffect
        val replacement = FoldableOrientationHelper.resolveCameraSelection(
            current = description,
            availableCameras = available,
            isFrontCameraAvailable = orientationParams.isFrontCameraAvailable,
        ) ?: return@LaunchedEffect
        // setDescription → updateValue (deferred publish on OhosCameraController).
        (controller as? OhosCameraController)?.autoSwitchToCamera(replacement)
    }

    // Layout-phase size: updateValue only enqueues; snapshot publish is deferred off the
    // measure/touch stack by OhosCameraController.
    val lastPreviewLayoutSize = remember { intArrayOf(-1, -1) }
    val layoutModifier = modifier.onGloballyPositioned { coordinates ->
        val size = coordinates.size
        if (size.width == lastPreviewLayoutSize[0] && size.height == lastPreviewLayoutSize[1]) {
            return@onGloballyPositioned
        }
        lastPreviewLayoutSize[0] = size.width
        lastPreviewLayoutSize[1] = size.height
        val visible = size.width > 0 && size.height > 0
        stateController?.updateValue { value ->
            value.copy(
                previewSize = if (visible) {
                    Size(size.width.toFloat(), size.height.toFloat())
                } else {
                    value.previewSize
                },
                aspectRatio = if (size.height > 0) {
                    size.width.toFloat() / size.height.toFloat()
                } else {
                    value.aspectRatio
                },
            )
        }
    }

    DisposableEffect(cameraManager, cameraId, isPreviewPaused, lifecycleOwner, lifecycleReady) {
        if (!lifecycleReady) {
            return@DisposableEffect onDispose { }
        }
        cameraManager.setOnErrorListener { message ->
            kLog.e("CameraPreview", "camera error: $message")
            // Do not clear isInitialized here. stopPreview()/ready own that flag.
            // Clearing on transient errors (e.g. failed video start while preview restores)
            // leaves sticky "Wait for ready" / black preview until process restart.
            stateController?.updateValue { value ->
                value.copy(
                    hasError = true,
                    errorDescription = message,
                )
            }
        }
        cameraManager.setOnReadyListener { readyInfo ->
            stateController?.updateValue { value ->
                val capabilities = readyInfo.capabilities
                val supportedFocusModes = capabilities?.focusModes
                    ?.mapNotNull { modeName ->
                        when (modeName.lowercase()) {
                            "auto" -> FocusMode.AUTO
                            "locked" -> FocusMode.LOCKED
                            else -> null
                        }
                    }
                    ?.distinct()
                    ?.takeIf { it.isNotEmpty() }
                    ?: value.supportedFocusModes
                val hasFlash = capabilities?.hasFlash == true
                val supportedFlashModes = capabilities?.flashModes
                    ?.mapNotNull(::parseFlashModeName)
                    ?.distinct()
                    ?.takeIf { it.isNotEmpty() }
                    ?: emptyList()
                value.copy(
                    isInitialized = true,
                    hasError = false,
                    errorDescription = null,
                    hasFlash = hasFlash,
                    supportedFlashModes = supportedFlashModes,
                    supportedFocusModes = supportedFocusModes,
                    exposurePointSupported = capabilities?.exposurePointSupported ?: value.exposurePointSupported,
                    focusPointSupported = capabilities?.focusPointSupported ?: value.focusPointSupported,
                    minZoomLevel = capabilities?.minZoom ?: value.minZoomLevel,
                    maxZoomLevel = capabilities?.maxZoom ?: value.maxZoomLevel,
                    minExposureOffset = capabilities?.minExposureOffset ?: value.minExposureOffset,
                    maxExposureOffset = capabilities?.maxExposureOffset ?: value.maxExposureOffset,
                    exposureOffsetStepSize = capabilities?.exposureOffsetStep ?: value.exposureOffsetStepSize,
                )
            }
        }
        var allowStartPreview = true

        fun stopPreview() {
            cameraManager.stopPreview()
            stateController?.updateValue { value ->
                value.copy(isInitialized = false)
            }
        }

        fun syncPreview() {
            if (!allowStartPreview || isPreviewPaused) {
                stopPreview()
                return
            }
            // Do not clear isInitialized here. Clearing on every restart creates a window where
            // startVideoRecording fails with "Camera is not ready" while frames may still show.
            // Match iOS: only mark uninitialized on actual stop; mark ready on EVENT_READY.
            stateController?.updateValue { value ->
                value.copy(
                    hasError = false,
                    errorDescription = null,
                )
            }
            cameraManager.startPreview(cameraId)
        }
        syncPreview()

        val lifecycleObserver = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                allowStartPreview = true
                syncPreview()
            }

            override fun onResume(owner: LifecycleOwner) {
                allowStartPreview = true
                syncPreview()
            }

            override fun onPause(owner: LifecycleOwner) {
                allowStartPreview = false
                stopPreview()
            }

            override fun onStop(owner: LifecycleOwner) {
                allowStartPreview = false
                stopPreview()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        onDispose {
            allowStartPreview = false
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            cameraManager.setOnErrorListener(null)
            cameraManager.setOnReadyListener(null)
            // Align with iOS: only stop preview here. Surface ownership is cleared by Interop
            // aboutToDisappear/onDestroy with componentId. Image stream / video recording are
            // released by rememberCameraController's DisposableEffect (disposeFromComposition),
            // not here — avoid double releaseCameraResources against the interop path.
            stopPreview()
        }
    }

    Box(modifier = layoutModifier) {
        if (lifecycleReady) {
            ArkUIView2(
                name = "CameraPreview",
                modifier = Modifier.fillMaxSize(),
                parameter = js {
                    "componentId"(previewComponentId)
                    "cameraId"(cameraId.orEmpty())
                    "previewMirror"(orientationParams.shouldMirrorPreview)
                },
                update = { param: JsObject ->
                    with(param) {
                        "cameraId"(cameraId.orEmpty())
                        "previewMirror"(orientationParams.shouldMirrorPreview)
                    }
                },
            )
        }
        content?.invoke()
    }
}
