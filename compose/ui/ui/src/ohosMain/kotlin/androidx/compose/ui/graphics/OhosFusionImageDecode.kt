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

import kotlin.concurrent.Volatile
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi

internal data class OhosNativeDmaDecodeRequest(
    val desiredWidthPx: Int = 0,
    val desiredHeightPx: Int = 0,
    val cropX: Int = 0,
    val cropY: Int = 0,
    val cropWidth: Int = 0,
    val cropHeight: Int = 0,
)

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

internal data class OhosResourceImageDecodeRequest(
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val contentScaleMode: OhosTargetSizeContentScaleMode,
    val decodeSizeBucketPx: Int,
)

internal typealias OhosTargetSizeDmaDecodeFn =
    (ByteArray, OhosNativeDmaDecodeRequest) -> ImageBitmap?

internal typealias OhosResourceImageDecodeFn =
    (OhosResourceImageSource, OhosResourceImageDecodeRequest) -> ImageBitmap?

@Volatile
private var targetSizeDmaDecodeFn: OhosTargetSizeDmaDecodeFn? = null

@Volatile
private var resourceImageDecodeFn: OhosResourceImageDecodeFn? = null

internal fun installOhosTargetSizeDmaDecode(decode: OhosTargetSizeDmaDecodeFn) {
    targetSizeDmaDecodeFn = decode
}

internal fun installOhosResourceImageDecode(decode: OhosResourceImageDecodeFn) {
    resourceImageDecodeFn = decode
}

internal fun isOhosTargetSizeDmaDecodeInstalled(): Boolean = targetSizeDmaDecodeFn != null

internal fun isOhosResourceImageDecodeInstalled(): Boolean = resourceImageDecodeFn != null

internal fun decodeImageBitmapWithTargetSizeDma(
    bytes: ByteArray,
    request: OhosNativeDmaDecodeRequest,
): ImageBitmap? = targetSizeDmaDecodeFn?.invoke(bytes, request)

internal fun decodeResourceImage(
    source: OhosResourceImageSource,
    request: OhosResourceImageDecodeRequest,
): ImageBitmap? = resourceImageDecodeFn?.invoke(source, request)
