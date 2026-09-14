/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.graphics

import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeBufferHandleGetNativeBuffer
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandle
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandleFromFile
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandleFromFd
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandleFromRawFile
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToSurfaceBuffer
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToSurfaceBufferFromFile
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToSurfaceBufferFromFd
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToSurfaceBufferFromRawFile
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_logDecodeBufferHandleDiagnostics
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_logNativeBufferDiagnostics
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_releaseSurfaceBuffer
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_releaseDecodeBufferHandle
import cnames.structs.NativeResourceManager
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeBufferHandle(
    encoded: ByteArray,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (encoded.isEmpty()) return null
    return encoded.usePinned { pinned ->
        androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandle(
            pinned.addressOf(0).reinterpret<UByteVar>(),
            encoded.size.toULong(),
            desiredWidthPx.coerceAtLeast(0).toUInt(),
            desiredHeightPx.coerceAtLeast(0).toUInt(),
            cropX.coerceAtLeast(0).toUInt(),
            cropY.coerceAtLeast(0).toUInt(),
            cropWidth.coerceAtLeast(0).toUInt(),
            cropHeight.coerceAtLeast(0).toUInt(),
        )
    }
}

@OptIn(ExperimentalForeignApi::class)
fun getNativeBufferFromDecodeBufferHandle(handle: COpaquePointer?): COpaquePointer? =
    androidx_compose_ui_arkui_utils_decodeBufferHandleGetNativeBuffer(handle)

@OptIn(ExperimentalForeignApi::class)
fun releaseDecodeBufferHandle(handle: COpaquePointer?) {
    androidx_compose_ui_arkui_utils_releaseDecodeBufferHandle(handle)
}

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeSurfaceBuffer(
    encoded: ByteArray,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (encoded.isEmpty()) return null
    return encoded.usePinned { pinned ->
        androidx_compose_ui_arkui_utils_decodeToSurfaceBuffer(
            pinned.addressOf(0).reinterpret<UByteVar>(),
            encoded.size.toULong(),
            desiredWidthPx.coerceAtLeast(0).toUInt(),
            desiredHeightPx.coerceAtLeast(0).toUInt(),
            cropX.coerceAtLeast(0).toUInt(),
            cropY.coerceAtLeast(0).toUInt(),
            cropWidth.coerceAtLeast(0).toUInt(),
            cropHeight.coerceAtLeast(0).toUInt(),
        )
    }
}

@OptIn(ExperimentalForeignApi::class)
fun releaseNativeSurfaceBuffer(surfaceBuffer: COpaquePointer?) {
    androidx_compose_ui_arkui_utils_releaseSurfaceBuffer(surfaceBuffer)
}

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeBufferHandleFromRawFile(
    nativeResourceManager: CPointer<NativeResourceManager>,
    rawFilePath: String,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (rawFilePath.isEmpty()) return null
    return androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandleFromRawFile(
        nativeResourceManager = nativeResourceManager,
        path = rawFilePath,
        desired_width = desiredWidthPx.coerceAtLeast(0).toUInt(),
        desired_height = desiredHeightPx.coerceAtLeast(0).toUInt(),
        crop_x = cropX.coerceAtLeast(0).toUInt(),
        crop_y = cropY.coerceAtLeast(0).toUInt(),
        crop_width = cropWidth.coerceAtLeast(0).toUInt(),
        crop_height = cropHeight.coerceAtLeast(0).toUInt(),
    )
}

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeSurfaceBufferFromRawFile(
    nativeResourceManager: CPointer<NativeResourceManager>,
    rawFilePath: String,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (rawFilePath.isEmpty()) return null
    return androidx_compose_ui_arkui_utils_decodeToSurfaceBufferFromRawFile(
        nativeResourceManager = nativeResourceManager,
        path = rawFilePath,
        desired_width = desiredWidthPx.coerceAtLeast(0).toUInt(),
        desired_height = desiredHeightPx.coerceAtLeast(0).toUInt(),
        crop_x = cropX.coerceAtLeast(0).toUInt(),
        crop_y = cropY.coerceAtLeast(0).toUInt(),
        crop_width = cropWidth.coerceAtLeast(0).toUInt(),
        crop_height = cropHeight.coerceAtLeast(0).toUInt(),
    )
}

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeBufferHandleFromFd(
    fileDescriptor: Int,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (fileDescriptor < 0) return null
    return androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandleFromFd(
        fd = fileDescriptor,
        desired_width = desiredWidthPx.coerceAtLeast(0).toUInt(),
        desired_height = desiredHeightPx.coerceAtLeast(0).toUInt(),
        crop_x = cropX.coerceAtLeast(0).toUInt(),
        crop_y = cropY.coerceAtLeast(0).toUInt(),
        crop_width = cropWidth.coerceAtLeast(0).toUInt(),
        crop_height = cropHeight.coerceAtLeast(0).toUInt(),
    )
}

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeBufferHandleFromFile(
    filePath: String,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (filePath.isEmpty()) return null
    return androidx_compose_ui_arkui_utils_decodeToDecodeBufferHandleFromFile(
        path = filePath,
        desired_width = desiredWidthPx.coerceAtLeast(0).toUInt(),
        desired_height = desiredHeightPx.coerceAtLeast(0).toUInt(),
        crop_x = cropX.coerceAtLeast(0).toUInt(),
        crop_y = cropY.coerceAtLeast(0).toUInt(),
        crop_width = cropWidth.coerceAtLeast(0).toUInt(),
        crop_height = cropHeight.coerceAtLeast(0).toUInt(),
    )
}

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeSurfaceBufferFromFd(
    fileDescriptor: Int,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (fileDescriptor < 0) return null
    return androidx_compose_ui_arkui_utils_decodeToSurfaceBufferFromFd(
        fd = fileDescriptor,
        desired_width = desiredWidthPx.coerceAtLeast(0).toUInt(),
        desired_height = desiredHeightPx.coerceAtLeast(0).toUInt(),
        crop_x = cropX.coerceAtLeast(0).toUInt(),
        crop_y = cropY.coerceAtLeast(0).toUInt(),
        crop_width = cropWidth.coerceAtLeast(0).toUInt(),
        crop_height = cropHeight.coerceAtLeast(0).toUInt(),
    )
}

@OptIn(ExperimentalForeignApi::class)
fun decodeEncodedImageToNativeSurfaceBufferFromFile(
    filePath: String,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): COpaquePointer? {
    if (filePath.isEmpty()) return null
    return androidx_compose_ui_arkui_utils_decodeToSurfaceBufferFromFile(
        path = filePath,
        desired_width = desiredWidthPx.coerceAtLeast(0).toUInt(),
        desired_height = desiredHeightPx.coerceAtLeast(0).toUInt(),
        crop_x = cropX.coerceAtLeast(0).toUInt(),
        crop_y = cropY.coerceAtLeast(0).toUInt(),
        crop_width = cropWidth.coerceAtLeast(0).toUInt(),
        crop_height = cropHeight.coerceAtLeast(0).toUInt(),
    )
}

@OptIn(ExperimentalForeignApi::class)
fun logDecodeBufferHandleDiagnostics(handle: COpaquePointer?) {
    if (handle == null) return
    androidx_compose_ui_arkui_utils_logDecodeBufferHandleDiagnostics(handle)
}

@OptIn(ExperimentalForeignApi::class)
fun logNativeBufferDiagnostics(nativeBuffer: COpaquePointer?) {
    if (nativeBuffer == null) return
    androidx_compose_ui_arkui_utils_logNativeBufferDiagnostics(nativeBuffer)
}
