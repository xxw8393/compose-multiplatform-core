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
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.KLogLevel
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

        val pending = decodePendingDmaSurface(
            bytes = null,
            rawFileMgr = mgr,
            rawFilePath = normalizedPath,
            desiredWidth = desiredW,
            desiredHeight = desiredH,
            sourceKey = sourceKey,
            decodeConfig = decodeConfig,
        ) ?: return null
        return importPendingDmaSurface(
            pending = pending,
            skiaDirectContext = skiaDirectContext,
            sourceKey = sourceKey,
        )
    }

    /**
     * Decode half of [loadFromBytes]. Returns a surface the caller must import or release.
     * Does not touch EGL.
     */
    fun decodeSurfaceHandleFromBytes(
        bytes: ByteArray,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String,
        decodeConfig: OhosImageDecodeConfigSnapshot?,
    ): OhosYuvSurfaceHandle? {
        if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable)) return null
        if (bytes.isEmpty()) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                kLog.d("ImageDecode:, dma_bytes_empty source=$sourceKey hint=use_rawfile_or_real_bytes")
            }
            return null
        }
        val (desiredW, desiredH) = desiredDmaSize(
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            intrinsic = { OhosNativeImageDecoder.peekDimensionsFromBytes(bytes) },
        ) ?: return null
        val pending = decodePendingDmaSurface(
            bytes = bytes,
            rawFileMgr = null,
            rawFilePath = null,
            desiredWidth = desiredW,
            desiredHeight = desiredH,
            sourceKey = sourceKey,
            decodeConfig = decodeConfig,
        ) ?: return null
        return OhosYuvSurfaceHandle(pending)
    }

    /** Decode half of [loadFromRawFilePath]. Does not touch EGL. */
    fun decodeSurfaceHandleFromRawFile(
        path: String,
        controllerId: String,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String,
        decodeConfig: OhosImageDecodeConfigSnapshot?,
    ): OhosYuvSurfaceHandle? {
        if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable)) return null
        if (!(decodeConfig?.nativeRawFileEnabled ?: OhosImageLoadConfig.useNativeRawFileImageSourceWhenAvailable)) return null
        val mgr = runCatching { OhosAssetReader.nativeResourceManager(controllerId) }.getOrNull()
            ?: return null
        val normalizedPath = OhosAssetReader.normalizeRawFilePath(path)
        val desiredW: Int
        val desiredH: Int
        if (resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY) {
            val intrinsic = OhosNativeImageDecoder.peekDimensionsFromRawFile(mgr, normalizedPath)
            val plan = buildDecodePlan(
                srcWidth = intrinsic?.first ?: targetWidthPx!!,
                srcHeight = intrinsic?.second ?: targetHeightPx!!,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
            )
            desiredW = plan.outWidth
            desiredH = plan.outHeight
        } else {
            desiredW = 0
            desiredH = 0
        }
        val pending = decodePendingDmaSurface(
            bytes = null,
            rawFileMgr = mgr,
            rawFilePath = normalizedPath,
            desiredWidth = desiredW,
            desiredHeight = desiredH,
            sourceKey = sourceKey,
            decodeConfig = decodeConfig,
        ) ?: return null
        return OhosYuvSurfaceHandle(pending)
    }

    fun importSurfaceHandle(
        surface: OhosYuvSurfaceHandle,
        skiaDirectContext: DirectContext,
        sourceKey: String,
    ): ImageBitmap? {
        val pending = surface.native as? PendingDmaImport ?: return null
        return importPendingDmaSurface(pending, skiaDirectContext, sourceKey)
    }

    fun releaseSurfaceHandle(surface: OhosYuvSurfaceHandle) {
        val pending = surface.native as? PendingDmaImport ?: return
        OhosNativeImageDecoder.releaseSurfaceBuffer(pending.dmaResult.surfaceBuffer)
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
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                kLog.d("ImageDecode:, dma_bytes_empty source=$sourceKey hint=use_rawfile_or_real_bytes")
            }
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

        val pending = decodePendingDmaSurface(
            bytes = bytes,
            rawFileMgr = null,
            rawFilePath = null,
            desiredWidth = desiredW,
            desiredHeight = desiredH,
            sourceKey = sourceKey,
            decodeConfig = decodeConfig,
        ) ?: return null
        return importPendingDmaSurface(
            pending = pending,
            skiaDirectContext = skiaDirectContext,
            sourceKey = sourceKey,
        )
    }

    /**
     * Shared desired-size rule. A null return means the caller must stop (intrinsic peek failed
     * while a target size was requested). Width/height `0` means full intrinsic decode.
     */
    private fun desiredDmaSize(
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        intrinsic: () -> Pair<Int, Int>?,
    ): Pair<Int, Int>? {
        if (resolveTargetSizeState(targetWidthPx, targetHeightPx) != TargetSizeState.READY) {
            return 0 to 0
        }
        val peeked = intrinsic() ?: return null
        val plan = buildDecodePlan(
            srcWidth = peeked.first,
            srcHeight = peeked.second,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
        )
        return plan.outWidth to plan.outHeight
    }

    private fun decodePendingDmaSurface(
        bytes: ByteArray?,
        rawFileMgr: CPointer<NativeResourceManager>?,
        rawFilePath: String?,
        desiredWidth: Int,
        desiredHeight: Int,
        sourceKey: String,
        decodeConfig: OhosImageDecodeConfigSnapshot?,
    ): PendingDmaImport? {
        if (bytes == null && rawFilePath == null) return null

        // Front switch: only controls SetPixelFormat(NV21) request.
        val requestNv21 = decodeConfig?.yuvDecodeEnabled ?: OhosImageLoadConfig.useYuvDecodeWhenAvailable
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
            kLog.d(
                "ImageDecodeContract:, phase=request source=$sourceKey yuvSwitch=$requestNv21 " +
                    "setPixelFormat=${if (requestNv21) "NV21" else "unset(default)"} " +
                    "target=${desiredWidth}x${desiredHeight} input=${if (rawFilePath != null) "rawfile" else "bytes"}",
            )
        }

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
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                kLog.d("ImageDecodeContract:, phase=decode_fail source=$sourceKey requestNv21=$requestNv21")
            }
            OhosImageDecodeTrace.fallback(sourceKey, if (requestNv21) "yuv_dma_fail" else "rgba_dma_fail")
            return null
        }

        val decodeCase = when {
            requestNv21 && dmaResult.isYuv -> "request_nv21_got_yuv"
            requestNv21 && !dmaResult.isYuv -> "request_nv21_got_rgba"
            !requestNv21 && dmaResult.isYuv -> "request_default_got_yuv"
            else -> "request_default_got_rgba"
        }
        val greenRiskIfRgbaImport = requestNv21 && dmaResult.isYuv
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
            kLog.d(
                "ImageDecodeContract:, phase=decode_result source=$sourceKey case=$decodeCase " +
                    "requestNv21=$requestNv21 actualIsYuv=${dmaResult.isYuv} " +
                    "size=${dmaResult.width}x${dmaResult.height} greenRiskIfRgbaImport=$greenRiskIfRgbaImport",
            )
        }
        return PendingDmaImport(
            dmaResult = dmaResult,
            decodeCase = decodeCase,
            greenRiskIfRgbaImport = greenRiskIfRgbaImport,
        )
    }

    private fun importPendingDmaSurface(
        pending: PendingDmaImport,
        skiaDirectContext: DirectContext,
        sourceKey: String,
    ): ImageBitmap? {
        val dmaResult = pending.dmaResult
        return try {
            // Back align: Skia import follows actual buffer, not the request switch.
            val importBranch = if (dmaResult.isYuv) "yuv_buffer_path" else "rgba_buffer_path"
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                kLog.d(
                    "ImageDecodeContract:, phase=import_begin source=$sourceKey importBranch=$importBranch " +
                        "actualIsYuv=${dmaResult.isYuv}",
                )
            }
            val bitmap = decodeImageBitmapWithNativeDma(
                surfaceBuffer = dmaResult.surfaceBuffer,
                directContext = skiaDirectContext,
                isYuv = dmaResult.isYuv,
                sourceKey = sourceKey,
            )
            if (bitmap != null) {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                    kLog.d(
                        "ImageDecodeContract:, phase=import_ok source=$sourceKey case=${pending.decodeCase} " +
                            "importBranch=$importBranch size=${bitmap.width}x${bitmap.height} " +
                            "expectNoGreen=${!pending.greenRiskIfRgbaImport || importBranch == "yuv_buffer_path"}",
                    )
                }
                if (dmaResult.isYuv) {
                    OhosImageDecodeTrace.yuvSuccess(sourceKey, bitmap.width, bitmap.height)
                } else {
                    OhosImageDecodeTrace.dmaStage("dma_success")
                }
                OhosImageDecodeTrace.decodeSuccess(sourceKey, bitmap.width, bitmap.height, usedDma = true)
                bitmap
            } else {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                    kLog.d(
                        "ImageDecodeContract:, phase=import_fail source=$sourceKey case=${pending.decodeCase} " +
                            "importBranch=$importBranch",
                    )
                }
                OhosImageDecodeTrace.fallback(sourceKey, "skia_import_fail")
                null
            }
        } finally {
            OhosNativeImageDecoder.releaseSurfaceBuffer(dmaResult.surfaceBuffer)
        }
    }
}

private class PendingDmaImport(
    val dmaResult: OhosNativeImageDecoder.DmaDecodeResult,
    val decodeCase: String,
    val greenRiskIfRgbaImport: Boolean,
)
