/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.arkui.messenger.MessengerOwner

private var globalCameraManager: CameraManager? = null
private var cameraManagerRefCount: Int = 0

/**
 * Obtain the active [CameraManager] for [owner] (typically [androidx.compose.ui.arkui.BasicArkUIViewController]).
 * Reuses the registered global instance when present (single active bridge per process).
 *
 * Does not change the retain count. Callers that own a [androidx.compose.ui.camera.CameraController]
 * lifecycle must pair [retainCameraManager] with [releaseCameraManager] (via [CameraManager.destroy]).
 */
@OptIn(InternalComposeUiApi::class)
fun obtainCameraManager(owner: MessengerOwner): CameraManager {
    findRegisteredCameraManager()?.let { return it }
    val created = CameraManager(owner)
    registerCameraManager(created)
    return created
}

/**
 * Retain the shared bridge for one [androidx.compose.ui.camera.CameraController].
 * Pair with [CameraManager.destroy] / [releaseCameraManager].
 */
fun retainCameraManager(cameraManager: CameraManager) {
    check(globalCameraManager === cameraManager) {
        "retainCameraManager: manager is not the registered global CameraManager"
    }
    cameraManagerRefCount++
}

/**
 * Release one retain on the shared bridge. When the count reaches zero, runs [onLastRelease]
 * (teardown) and clears the global registration.
 */
fun releaseCameraManager(cameraManager: CameraManager, onLastRelease: () -> Unit) {
    if (globalCameraManager !== cameraManager) {
        return
    }
    if (cameraManagerRefCount <= 0) {
        return
    }
    cameraManagerRefCount--
    if (cameraManagerRefCount == 0) {
        onLastRelease()
        globalCameraManager = null
    }
}

fun registerCameraManager(cameraManager: CameraManager) {
    globalCameraManager = cameraManager
}

fun unregisterCameraManager(cameraManager: CameraManager) {
    if (globalCameraManager === cameraManager) {
        globalCameraManager = null
        cameraManagerRefCount = 0
    }
}

fun findRegisteredCameraManager(): CameraManager? = globalCameraManager
