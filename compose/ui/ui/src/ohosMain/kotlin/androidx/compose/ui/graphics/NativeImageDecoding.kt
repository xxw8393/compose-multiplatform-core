/*
 * Copyright (c) 2026 Eazytec. All rights reserved.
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

import cnames.structs.NativeResourceManager
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.DirectContext

internal data class NativeImageDecodeRequest(
    val desiredWidthPx: Int = 0,
    val desiredHeightPx: Int = 0,
    val cropX: Int = 0,
    val cropY: Int = 0,
    val cropWidth: Int = 0,
    val cropHeight: Int = 0,
)

internal typealias NativeImageDecodingFn =
    (ByteArray, DirectContext, String?, NativeImageDecodeRequest) -> ImageBitmap?

/**
 * Native image import hook after background decode.
 * Backend-specific implementations register through this module.
 */
internal typealias NativeImageImportFn = (
    surfaceBuffer: COpaquePointer,
    directContext: DirectContext,
    isYuv: Boolean,
) -> ImageBitmap?

@OptIn(ExperimentalForeignApi::class)
internal sealed class NativeImageDecodePayload private constructor() {
    internal class DecodeHandle internal constructor(val handle: COpaquePointer) : NativeImageDecodePayload()
    internal class SurfaceBuffer internal constructor(val buffer: COpaquePointer) : NativeImageDecodePayload()
}

internal typealias NativeImageDecodePhaseFn =
    (
        ByteArray,
        Int,
        Int,
        Int,
        Int,
        Int,
        Int,
    ) -> NativeImageDecodePayload?

internal typealias NativeImageDecodeRawFilePhaseFn =
    (
        CPointer<NativeResourceManager>,
        String,
        Int,
        Int,
        Int,
        Int,
        Int,
        Int,
    ) -> NativeImageDecodePayload?

internal typealias NativeImageDecodeFilePhaseFn =
    (
        String,
        Int,
        Int,
        Int,
        Int,
        Int,
        Int,
    ) -> NativeImageDecodePayload?

internal typealias NativeImagePayloadImportFn =
    (DirectContext, NativeImageDecodePayload, String?) -> ImageBitmap?

internal typealias NativeImagePayloadReleaseFn =
    (NativeImageDecodePayload) -> Unit

private var nativeImageDecodingFn: NativeImageDecodingFn? = null
private var nativeImageImportFn: NativeImageImportFn? = null
private var nativeImageDecodePhaseFn: NativeImageDecodePhaseFn? = null
private var nativeImageDecodeRawFilePhaseFn: NativeImageDecodeRawFilePhaseFn? = null
private var nativeImageDecodeFilePhaseFn: NativeImageDecodeFilePhaseFn? = null
private var nativeImagePayloadImportFn: NativeImagePayloadImportFn? = null
private var nativeImagePayloadReleaseFn: NativeImagePayloadReleaseFn? = null

internal fun installNativeImageDecoding(decode: NativeImageDecodingFn) {
    nativeImageDecodingFn = decode
}

internal fun installNativeImageImport(import: NativeImageImportFn) {
    nativeImageImportFn = import
}

internal fun installNativeImageDecodePhase(decodePhase: NativeImageDecodePhaseFn) {
    nativeImageDecodePhaseFn = decodePhase
}

internal fun installNativeImageDecodeRawFilePhase(decodePhase: NativeImageDecodeRawFilePhaseFn) {
    nativeImageDecodeRawFilePhaseFn = decodePhase
}

internal fun installNativeImageDecodeFilePhase(decodePhase: NativeImageDecodeFilePhaseFn) {
    nativeImageDecodeFilePhaseFn = decodePhase
}

internal fun installNativeImagePayloadImport(payloadImport: NativeImagePayloadImportFn) {
    nativeImagePayloadImportFn = payloadImport
}

internal fun installNativeImagePayloadRelease(payloadRelease: NativeImagePayloadReleaseFn) {
    nativeImagePayloadReleaseFn = payloadRelease
}

