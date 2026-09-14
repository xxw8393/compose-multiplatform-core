/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.ui.adaptive.foldcrease.FoldState
import androidx.compose.ui.adaptive.screenorientation.ScreenOrientationInfo

data class CameraOrientationParams(
    val shouldMirrorPreview: Boolean,
    val deviceOrientation: DeviceOrientation,
    val isFrontCameraAvailable: Boolean,
    /** Screen orientation degrees (0/90/180/270) when capture orientation is locked; null otherwise. */
    val lockedCaptureRotationDegrees: Int? = null,
)

object FoldableOrientationHelper {
    fun compute(
        foldState: FoldState,
        creaseCount: Int,
        screenOrientation: ScreenOrientationInfo,
        description: CameraDescription?,
        lockedCaptureOrientation: DeviceOrientation?,
        isFoldable: Boolean? = null,
        availableCameras: List<CameraDescription>? = null,
    ): CameraOrientationParams {
        val deviceOrientation = screenOrientation.toDeviceOrientation()
        val lens = description?.lensDirection ?: CameraLensDirection.BACK

        return CameraOrientationParams(
            shouldMirrorPreview = shouldMirror(lens, foldState, isFoldable),
            deviceOrientation = deviceOrientation,
            isFrontCameraAvailable = isFrontCameraAvailable(
                foldState = foldState,
                creaseCount = creaseCount,
                availableCameras = availableCameras,
            ),
            lockedCaptureRotationDegrees = lockedCaptureOrientation?.toRotationDegrees(),
        )
    }

    fun shouldMirror(
        lensDirection: CameraLensDirection,
        foldState: FoldState,
        isFoldable: Boolean?,
    ): Boolean = when {
        lensDirection == CameraLensDirection.FRONT -> true
        isFoldable == false &&
            foldState == FoldState.FOLD_STATUS_FOLDED &&
            lensDirection == CameraLensDirection.BACK -> true
        else -> false
    }

    fun isFrontCameraAvailable(
        foldState: FoldState,
        creaseCount: Int,
        availableCameras: List<CameraDescription>? = null,
    ): Boolean {
        if (isTripleFold(foldState, creaseCount)) {
            return !isTripleFoldFrontCameraOccluded(foldState)
        }
        return availableCameras?.let(::hasAvailableFrontCamera) ?: true
    }

    /**
     * Returns the camera to switch to when [current] is no longer in [availableCameras], or when
     * the current front camera must be replaced because it is blocked on a triple-fold device.
     * Returns null when [current] is still valid.
     */
    fun resolveCameraSelection(
        current: CameraDescription?,
        availableCameras: List<CameraDescription>,
        isFrontCameraAvailable: Boolean,
    ): CameraDescription? {
        if (availableCameras.isEmpty()) return null

        if (current != null && availableCameras.any { it.id == current.id }) {
            if (current.lensDirection != CameraLensDirection.FRONT || isFrontCameraAvailable) {
                return null
            }
        }

        val preferredDirection = when (current?.lensDirection) {
            CameraLensDirection.FRONT ->
                if (isFrontCameraAvailable) CameraLensDirection.FRONT else CameraLensDirection.BACK
            CameraLensDirection.BACK -> CameraLensDirection.BACK
            else -> CameraLensDirection.BACK
        }

        return availableCameras.firstOrNull { it.lensDirection == preferredDirection }
            ?: availableCameras.firstOrNull { it.lensDirection == CameraLensDirection.BACK }
            ?: availableCameras.firstOrNull()
    }

    /** True when [availableCameras] contains at least one front-facing camera. */
    fun hasAvailableFrontCamera(availableCameras: Iterable<CameraDescription>): Boolean =
        availableCameras.any { it.lensDirection == CameraLensDirection.FRONT }

    /**
     * Dual-axis triple-fold: composite [foldState] (value >= 11) or [creaseCount] >= 2.
     */
    fun isTripleFold(foldState: FoldState, creaseCount: Int): Boolean =
        foldState.value >= 11 || creaseCount >= 2

    /**
     * Triple-fold states where axis-2 is folded while the device is not fully closed,
     * so the front camera is physically occluded.
     *
     * [FoldState.FOLD_STATUS_FOLDED] is excluded: both axes are folded in that state and
     * the external front camera remains usable when the device is fully closed.
     *
     * Composite states (value >= 11) encode axis-2 as expanded or half-folded only.
     * See [display.FoldStatus](https://developer.huawei.com/consumer/cn/doc/harmonyos-references/js-apis-display#foldstatus10).
     */
    fun isTripleFoldFrontCameraOccluded(foldState: FoldState): Boolean =
        foldState in TRIPLE_FOLD_FRONT_OCCLUDED_STATES
}

fun ScreenOrientationInfo.toDeviceOrientation(): DeviceOrientation = when (rotationDegrees) {
    0 -> DeviceOrientation.PORTRAIT_UP
    90 -> DeviceOrientation.LANDSCAPE_LEFT
    180 -> DeviceOrientation.PORTRAIT_DOWN
    270 -> DeviceOrientation.LANDSCAPE_RIGHT
    else -> DeviceOrientation.PORTRAIT_UP
}

fun DeviceOrientation.toRotationDegrees(): Int = when (this) {
    DeviceOrientation.PORTRAIT_UP -> 0
    DeviceOrientation.LANDSCAPE_LEFT -> 90
    DeviceOrientation.PORTRAIT_DOWN -> 180
    DeviceOrientation.LANDSCAPE_RIGHT -> 270
}

internal fun CameraOrientationParams.toOrientationJson(): String {
    return buildString {
        append('{')
        append("\"mirror\":").append(shouldMirrorPreview)
        lockedCaptureRotationDegrees?.let { degrees ->
            append(',')
            append("\"captureRotation\":").append(degrees)
        }
        append('}')
    }
}

/**
 * Triple-fold [FoldState] values where axis-2 is folded but the device is not fully closed.
 * [FoldState.FOLD_STATUS_FOLDED] (both axes folded) is intentionally omitted.
 */
private val TRIPLE_FOLD_FRONT_OCCLUDED_STATES = setOf(
    FoldState.FOLD_STATUS_EXPANDED,
    FoldState.FOLD_STATUS_HALF_FOLDED,
)
