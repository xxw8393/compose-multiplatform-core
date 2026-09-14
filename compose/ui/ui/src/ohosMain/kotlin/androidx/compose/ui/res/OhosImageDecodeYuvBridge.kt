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
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.skia.DirectContext

/**
 * Skia-only YUV decode bridge. Registered from [registerSkiaImageDecodeBackend];
 * Fusion builds leave delegates null so [ohosArm64Main] paths skip YUV.
 */
internal object OhosImageDecodeYuvBridge {
    var loadFromBytes: ((
        bytes: ByteArray,
        skiaDirectContext: DirectContext,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String,
        skipDmaFirst: Boolean,
        decodeConfig: OhosImageDecodeConfigSnapshot?,
    ) -> ImageBitmap?)? = null

    var loadFromRawFilePath: ((
        path: String,
        controllerId: String,
        skiaDirectContext: DirectContext,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String,
        decodeConfig: OhosImageDecodeConfigSnapshot?,
    ) -> ImageBitmap?)? = null
}
