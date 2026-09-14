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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.DirectContext

/**
 * Runtime probe for the **actual** Native DMA path (C++ alpha/NV21 gate + optional Skia import).
 *
 * Unlike [resolveOhosDecodeStorageRouteForTesting] (Kotlin Policy probe only), this exercises
 * ImageKit DMA decode so [isYuv] reflects [DetectSourceHasAlpha] / SetPixelFormat behavior.
 *
 * [bitmap] is non-null only when [directContext] (or a live registry session) can import.
 */
data class OhosNativeDmaRuntimeProbeResult(
    val width: Int,
    val height: Int,
    val isYuv: Boolean,
    val bitmap: ImageBitmap?,
)

/**
 * E2E probe result for [OhosImageDecodePipeline.loadFromBytes].
 *
 * [isYuv] reflects runtime native decode output format for the same bytes and request. [bitmap] is
 * the import result from the real pipeline entry.
 */
data class OhosImageDecodePipelineE2eProbeResult(
    val width: Int,
    val height: Int,
    val isYuv: Boolean,
    val bitmap: ImageBitmap?,
)

/**
 * Decode [encodedBytes] via native DMA (same stack as [OhosImageDecodePipeline]).
 *
 * @param preferYuv maps to ImageKit `useNv21` / SetPixelFormat(NV21) request; alpha sources are
 *   still forced off NV21 inside C++.
 * @param directContext optional EGL Skia context; when null, tries any live registry session.
 */
@OptIn(ExperimentalForeignApi::class)
fun probeOhosNativeDmaRuntimeForTesting(
    encodedBytes: ByteArray,
    preferYuv: Boolean = true,
    directContext: DirectContext? = null,
    sourceKey: String = "probe",
): OhosNativeDmaRuntimeProbeResult? {
    if (encodedBytes.isEmpty()) return null
    if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) return null

    val dma =
        OhosNativeImageDecoder.decodeToDmaSurfaceBuffer(
            bytes = encodedBytes,
            desiredWidth = 0,
            desiredHeight = 0,
            useNv21 = preferYuv,
        ) ?: return null

    val bitmap =
        try {
            val ctx = directContext ?: findAnyLiveSkiaDirectContextForTesting()
            if (ctx != null) {
                decodeImageBitmapWithNativeDma(
                    surfaceBuffer = dma.surfaceBuffer,
                    directContext = ctx,
                    isYuv = dma.isYuv,
                    sourceKey = sourceKey,
                )
            } else {
                null
            }
        } finally {
            // Import retains its own reference; release the decoder's reference on every path.
            OhosNativeImageDecoder.releaseSurfaceBuffer(dma.surfaceBuffer)
        }

    return OhosNativeDmaRuntimeProbeResult(
        width = dma.width,
        height = dma.height,
        isYuv = dma.isYuv,
        bitmap = bitmap,
    )
}

/**
 * Full Pipeline entry used by production ([OhosImageDecodePipeline.loadFromBytes]). Requires a
 * non-null [DirectContext]; returns null when DMA/import is unavailable.
 */
fun loadOhosImageDecodePipelineFromBytesForTesting(
    encodedBytes: ByteArray,
    directContext: DirectContext?,
    sourceKey: String = "pipeline_probe",
): ImageBitmap? {
    return OhosImageDecodePipeline.loadFromBytes(
        bytes = encodedBytes,
        skiaDirectContext = directContext,
        targetWidthPx = null,
        targetHeightPx = null,
        contentScale = null,
        sourceKey = sourceKey,
    )
}

/**
 * E2E runtime probe that:
 * 1) captures native decode output format ([isYuv]) for [encodedBytes], then
 * 2) runs production [OhosImageDecodePipeline.loadFromBytes] and returns import result.
 */
@OptIn(ExperimentalForeignApi::class)
fun probeOhosImageDecodePipelineE2eForTesting(
    encodedBytes: ByteArray,
    preferYuv: Boolean = true,
    directContext: DirectContext? = null,
    sourceKey: String = "pipeline_e2e_probe",
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
): OhosImageDecodePipelineE2eProbeResult? {
    if (encodedBytes.isEmpty()) return null
    if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) return null

    val ctx = directContext ?: findAnyLiveSkiaDirectContextForTesting() ?: return null

    val dma =
        OhosNativeImageDecoder.decodeToDmaSurfaceBuffer(
            bytes = encodedBytes,
            desiredWidth = 0,
            desiredHeight = 0,
            useNv21 = preferYuv,
        ) ?: return null

    val width = dma.width
    val height = dma.height
    val isYuv = dma.isYuv
    OhosNativeImageDecoder.releaseSurfaceBuffer(dma.surfaceBuffer)

    val bitmap =
        OhosImageDecodePipeline.loadFromBytes(
            bytes = encodedBytes,
            skiaDirectContext = ctx,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            sourceKey = sourceKey,
        )

    return OhosImageDecodePipelineE2eProbeResult(
        width = width,
        height = height,
        isYuv = isYuv,
        bitmap = bitmap,
    )
}

internal fun findAnyLiveSkiaDirectContextForTesting(): DirectContext? {
    return OhosSkiaDirectContextRegistry.registeredControllerIds()
        .asSequence()
        .mapNotNull { id ->
            val session = OhosSkiaDirectContextRegistry.sessionFor(id)
            if (session.isDirectContextValid) session.directContextState.value else null
        }
        .firstOrNull()
}
