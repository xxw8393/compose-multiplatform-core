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

/**
 * Skia renderer image decode (DMA/YUV, target-size Codec, native peek/rawfile).
 */
internal object SkiaImageDecodeBackend : OhosImageDecodeBackend {
    override fun decodeBytes(request: OhosBytesDecodeRequest): ImageBitmap {
        OhosImageDecodeTrace.decodeStart(
            request.sourceKey,
            request.targetWidthPx ?: -1,
            request.targetHeightPx ?: -1,
        )
        return loadImageBitmapInternal(
            bytes = request.bytes,
            directContext = request.directContext,
            targetWidthPx = request.targetWidthPx,
            targetHeightPx = request.targetHeightPx,
            sourceKey = request.sourceKey,
            contentScale = request.contentScale,
            enableTargetSizeDecodeOverride = request.enableTargetSizeDecodeOverride,
            controllerId = request.controllerId,
            tryNativeDma = true,
            trySkia = true,
        ) ?: error("Failed to decode image: ${request.sourceKey}")
    }

    override fun decodeRawFile(request: OhosRawFileDecodeRequest): ImageBitmap? {
        if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) return null
        val targetSizeDecodeEnabled = resolveTargetSizeDecodeEnabled(
            request.targetWidthPx,
            request.targetHeightPx,
            request.enableTargetSizeDecodeOverride,
        )
        return OhosImageDecodePipeline.loadFromRawFilePath(
            path = request.path,
            controllerId = request.controllerId,
            skiaDirectContext = request.skiaDirectContext,
            targetWidthPx = request.targetWidthPx.takeIf { targetSizeDecodeEnabled },
            targetHeightPx = request.targetHeightPx.takeIf { targetSizeDecodeEnabled },
            contentScale = request.contentScale,
            sourceKey = request.sourceKey,
        )
    }

    override suspend fun decodeExternalBytesWithNativeDma(
        request: OhosExternalBytesDecodeRequest,
    ): ImageBitmap? = null

    override suspend fun decodeExternalFileWithNativeDma(
        request: OhosExternalFileDecodeRequest,
    ): ImageBitmap? = null
}

internal fun registerSkiaImageDecodeBackend() {
    OhosImageDecodeYuvBridge.loadFromBytes = OhosImageDecodePipeline::loadFromBytes
    OhosImageDecodeYuvBridge.loadFromRawFilePath = OhosImageDecodePipeline::loadFromRawFilePath
    OhosImageDecodeYuvBridge.decodeSurfaceFromBytes = OhosImageDecodePipeline::decodeSurfaceHandleFromBytes
    OhosImageDecodeYuvBridge.decodeSurfaceFromRawFile = OhosImageDecodePipeline::decodeSurfaceHandleFromRawFile
    OhosImageDecodeYuvBridge.importSurface = OhosImageDecodePipeline::importSurfaceHandle
    OhosImageDecodeYuvBridge.releaseSurface = OhosImageDecodePipeline::releaseSurfaceHandle
    OhosImageDecodeBackendProvider.registerSkia(SkiaImageDecodeBackend)
}
