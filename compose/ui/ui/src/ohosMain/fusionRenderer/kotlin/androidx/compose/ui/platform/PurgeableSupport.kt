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
package androidx.compose.ui.platform

import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.res.OhosPurgeableImageBackend
import androidx.compose.ui.res.OhosPurgeableImageMemory
import org.jetbrains.skia.impl.SkikoOverlayExports
import org.jetbrains.skia.pinPurgeableMemory
import org.jetbrains.skia.unpinPurgeableMemory
import org.jetbrains.skiko.InternalSkikoApi

@OptIn(InternalSkikoApi::class)
internal fun installPurgeableSupport() {
    OhosPurgeableImageMemory.backend =
        OhosPurgeableImageBackend(
            identity = {
                val image = it.asSkiaImageOrNull()
                if (isFusionRenderer() && image != null && !image.isClosed) {
                    SkikoOverlayExports.ptrOf(image)
                } else {
                    null
                }
            },
            pin = {
                it.asSkiaImageOrNull()?.let { image -> SkikoOverlayExports.pinPurgeableMemory(image) } ?: true
            },
            unpin = {
                it.asSkiaImageOrNull()?.let { image -> SkikoOverlayExports.unpinPurgeableMemory(image) } ?: true
            },
            hasExclusiveNativeReference = {
                it.asSkiaImageOrNull()?.let { image -> !image.isClosed && image.refCount == 1 } ?: false
            },
        )
}
