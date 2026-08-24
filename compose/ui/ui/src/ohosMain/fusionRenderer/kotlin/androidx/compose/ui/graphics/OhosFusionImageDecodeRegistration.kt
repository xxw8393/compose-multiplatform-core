/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

@file:OptIn(org.jetbrains.skiko.ExperimentalSkikoApi::class)

package androidx.compose.ui.graphics

import org.jetbrains.skia.Image
import org.jetbrains.skia.OhosImageDecodeRequest
import org.jetbrains.skia.OhosImageDecodeResult
import org.jetbrains.skia.OhosImageDecoder

internal fun activateOhosFusionImageDecode() {
    installOhosTargetSizeDmaDecode(::decodeOhosFusionTargetSize)
    installOhosResourceImageDecode(::decodeOhosFusionResourceImage)
    println("zcstag OhosFusionImageDecode activated targetSize=true resource=true")
}

private fun decodeOhosFusionTargetSize(
    bytes: ByteArray,
    request: OhosNativeDmaDecodeRequest,
): ImageBitmap? {
    val image = OhosImageDecoder.decode(
        OhosImageDecodeRequest.EncodedTargetSize(
            bytes = bytes,
            desiredWidthPx = request.desiredWidthPx,
            desiredHeightPx = request.desiredHeightPx,
            cropX = request.cropX,
            cropY = request.cropY,
            cropWidth = request.cropWidth,
            cropHeight = request.cropHeight,
        ),
    ).imageOrNull() ?: return null
    if (image.width != request.desiredWidthPx || image.height != request.desiredHeightPx) {
        image.close()
        return null
    }
    return image.toComposeImageBitmapNoCopyOrClose()
}

private fun decodeOhosFusionResourceImage(
    source: OhosResourceImageSource,
    request: OhosResourceImageDecodeRequest,
): ImageBitmap? {
    val decodeRequest = when (source) {
        is OhosResourceImageSource.RawFile -> OhosImageDecodeRequest.RawFile(
            nativeResourceManager = source.nativeResourceManager,
            path = source.path,
            targetWidthPx = request.targetWidthPx,
            targetHeightPx = request.targetHeightPx,
            contentScaleMode = request.contentScaleMode.nativeValue,
            decodeSizeBucketPx = request.decodeSizeBucketPx,
        )
        is OhosResourceImageSource.MediaResource -> OhosImageDecodeRequest.MediaResource(
            nativeResourceManager = source.nativeResourceManager,
            resourceId = source.resId,
            targetWidthPx = request.targetWidthPx,
            targetHeightPx = request.targetHeightPx,
            contentScaleMode = request.contentScaleMode.nativeValue,
            decodeSizeBucketPx = request.decodeSizeBucketPx,
        )
    }
    val image = OhosImageDecoder.decode(decodeRequest).imageOrNull() ?: return null
    return image.toComposeImageBitmapNoCopyOrClose()
}

private fun OhosImageDecodeResult.imageOrNull(): Image? =
    (this as? OhosImageDecodeResult.Success)?.image

private fun Image.toComposeImageBitmapNoCopyOrClose(): ImageBitmap = try {
    toComposeImageBitmapNoCopy()
} catch (error: Throwable) {
    close()
    throw error
}
