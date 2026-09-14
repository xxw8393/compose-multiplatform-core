/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.ui.adaptive.foldcrease.FoldState
import androidx.compose.ui.adaptive.screenorientation.ScreenOrientationInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoldableOrientationHelperTest {
    private val backCamera = CameraDescription(
        id = "0",
        name = "Back",
        lensDirection = CameraLensDirection.BACK,
        sensorOrientation = 90,
    )
    private val frontCamera = CameraDescription(
        id = "1",
        name = "Front",
        lensDirection = CameraLensDirection.FRONT,
        sensorOrientation = 270,
    )

    @Test
    fun smallFoldExpandedFrontPortrait() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_EXPANDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 1,
            isFoldable = false,
            availableCameras = listOf(backCamera, frontCamera),
        )
        assertTrue(params.shouldMirrorPreview)
        assertTrue(params.isFrontCameraAvailable)
        assertNull(params.lockedCaptureRotationDegrees)
    }

    @Test
    fun smallFoldFoldedBackPortraitUsesMirrorAndDisablesFront() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_FOLDED,
            rotationDegrees = 0,
            description = backCamera,
            creaseCount = 1,
            isFoldable = false,
            availableCameras = listOf(backCamera),
        )
        assertTrue(params.shouldMirrorPreview)
        assertFalse(params.isFrontCameraAvailable)
    }

    @Test
    fun dualFoldSingleScreenFrontAvailable() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_FOLDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 1,
            isFoldable = true,
            availableCameras = listOf(backCamera, frontCamera),
        )
        assertTrue(params.isFrontCameraAvailable)
        assertTrue(params.shouldMirrorPreview)
    }

    @Test
    fun dualFoldExpandedInnerFrontAvailableWhenReportedBySystem() {
        val innerFrontCamera = frontCamera.copy(id = "6")
        val params = compute(
            foldState = FoldState.FOLD_STATUS_EXPANDED,
            rotationDegrees = 0,
            description = innerFrontCamera,
            creaseCount = 1,
            isFoldable = true,
            availableCameras = listOf(backCamera, innerFrontCamera),
        )
        assertTrue(params.isFrontCameraAvailable)
        assertTrue(params.shouldMirrorPreview)
    }

    @Test
    fun dualFoldExpandedFrontUnavailableWhenNotReportedBySystem() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_EXPANDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 1,
            isFoldable = true,
            availableCameras = listOf(backCamera),
        )
        assertFalse(params.isFrontCameraAvailable)
        assertTrue(params.shouldMirrorPreview)
    }

    @Test
    fun dualFoldAssumesFrontAvailableBeforeCameraListLoaded() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_EXPANDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 1,
            isFoldable = true,
            availableCameras = null,
        )
        assertTrue(params.isFrontCameraAvailable)
    }

    @Test
    fun isTripleFoldDetectedByCreaseCountOrCompositeState() {
        assertTrue(
            FoldableOrientationHelper.isTripleFold(
                foldState = FoldState.FOLD_STATUS_EXPANDED,
                creaseCount = 2,
            )
        )
        assertTrue(
            FoldableOrientationHelper.isTripleFold(
                foldState = FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_EXPANDED,
                creaseCount = 1,
            )
        )
        assertFalse(
            FoldableOrientationHelper.isTripleFold(
                foldState = FoldState.FOLD_STATUS_FOLDED,
                creaseCount = 1,
            )
        )
        assertFalse(
            FoldableOrientationHelper.isTripleFold(
                foldState = FoldState.FOLD_STATUS_UNKNOWN,
                creaseCount = 0,
            )
        )
    }

    @Test
    fun tripleFoldAxis2ExpandedFrontAvailable() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_EXPANDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 2,
            isFoldable = true,
        )
        assertTrue(params.isFrontCameraAvailable)
    }

    @Test
    fun tripleFoldAxis2FoldedFrontUnavailable() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_EXPANDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 2,
            isFoldable = true,
        )
        assertFalse(params.isFrontCameraAvailable)
    }

    @Test
    fun tripleFoldAxis2HalfFoldedFrontAvailable() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 2,
            isFoldable = true,
        )
        assertTrue(params.isFrontCameraAvailable)
    }

    @Test
    fun hasAvailableFrontCameraDetectsFrontLens() {
        assertTrue(FoldableOrientationHelper.hasAvailableFrontCamera(listOf(backCamera, frontCamera)))
        assertFalse(FoldableOrientationHelper.hasAvailableFrontCamera(listOf(backCamera)))
    }

    @Test
    fun resolveCameraSelectionKeepsCurrentWhenStillAvailable() {
        val resolved = FoldableOrientationHelper.resolveCameraSelection(
            current = backCamera,
            availableCameras = listOf(backCamera, frontCamera),
            isFrontCameraAvailable = true,
        )
        assertEquals(null, resolved)
    }

    @Test
    fun resolveCameraSelectionSwitchesToInnerFrontWhenOuterFrontUnavailable() {
        val outerFront = frontCamera.copy(id = "3")
        val innerFront = frontCamera.copy(id = "6")
        val resolved = FoldableOrientationHelper.resolveCameraSelection(
            current = outerFront,
            availableCameras = listOf(backCamera, innerFront),
            isFrontCameraAvailable = true,
        )
        assertEquals(innerFront, resolved)
    }

    @Test
    fun resolveCameraSelectionFallsBackToBackWhenFrontBlocked() {
        val resolved = FoldableOrientationHelper.resolveCameraSelection(
            current = frontCamera,
            availableCameras = listOf(backCamera, frontCamera),
            isFrontCameraAvailable = false,
        )
        assertEquals(backCamera, resolved)
    }

    @Test
    fun resolveCameraSelectionSwitchesOuterFrontWhenInnerFrontUnavailable() {
        val outerFront = frontCamera.copy(id = "3")
        val resolved = FoldableOrientationHelper.resolveCameraSelection(
            current = frontCamera.copy(id = "6"),
            availableCameras = listOf(backCamera, outerFront),
            isFrontCameraAvailable = true,
        )
        assertEquals(outerFront, resolved)
    }

    @Test
    fun tripleFoldFullyClosedFrontAvailable() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_FOLDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 2,
            isFoldable = true,
        )
        assertTrue(params.isFrontCameraAvailable)
    }

    @Test
    fun tripleFoldFrontCameraOcclusionStates() {
        listOf(
            FoldState.FOLD_STATUS_EXPANDED,
            FoldState.FOLD_STATUS_HALF_FOLDED,
        ).forEach { foldState ->
            assertTrue(
                FoldableOrientationHelper.isTripleFoldFrontCameraOccluded(foldState),
                "Expected front camera occluded for $foldState",
            )
        }
        listOf(
            FoldState.FOLD_STATUS_FOLDED,
            FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED,
            FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_EXPANDED,
            FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED,
            FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED,
            FoldState.FOLD_STATUS_FOLDED_WITH_SECOND_HALF_FOLDED,
            FoldState.FOLD_STATUS_HALF_FOLDED_WITH_SECOND_HALF_FOLDED,
        ).forEach { foldState ->
            assertFalse(
                FoldableOrientationHelper.isTripleFoldFrontCameraOccluded(foldState),
                "Expected front camera not occluded for $foldState",
            )
        }
    }

    @Test
    fun tripleFoldFullyExpandedFrontAvailable() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED,
            rotationDegrees = 0,
            description = frontCamera,
            creaseCount = 2,
            isFoldable = true,
        )
        assertTrue(params.isFrontCameraAvailable)
    }

    @Test
    fun backCameraLandscapeDoesNotMirror() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_UNKNOWN,
            rotationDegrees = 90,
            description = backCamera,
            creaseCount = 0,
        )
        assertFalse(params.shouldMirrorPreview)
        assertEquals(DeviceOrientation.LANDSCAPE_LEFT, params.deviceOrientation)
    }

    @Test
    fun frontCameraLandscapeMirrors() {
        val params = compute(
            foldState = FoldState.FOLD_STATUS_UNKNOWN,
            rotationDegrees = 270,
            description = frontCamera,
            creaseCount = 0,
        )
        assertTrue(params.shouldMirrorPreview)
        assertEquals(DeviceOrientation.LANDSCAPE_RIGHT, params.deviceOrientation)
    }

    @Test
    fun lockedCaptureOrientationUsesDeviceRotationDegrees() {
        val params = FoldableOrientationHelper.compute(
            foldState = FoldState.FOLD_STATUS_UNKNOWN,
            creaseCount = 0,
            screenOrientation = ScreenOrientationInfo.LandscapeLeft,
            description = backCamera,
            lockedCaptureOrientation = DeviceOrientation.PORTRAIT_UP,
        )
        assertEquals(0, params.lockedCaptureRotationDegrees)
    }

    @Test
    fun orientationJsonIncludesCaptureRotationOnlyWhenLocked() {
        val unlocked = compute(
            foldState = FoldState.FOLD_STATUS_UNKNOWN,
            rotationDegrees = 0,
            description = backCamera,
            creaseCount = 0,
        )
        assertEquals("{\"mirror\":false}", unlocked.toOrientationJson())

        val locked = FoldableOrientationHelper.compute(
            foldState = FoldState.FOLD_STATUS_UNKNOWN,
            creaseCount = 0,
            screenOrientation = ScreenOrientationInfo.LandscapeLeft,
            description = backCamera,
            lockedCaptureOrientation = DeviceOrientation.PORTRAIT_UP,
        )
        assertEquals("{\"mirror\":false,\"captureRotation\":0}", locked.toOrientationJson())
    }

    private fun compute(
        foldState: FoldState,
        rotationDegrees: Int,
        description: CameraDescription,
        creaseCount: Int,
        isFoldable: Boolean? = null,
        availableCameras: List<CameraDescription>? = null,
    ): CameraOrientationParams {
        return FoldableOrientationHelper.compute(
            foldState = foldState,
            creaseCount = creaseCount,
            screenOrientation = ScreenOrientationInfo(
                isLandscape = rotationDegrees == 90 || rotationDegrees == 270,
                rotationDegrees = rotationDegrees,
            ),
            description = description,
            lockedCaptureOrientation = null,
            isFoldable = isFoldable,
            availableCameras = availableCameras,
        )
    }
}
