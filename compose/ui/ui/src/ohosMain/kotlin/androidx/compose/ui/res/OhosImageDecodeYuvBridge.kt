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

    /**
     * Decode-only half. Fusion leaves this null. The handle owns a native surface until
     * [importSurface] or [releaseSurface] runs.
     */
    var decodeSurfaceFromBytes: ((
        bytes: ByteArray,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String,
        decodeConfig: OhosImageDecodeConfigSnapshot?,
    ) -> OhosYuvSurfaceHandle?)? = null

    var decodeSurfaceFromRawFile: ((
        path: String,
        controllerId: String,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        contentScale: ContentScale?,
        sourceKey: String,
        decodeConfig: OhosImageDecodeConfigSnapshot?,
    ) -> OhosYuvSurfaceHandle?)? = null

    /** EGL import. Releases the native surface before returning. */
    var importSurface: ((
        surface: OhosYuvSurfaceHandle,
        skiaDirectContext: DirectContext,
        sourceKey: String,
    ) -> ImageBitmap?)? = null

    /** Release a surface that will not be imported (cancellation between decode and import). */
    var releaseSurface: ((surface: OhosYuvSurfaceHandle) -> Unit)? = null
}

/** Opaque native DMA surface produced on a background dispatcher and imported on Main. */
internal class OhosYuvSurfaceHandle internal constructor(
    internal val native: Any,
)
