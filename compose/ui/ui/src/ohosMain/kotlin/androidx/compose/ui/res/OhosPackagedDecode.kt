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

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.res

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.OhosResourceImageDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageSource
import androidx.compose.ui.platform.OhosImageDecodeSessionKey
import androidx.compose.ui.res.internal.OhosAssetReader
import org.jetbrains.skia.DirectContext

internal const val RAW_FILE_DECODE_LIMIT = 6
internal const val MEDIA_DECODE_LIMIT = 4

/** A single packaged image request, shared by the serial and parallel decode paths. */
internal data class OhosPackagedDecode(
    val controllerId: String,
    val sourceKey: String,
    val cacheKey: String?,
    val rawFilePath: String?,
    val mediaResId: Int?,
    val request: OhosResourceImageDecodeRequest,
    val expectedGeneration: Long?,
    val decodeSession: OhosImageDecodeSessionKey,
    val directContext: DirectContext?,
) {
    fun cached(): ImageBitmap? =
        maybeGetCachedNoCopyImageBitmap(
            cacheKey = cacheKey,
            decodeSession = decodeSession,
            directContext = directContext,
            sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
        )

    fun decodeBlocking(): ImageBitmap? =
        OhosAssetReader.withAcquiredNativeResourceManagerLease(controllerId) { lease ->
            OhosAssetReader.checkGeneration(lease, expectedGeneration)
            val source =
                if (mediaResId != null) {
                    OhosResourceImageSource.MediaResource(lease.manager, mediaResId)
                } else {
                    OhosResourceImageSource.RawFile(
                        lease.manager,
                        OhosAssetReader.normalizeRawFilePath(requireNotNull(rawFilePath)),
                    )
                }
            decodePackagedResourceImage(source, request, sourceKey)
        }

    fun publish(bitmap: ImageBitmap): ImageBitmap =
        cacheAndReturn(
            cacheKey,
            bitmap,
            decodeSession,
            directContext,
            sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
        )
}
