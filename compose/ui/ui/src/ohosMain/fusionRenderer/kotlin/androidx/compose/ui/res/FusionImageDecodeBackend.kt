/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.res

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmapNoCopy
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

/**
 * Fusion-renderer legacy image decode: Skia [Image.makeFromEncoded] with soft fallback.
 * No DMA/YUV, native peek, or rawfile zero-copy.
 */
internal object FusionImageDecodeBackend : OhosImageDecodeBackend {
    override fun decodeBytes(request: OhosBytesDecodeRequest): ImageBitmap {
        loadImageBitmapInternal(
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
            skipSessionWrap = true,
        )?.let { return it }
        if (OhosImageLoadConfig.useSkiaEncodedNoCopy) {
            // Decode with Skia; on a degenerate image or a recoverable decode Exception, close
            // and fall through to the full bitmap decode. Let Error/OOM/LinkageError propagate
            // (never swallow a fatal). Ownership mirrors decodeFullSizeNoCopy.
            val image: Image? = try {
                Image.makeFromEncoded(request.bytes)
            } catch (e: Error) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (image != null) {
                try {
                    if (image.width > 0 && image.height > 0) {
                        return image.toComposeImageBitmapNoCopy()
                    }
                } catch (e: Throwable) {
                    image.close()
                    throw e
                }
                image.close()
            }
        }
        return request.bytes.decodeToImageBitmap()
    }

    override fun decodeRawFile(request: OhosRawFileDecodeRequest): ImageBitmap? = null

    override suspend fun decodeExternalBytesWithNativeDma(
        request: OhosExternalBytesDecodeRequest,
    ): ImageBitmap? {
        if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) {
            return null
        }
        if (resolveTargetSizeDecodeEnabled(
                request.targetWidthPx,
                request.targetHeightPx,
                request.enableTargetSizeDecodeOverride,
            )
        ) {
            return loadImageBitmapDmaPhase(
                bytes = request.bytes,
                directContext = null,
                controllerId = null,
                sourceKey = request.sourceKey,
                targetWidthPx = request.targetWidthPx,
                targetHeightPx = request.targetHeightPx,
                contentScale = request.contentScale,
                cacheKey = null,
                enableTargetSizeDecodeOverride = request.enableTargetSizeDecodeOverride,
                cropAtDecode = true,
                dispatchTargetSizeDecode = false,
                targetSizeDecodeBucketPx = 1,
            )
        }
        return withContext(Dispatchers.Default) {
            decodeFullSizeNoCopy(request.bytes)
        }
    }

    override suspend fun decodeExternalFileWithNativeDma(
        request: OhosExternalFileDecodeRequest,
    ): ImageBitmap? {
        if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) {
            return null
        }
        val bytes = withContext(Dispatchers.Default) {
            OhosAssetReader.readSandboxFile(request.path)
        }
        return decodeExternalBytesWithNativeDma(
            OhosExternalBytesDecodeRequest(
                bytes = bytes,
                decodeContext = request.decodeContext,
                targetWidthPx = request.targetWidthPx,
                targetHeightPx = request.targetHeightPx,
                sourceKey = request.sourceKey,
                contentScale = request.contentScale,
                enableTargetSizeDecodeOverride = request.enableTargetSizeDecodeOverride,
            ),
        )
    }
}

private fun decodeFullSizeNoCopy(bytes: ByteArray): ImageBitmap? {
    val image = Image.makeFromEncoded(bytes)
    if (image.width <= 0 || image.height <= 0) {
        image.close()
        return null
    }
    return try {
        image.toComposeImageBitmapNoCopy()
    } catch (error: Throwable) {
        image.close()
        throw error
    }
}

internal fun registerFusionImageDecodeBackend() {
    OhosImageDecodeBackendProvider.registerFusion(FusionImageDecodeBackend)
}
