/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.graphics

import org.jetbrains.skia.DirectContext

/**
 * Skia self-render hook for native DMA decode. Fusion builds never call [installOhosSkiaNativeDmaDecode];
 * [decodeImageBitmapWithNativeDma] then returns null and [loadImageBitmap] uses the normal Skia/fallback path.
 */
internal typealias OhosSkiaNativeDmaDecodeFn = (ByteArray, DirectContext) -> ImageBitmap?

private var nativeDmaDecodeFn: OhosSkiaNativeDmaDecodeFn? = null

internal fun installOhosSkiaNativeDmaDecode(decode: OhosSkiaNativeDmaDecodeFn) {
    nativeDmaDecodeFn = decode
}

internal fun decodeImageBitmapWithNativeDma(
    bytes: ByteArray,
    directContext: DirectContext,
): ImageBitmap? = nativeDmaDecodeFn?.invoke(bytes, directContext)
