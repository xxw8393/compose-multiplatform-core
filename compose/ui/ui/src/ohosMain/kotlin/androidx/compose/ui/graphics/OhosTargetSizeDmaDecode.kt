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

/**
 * Target-size DMA decoder for the active renderer.
 *
 * Resource loading uses this renderer-neutral hook and never selects a renderer directly.
 */
internal typealias OhosTargetSizeDmaDecodeFn =
    (ByteArray, OhosNativeDmaDecodeRequest) -> ImageBitmap?

@Volatile
private var targetSizeDmaDecodeFn: OhosTargetSizeDmaDecodeFn? = null

internal fun installOhosTargetSizeDmaDecode(decode: OhosTargetSizeDmaDecodeFn) {
    targetSizeDmaDecodeFn = decode
}

internal fun isOhosTargetSizeDmaDecodeInstalled(): Boolean = targetSizeDmaDecodeFn != null

internal fun decodeImageBitmapWithTargetSizeDma(
    bytes: ByteArray,
    request: OhosNativeDmaDecodeRequest,
): ImageBitmap? = targetSizeDmaDecodeFn?.invoke(bytes, request)
