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

package androidx.compose.ui.res

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeImageBitmapWithNativeDma
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.internal.OhosAssetReader
import cnames.structs.NativeResourceManager
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.DirectContext

/**
 * Native DMA decode + Skia import.
 *
 * Contract (keep simple):
 * - [OhosImageLoadConfig.useYuvDecodeWhenAvailable] only controls whether we request NV21
 *   via SetPixelFormat before CreatePixelmap.
 * - After decode, honor the **actual** buffer format ([DmaDecodeResult.isYuv]) for Skia import.
 * - No upfront opacity / kind probing on empty placeholder bytes.
 */
@OptIn(ExperimentalForeignApi::class)
internal object OhosImageDecodePipeline {
    fun loadFromRawFilePath(
        path: String,
        controllerId: String,
        skiaDirectContext: DirectContext?,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String = "path_$path",
        decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    ): ImageBitmap? {
        if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable)) return null
        if (!(decodeConfig?.nativeRawFileEnabled ?: OhosImageLoadConfig.useNativeRawFileImageSourceWhenAvailable)) return null
        if (skiaDirectContext == null) return null

        val mgr = runCatching { OhosAssetReader.nativeResourceManager(controllerId) }.getOrNull()
            ?: return null
        val normalizedPath = OhosAssetReader.normalizeRawFilePath(path)
        val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY

        val desiredW: Int
        val desiredH: Int
        if (targetReady) {
            val intrinsic = OhosNativeImageDecoder.peekDimensionsFromRawFile(mgr, normalizedPath)
            val plan = buildDecodePlan(
                srcWidth = intrinsic?.first ?: targetWidthPx!!,
                srcHeight = intrinsic?.second ?: targetHeightPx!!,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                decodeConfig = decodeConfig,
            )
            desiredW = plan.outWidth
            desiredH = plan.outHeight
        } else {
            // Full intrinsic decode is OK when layout target is not ready yet.
            desiredW = 0
            desiredH = 0
        }

        return decodeDmaAndImport(
            bytes = null,
            rawFileMgr = mgr,
            rawFilePath = normalizedPath,
            skiaDirectContext = skiaDirectContext,
            desiredWidth = desiredW,
            desiredHeight = desiredH,
            sourceKey = sourceKey,
            decodeConfig = decodeConfig,
        )
    }

    fun loadFromBytes(
        bytes: ByteArray,
        skiaDirectContext: DirectContext?,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String,
        skipDmaFirst: Boolean = false,
        decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    ): ImageBitmap? {
        if (skipDmaFirst) return null
        if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) || skiaDirectContext == null) {
            return null
        }
        // Never sniff format from EmptyEncodedBytes / placeholders.
        if (bytes.isEmpty()) {
            kLog.d("ImageDecode:", "dma_bytes_empty source=$sourceKey hint=use_rawfile_or_real_bytes")
            return null
        }

        val desiredW: Int
        val desiredH: Int
        if (resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY) {
            val intrinsic = OhosNativeImageDecoder.peekDimensionsFromBytes(bytes) ?: return null
            val plan = buildDecodePlan(
                srcWidth = intrinsic.first,
                srcHeight = intrinsic.second,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                decodeConfig = decodeConfig,
            )
            desiredW = plan.outWidth
            desiredH = plan.outHeight
        } else {
            desiredW = 0
            desiredH = 0
        }

        return decodeDmaAndImport(
            bytes = bytes,
            rawFileMgr = null,
            rawFilePath = null,
            skiaDirectContext = skiaDirectContext,
            desiredWidth = desiredW,
            desiredHeight = desiredH,
            sourceKey = sourceKey,
            decodeConfig = decodeConfig,
        )
    }

    private fun decodeDmaAndImport(
        bytes: ByteArray?,
        rawFileMgr: CPointer<NativeResourceManager>?,
        rawFilePath: String?,
        skiaDirectContext: DirectContext,
        desiredWidth: Int,
        desiredHeight: Int,
        sourceKey: String,
        decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    ): ImageBitmap? {
        if (bytes == null && rawFilePath == null) return null

        // Front switch: only controls SetPixelFormat(NV21) request.
        val requestNv21 = (decodeConfig?.yuvDecodeEnabled ?: OhosImageLoadConfig.useYuvDecodeWhenAvailable)
        kLog.d(
            "ImageDecodeContract:",
            "phase=request source=$sourceKey yuvSwitch=$requestNv21 " +
                "setPixelFormat=${if (requestNv21) "NV21" else "unset(default)"} " +
                "target=${desiredWidth}x$desiredHeight input=${if (rawFilePath != null) "rawfile" else "bytes"}",
        )

        if (requestNv21) {
            OhosImageDecodeTrace.yuvStart(sourceKey, desiredWidth, desiredHeight)
        } else {
            OhosImageDecodeTrace.dmaStage("rgba_dma_start")
        }

        val dmaResult = if (rawFilePath != null && rawFileMgr != null) {
            OhosNativeImageDecoder.decodeRawFileToDmaSurfaceBuffer(
                nativeResourceManager = rawFileMgr,
                path = rawFilePath,
                desiredWidth = desiredWidth,
                desiredHeight = desiredHeight,
                useNv21 = requestNv21,
            )
        } else if (bytes != null) {
            OhosNativeImageDecoder.decodeToDmaSurfaceBuffer(
                bytes = bytes,
                desiredWidth = desiredWidth,
                desiredHeight = desiredHeight,
                useNv21 = requestNv21,
            )
        } else {
            null
        }

        if (dmaResult == null) {
            kLog.d(
                "ImageDecodeContract:",
                "phase=decode_fail source=$sourceKey requestNv21=$requestNv21",
            )
            OhosImageDecodeTrace.fallback(sourceKey, if (requestNv21) "yuv_dma_fail" else "rgba_dma_fail")
            return null
        }

        val decodeCase = when {
            requestNv21 && dmaResult.isYuv -> "request_nv21_got_yuv"
            requestNv21 && !dmaResult.isYuv -> "request_nv21_got_rgba"
            !requestNv21 && dmaResult.isYuv -> "request_default_got_yuv"
            else -> "request_default_got_rgba"
        }
        // Green-tint hypothesis: only request_nv21_got_yuv is the risky case if import treats buffer as RGBA.
        val greenRiskIfRgbaImport = requestNv21 && dmaResult.isYuv
        kLog.d(
            "ImageDecodeContract:",
            "phase=decode_result source=$sourceKey case=$decodeCase " +
                "requestNv21=$requestNv21 actualIsYuv=${dmaResult.isYuv} " +
                "size=${dmaResult.width}x${dmaResult.height} " +
                "greenRiskIfRgbaImport=$greenRiskIfRgbaImport",
        )

        return try {
            // Back align: Skia import follows actual buffer, not the request switch.
            val importBranch = if (dmaResult.isYuv) "yuv_buffer_path" else "rgba_buffer_path"
            kLog.d(
                "ImageDecodeContract:",
                "phase=import_begin source=$sourceKey importBranch=$importBranch " +
                    "actualIsYuv=${dmaResult.isYuv}",
            )
            val bitmap = decodeImageBitmapWithNativeDma(
                surfaceBuffer = dmaResult.surfaceBuffer,
                directContext = skiaDirectContext,
                isYuv = dmaResult.isYuv,
                sourceKey = sourceKey,
            )
            if (bitmap != null) {
                kLog.d(
                    "ImageDecodeContract:",
                    "phase=import_ok source=$sourceKey case=$decodeCase importBranch=$importBranch " +
                        "size=${bitmap.width}x${bitmap.height} " +
                        "expectNoGreen=${!greenRiskIfRgbaImport || importBranch == "yuv_buffer_path"}",
                )
                if (dmaResult.isYuv) {
                    OhosImageDecodeTrace.yuvSuccess(sourceKey, bitmap.width, bitmap.height)
                } else {
                    OhosImageDecodeTrace.dmaStage("dma_success")
                }
                OhosImageDecodeTrace.decodeSuccess(sourceKey, bitmap.width, bitmap.height, usedDma = true)
                bitmap
            } else {
                kLog.d(
                    "ImageDecodeContract:",
                    "phase=import_fail source=$sourceKey case=$decodeCase importBranch=$importBranch",
                )
                OhosImageDecodeTrace.fallback(sourceKey, "skia_import_fail")
                null
            }
        } finally {
            OhosNativeImageDecoder.releaseSurfaceBuffer(dmaResult.surfaceBuffer)
        }
    }
}
