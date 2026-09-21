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
import androidx.compose.ui.platform.OhosImageDecodeContext
import androidx.compose.ui.platform.resolveActiveRendererBackendId
import org.jetbrains.skia.DirectContext

private const val SKIA_BACKEND_ID = 0
private const val FUSION_RENDERER_BACKEND_ID = 1

internal data class OhosBytesDecodeRequest(
    val bytes: ByteArray,
    val directContext: DirectContext?,
    val controllerId: String?,
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val sourceKey: String,
    val contentScale: ContentScale?,
    val enableTargetSizeDecodeOverride: Boolean?,
)

internal data class OhosRawFileDecodeRequest(
    val path: String,
    val controllerId: String,
    val skiaDirectContext: DirectContext?,
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val contentScale: ContentScale?,
    val sourceKey: String,
    val enableTargetSizeDecodeOverride: Boolean?,
)

internal data class OhosExternalBytesDecodeRequest(
    val bytes: ByteArray,
    val decodeContext: OhosImageDecodeContext?,
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val sourceKey: String,
    val contentScale: ContentScale?,
    val enableTargetSizeDecodeOverride: Boolean?,
)

internal data class OhosExternalFileDecodeRequest(
    val path: String,
    val decodeContext: OhosImageDecodeContext?,
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val sourceKey: String,
    val contentScale: ContentScale?,
    val enableTargetSizeDecodeOverride: Boolean?,
)

/**
 * Per-renderer image decode implementation.
 *
 * Skia renderer registers DMA/YUV in [ohosMain/skia]; fusion renderer registers
 * legacy decode in [ohosMain/fusionRenderer]. Fusion target-size/resource DMA is supplied through
 * graphics capability hooks, so common resource code does not branch on renderer identity.
 */
internal interface OhosImageDecodeBackend {
    fun decodeBytes(request: OhosBytesDecodeRequest): ImageBitmap

    fun decodeRawFile(request: OhosRawFileDecodeRequest): ImageBitmap?

    suspend fun decodeExternalBytesWithNativeDma(
        request: OhosExternalBytesDecodeRequest,
    ): ImageBitmap?

    suspend fun decodeExternalFileWithNativeDma(
        request: OhosExternalFileDecodeRequest,
    ): ImageBitmap?
}

internal object OhosImageDecodeBackendProvider {
    private var skiaBackend: OhosImageDecodeBackend? = null
    private var fusionBackend: OhosImageDecodeBackend? = null

    fun registerSkia(backend: OhosImageDecodeBackend) {
        skiaBackend = backend
    }

    fun registerFusion(backend: OhosImageDecodeBackend) {
        fusionBackend = backend
    }

    fun active(): OhosImageDecodeBackend {
        val backendId = resolveActiveRendererBackendId()
        val backend = when (backendId) {
            SKIA_BACKEND_ID -> skiaBackend
            FUSION_RENDERER_BACKEND_ID -> fusionBackend
            else -> null
        }
        return backend ?: skiaBackend ?: fusionBackend
            ?: error(
                "No image decode backend registered for ${backendName(backendId)}. " +
                    "Ensure skia and/or fusion renderer modules are included in the build."
            )
    }

    fun decodeBytes(request: OhosBytesDecodeRequest): ImageBitmap = active().decodeBytes(request)

    fun decodeRawFile(request: OhosRawFileDecodeRequest): ImageBitmap? = active().decodeRawFile(request)

    suspend fun decodeExternalBytesWithNativeDma(
        request: OhosExternalBytesDecodeRequest,
    ): ImageBitmap? = active().decodeExternalBytesWithNativeDma(request)

    suspend fun decodeExternalFileWithNativeDma(
        request: OhosExternalFileDecodeRequest,
    ): ImageBitmap? = active().decodeExternalFileWithNativeDma(request)

    private fun backendName(backendId: Int): String = when (backendId) {
        SKIA_BACKEND_ID -> "skia"
        FUSION_RENDERER_BACKEND_ID -> "fusion-renderer"
        else -> "unknown($backendId)"
    }
}