@OptIn(ExperimentalForeignApi::class)
internal fun decodeImageBitmapWithNativeDecoding(
    surfaceBuffer: COpaquePointer,
    directContext: DirectContext,
    isYuv: Boolean,
    sourceKey: String = "unknown",
): ImageBitmap? = nativeImageImportFn?.invoke(surfaceBuffer, directContext, isYuv)

internal fun decodeImageBitmapWithNativeDecoding(
    bytes: ByteArray,
    directContext: DirectContext,
    controllerId: String? = null,
    request: NativeImageDecodeRequest = NativeImageDecodeRequest(),
): ImageBitmap? = nativeImageDecodingFn?.invoke(bytes, directContext, controllerId, request)

internal fun decodeNativeImagePhase(
    bytes: ByteArray,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): NativeImageDecodePayload? =
    nativeImageDecodePhaseFn?.invoke(
        bytes,
        desiredWidthPx,
        desiredHeightPx,
        cropX,
        cropY,
        cropWidth,
        cropHeight,
    )

internal fun decodeNativeImagePhaseFromRawFile(
    nativeResourceManager: CPointer<NativeResourceManager>,
    rawFilePath: String,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): NativeImageDecodePayload? =
    nativeImageDecodeRawFilePhaseFn?.invoke(
        nativeResourceManager,
        rawFilePath,
        desiredWidthPx,
        desiredHeightPx,
        cropX,
        cropY,
        cropWidth,
        cropHeight,
    )

internal fun decodeNativeImagePhaseFromFile(
    filePath: String,
    desiredWidthPx: Int = 0,
    desiredHeightPx: Int = 0,
    cropX: Int = 0,
    cropY: Int = 0,
    cropWidth: Int = 0,
    cropHeight: Int = 0,
): NativeImageDecodePayload? =
    nativeImageDecodeFilePhaseFn?.invoke(
        filePath,
        desiredWidthPx,
        desiredHeightPx,
        cropX,
        cropY,
        cropWidth,
        cropHeight,
    )

internal fun importNativeImagePayloadToBitmap(
    directContext: DirectContext,
    payload: NativeImageDecodePayload,
    controllerId: String? = null,
): ImageBitmap? = nativeImagePayloadImportFn?.invoke(directContext, payload, controllerId)

internal fun releaseNativeImageDecodePayload(payload: NativeImageDecodePayload) {
    nativeImagePayloadReleaseFn?.invoke(payload)
}

internal typealias OhosNativeDmaDecodeRequest = NativeImageDecodeRequest
internal typealias OhosDmaNativeDecodePayload = NativeImageDecodePayload
internal typealias OhosSkiaNativeDmaDecodeFn = NativeImageDecodingFn
internal typealias OhosSkiaNativeDmaImportFn = NativeImageImportFn

internal fun installOhosSkiaNativeDmaDecode(decode: OhosSkiaNativeDmaDecodeFn) {
    installNativeImageDecoding(decode)
}

internal fun installOhosSkiaNativeDmaImport(import: OhosSkiaNativeDmaImportFn) {
    installNativeImageImport(import)
}

@OptIn(ExperimentalForeignApi::class)
internal fun decodeImageBitmapWithNativeDma(
    surfaceBuffer: COpaquePointer,
    directContext: DirectContext,
    isYuv: Boolean,
    sourceKey: String = "unknown",
): ImageBitmap? {
    if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
        kLog.w("ImageDecodeDiag:, native_dma_import_request source=$sourceKey yuv=$isYuv buffer=$surfaceBuffer")
    }
    val result = decodeImageBitmapWithNativeDecoding(surfaceBuffer, directContext, isYuv, sourceKey)
    if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
        kLog.w(
            "ImageDecodeDiag:, native_dma_import_result source=$sourceKey yuv=$isYuv success=${result != null} " +
                "size=${result?.width ?: -1}x${result?.height ?: -1}",
        )
    }
    return result
}

internal fun decodeImageBitmapWithNativeDma(
    bytes: ByteArray,
    directContext: DirectContext,
    controllerId: String? = null,
    request: OhosNativeDmaDecodeRequest = OhosNativeDmaDecodeRequest(),
): ImageBitmap? = decodeImageBitmapWithNativeDecoding(bytes, directContext, controllerId, request)
