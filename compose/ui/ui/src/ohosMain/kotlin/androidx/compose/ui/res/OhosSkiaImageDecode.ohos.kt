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

package androidx.compose.ui.res

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.KLogLevel
import androidx.compose.ui.graphics.OhosDmaNativeDecodePayload
import androidx.compose.ui.graphics.OhosNativeDmaDecodeRequest
import androidx.compose.ui.graphics.decodeNativeImagePhase
import androidx.compose.ui.graphics.decodeNativeImagePhaseFromRawFile
import androidx.compose.ui.graphics.importNativeImagePayloadToBitmap
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.releaseNativeImageDecodePayload
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.OhosImageDecodeSessionKey
import androidx.compose.ui.res.internal.OhosAssetReader
import org.jetbrains.skia.DirectContext

internal suspend fun loadSkiaDmaImportPhase(
    bytes: ByteArray,
    directContext: DirectContext,
    controllerId: String?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    cacheKey: String?,
    rawFilePath: String?,
    decodeSession: OhosImageDecodeSessionKey,
    targetSizeDecodeEnabled: Boolean,
    decodeConfig: OhosImageDecodeConfigSnapshot?,
): ImageBitmap? {
    val useRawFile = canUseNativeRawFileImageSource(rawFilePath, controllerId, decodeConfig)
    val scaleKey = contentScaleCacheKey(contentScale)
    val dmaRequest =
        if (!targetSizeDecodeEnabled) {
            OhosNativeDmaDecodeRequest()
        } else if (useRawFile) {
            resolveNativeDmaDecodeRequestFromRawFile(
                rawFilePath = rawFilePath!!,
                controllerId = controllerId!!,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                decodeConfig = decodeConfig,
            )
        } else {
            resolveNativeDmaDecodeRequest(
                bytes = bytes,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                decodeConfig = decodeConfig,
            )
        }
    if (!(decodeConfig?.decodeOnBackgroundThread ?: OhosImageLoadConfig.decodeOnBackgroundThread)) {
        return runOnDecodeMain {
            tryLoadImageBitmapWithNativeDma(
                bytes = bytes,
                directContext = directContext,
                controllerId = controllerId,
                sourceKey = sourceKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                scaleKey = scaleKey,
                dmaRequest = dmaRequest,
                cacheKey = cacheKey,
                rawFilePath = rawFilePath,
                decodeSessionKey = decodeSession,
                decodeConfig = decodeConfig,
            )
        }
    }
    val targetReady = targetSizeDecodeEnabled
    if (shouldSkipNativeDmaForSmallIntrinsic(
            bytes = bytes,
            rawFilePath = rawFilePath,
            controllerId = controllerId,
            useRawFile = useRawFile,
            sourceKey = sourceKey,
            scaleKey = scaleKey,
            targetReady = targetReady,
            decodeConfig = decodeConfig,
        )
    ) {
        return null
    }

    fun decodeYuvHandle(): OhosYuvSurfaceHandle? {
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
            kLog.w(
                "ImageDecodeDiag:, yuv_bridge_try source=$sourceKey " +
                    "mode=${if (useRawFile) "rawFile" else "bytes"} " +
                    "yuvSwitch=${OhosImageLoadConfig.useYuvDecodeWhenAvailable} " +
                    "bridgeBytes=${OhosImageDecodeYuvBridge.decodeSurfaceFromBytes != null} " +
                    "bridgeRaw=${OhosImageDecodeYuvBridge.decodeSurfaceFromRawFile != null}",
            )
        }
        return if (useRawFile) {
            OhosImageDecodeYuvBridge.decodeSurfaceFromRawFile?.invoke(
                rawFilePath!!,
                controllerId!!,
                targetWidthPx,
                targetHeightPx,
                contentScale,
                sourceKey,
                decodeConfig,
            )
        } else if (bytes.isNotEmpty()) {
            OhosImageDecodeYuvBridge.decodeSurfaceFromBytes?.invoke(
                bytes,
                targetWidthPx,
                targetHeightPx,
                contentScale,
                sourceKey,
                decodeConfig,
            )
        } else {
            null
        }
    }

    fun decodePayloadNow(): OhosDmaNativeDecodePayload? =
        if (useRawFile) {
            OhosAssetReader.withAcquiredNativeResourceManager(controllerId!!) { nativeMgr ->
                decodeNativeImagePhaseFromRawFile(
                    nativeResourceManager = nativeMgr,
                    rawFilePath = rawFilePath!!,
                    desiredWidthPx = dmaRequest.desiredWidthPx,
                    desiredHeightPx = dmaRequest.desiredHeightPx,
                    cropX = dmaRequest.cropX,
                    cropY = dmaRequest.cropY,
                    cropWidth = dmaRequest.cropWidth,
                    cropHeight = dmaRequest.cropHeight,
                )
            }
        } else {
            decodeNativeImagePhase(
                bytes = bytes,
                desiredWidthPx = dmaRequest.desiredWidthPx,
                desiredHeightPx = dmaRequest.desiredHeightPx,
                cropX = dmaRequest.cropX,
                cropY = dmaRequest.cropY,
                cropWidth = dmaRequest.cropWidth,
                cropHeight = dmaRequest.cropHeight,
            )
        }

    var ownedPayload: OhosDmaNativeDecodePayload? = null
    var ownedSurface: OhosYuvSurfaceHandle? = null
    return try {
        // Keep ownership across a cancelled dispatcher return.
        runOnDecodeDefault {
            ownedSurface = decodeYuvHandle()
            if (ownedSurface == null) ownedPayload = decodePayloadNow()
        }
        val yuvHandle = ownedSurface
        val yuvBitmap =
            yuvHandle?.let {
                runOnDecodeMain {
                    val importer = OhosImageDecodeYuvBridge.importSurface ?: return@runOnDecodeMain null
                    ownedSurface = null
                    importer(it, directContext, sourceKey)
                }
            }
        if (yuvBitmap != null) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                kLog.w("ImageDecodeDiag:, yuv_bridge_hit source=$sourceKey size=${yuvBitmap.width}x${yuvBitmap.height}")
            }
            return cacheAndReturn(cacheKey, yuvBitmap, decodeSession, directContext)
        }
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
            kLog.w("ImageDecodeDiag:, yuv_bridge_miss source=$sourceKey")
        }
        if (yuvHandle != null) {
            runOnDecodeDefault { ownedPayload = decodePayloadNow() }
        }
        val payload =
            ownedPayload ?: run {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                    kLog.w("ImageDecodeDiag:, dma_native_decode_null source=$sourceKey")
                }
                if (targetReady) {
                    if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                        kLog.w(
                            "ImageDecode:, dma_fallback source=$sourceKey reason=dma_native_decode_failed " +
                                "target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
                        )
                    }
                }
                return null
            }
        val result =
            runOnDecodeMain {
                ownedPayload = null
                importNativeImagePayloadToBitmap(
                    directContext = directContext,
                    payload = payload,
                    controllerId = controllerId,
                )?.let { cacheAndReturn(cacheKey, it, decodeSession, directContext) }
            }
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
            kLog.w(
                "ImageDecodeDiag:, dma_payload_import_result source=$sourceKey success=${result != null} " +
                    "size=${result?.width ?: -1}x${result?.height ?: -1}",
            )
        }
        if (result != null) {
            logDmaDecodeSuccess(
                sourceKey = sourceKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                dmaRequest = dmaRequest,
                scaleKey = scaleKey,
            )
        } else if (targetReady) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                kLog.w(
                    "ImageDecode:, dma_fallback source=$sourceKey reason=dma_import_failed " +
                        "target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
                )
            }
        }
        result
    } finally {
        ownedSurface?.let { OhosImageDecodeYuvBridge.releaseSurface?.invoke(it) }
        ownedPayload?.let { releaseNativeImageDecodePayload(it) }
    }
}
