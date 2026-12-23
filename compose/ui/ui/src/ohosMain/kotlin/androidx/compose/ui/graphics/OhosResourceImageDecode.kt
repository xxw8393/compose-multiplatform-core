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

package androidx.compose.ui.graphics

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.OhosImageDecodeRequest
import org.jetbrains.skiko.ExperimentalSkikoApi
import kotlin.concurrent.Volatile

@OptIn(ExperimentalForeignApi::class)
internal sealed class OhosResourceImageSource {
    internal class RawFile(
        val nativeResourceManager: COpaquePointer,
        val path: String,
    ) : OhosResourceImageSource()

    internal class MediaResource(
        val nativeResourceManager: COpaquePointer,
        val resId: Int,
    ) : OhosResourceImageSource()
}

internal enum class OhosTargetSizeContentScaleMode(val nativeValue: Int) {
    Default(0),
    Crop(1),
    Fit(2),
    Inside(3),
    FillBounds(4),
    FillWidth(5),
    FillHeight(6),
    None(7),
}

internal data class OhosResourceImageDecodeRequest(
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val contentScaleMode: OhosTargetSizeContentScaleMode,
    val decodeSizeBucketPx: Int,
)

@OptIn(ExperimentalForeignApi::class, ExperimentalSkikoApi::class)
internal fun OhosResourceImageSource.toSkiaRequest(request: OhosResourceImageDecodeRequest): OhosImageDecodeRequest =
    when (this) {
        is OhosResourceImageSource.RawFile -> {
            OhosImageDecodeRequest.RawFile(
                nativeResourceManager = nativeResourceManager,
                path = path,
                targetWidthPx = request.targetWidthPx,
                targetHeightPx = request.targetHeightPx,
                contentScaleMode = request.contentScaleMode.nativeValue,
                decodeSizeBucketPx = request.decodeSizeBucketPx,
            )
        }

        is OhosResourceImageSource.MediaResource -> {
            OhosImageDecodeRequest.MediaResource(
                nativeResourceManager = nativeResourceManager,
                resourceId = resId,
                targetWidthPx = request.targetWidthPx,
                targetHeightPx = request.targetHeightPx,
                contentScaleMode = request.contentScaleMode.nativeValue,
                decodeSizeBucketPx = request.decodeSizeBucketPx,
            )
        }
    }

internal typealias OhosResourceImageDecodeFn =
    (OhosResourceImageSource, OhosResourceImageDecodeRequest) -> ImageBitmap?

@Volatile
private var resourceImageDecodeFn: OhosResourceImageDecodeFn? = null

internal fun installOhosResourceImageDecode(decode: OhosResourceImageDecodeFn) {
    resourceImageDecodeFn = decode
}

internal fun isOhosResourceImageDecodeInstalled(): Boolean = resourceImageDecodeFn != null

internal fun decodeResourceImage(
    source: OhosResourceImageSource,
    request: OhosResourceImageDecodeRequest,
): ImageBitmap? = resourceImageDecodeFn?.invoke(source, request)
