/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

/**
 * A single complete image buffer from the platform camera.
 *
 * Frame handle (not a value object), matching Flutter `CameraImage` and the iOS path that
 * copies planes out of a `CMSampleBuffer` / `CVPixelBuffer`. Uses referential equality.
 *
 * Not Compose-immutable: nested [CameraImagePlane.bytes] remain mutable [ByteArray]s.
 */
class CameraImage(
    val width: Int,
    val height: Int,
    val format: ImageFormatGroup,
    val planes: List<CameraImagePlane>,
)

/**
 * One color plane of a [CameraImage].
 *
 * Matches Flutter `CameraImagePlane` / iOS `PlatformCameraImagePlane` (bytes copied from
 * `CVPixelBuffer` plus row/width/height metadata). Identity equality only; call
 * `bytes.contentEquals(...)` explicitly when content comparison is required.
 */
class CameraImagePlane(
    val bytes: ByteArray,
    val bytesPerRow: Int,
    val bytesPerPixel: Int?,
    val height: Int?,
    val width: Int?,
) {
    override fun toString(): String {
        return "CameraImagePlane(" +
            "bytes=${bytes.size} bytes, " +
            "bytesPerRow=$bytesPerRow, " +
            "bytesPerPixel=$bytesPerPixel, " +
            "height=$height, " +
            "width=$width)"
    }
}
