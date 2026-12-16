/*
 * Copyright 2025 The Android Open Source Project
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
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.KLogLevel
import androidx.compose.ui.graphics.OhosNativeDmaDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageSource
import androidx.compose.ui.graphics.OhosTargetSizeContentScaleMode
import androidx.compose.ui.graphics.decodeImageBitmapWithTargetSizeDma
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.OhosImageDecodeSessionKey
import androidx.compose.ui.platform.resolveOhosImageDecodeSessionKey
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlinx.coroutines.CancellationException
import org.jetbrains.skia.DirectContext

internal fun decodeTargetSizeDmaImage(
    bytes: ByteArray,
    request: OhosNativeDmaDecodeRequest,
    sourceKey: String,
): ImageBitmap? {
    val bitmap =
        try {
            decodeImageBitmapWithTargetSizeDma(bytes, request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Catch only Exception, not Error/OOM/LinkageError — CancellationException is rethrown
            // above.
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                kLog.e("Target-size DMA decode failed for $sourceKey: ${error.message}")
            }
            null
        }
    return bitmap?.also {
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
            kLog.d(
                "ImageDecode:",
                "path=target_size_dma source=$sourceKey decoded=${request.desiredWidthPx}x${request.desiredHeightPx} " +
                    "crop=${request.cropX},${request.cropY} ${request.cropWidth}x${request.cropHeight}",
            )
        }
    }
}

internal suspend fun loadResourceImagePhase(
    directContext: DirectContext?,
    controllerId: String?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    cacheKey: String?,
    rawFilePath: String? = null,
    mediaResId: Int? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    publishToCache: Boolean = true,
    expectedManagerGeneration: Long? = null,
    decodeSessionKey: OhosImageDecodeSessionKey? = null,
): ImageBitmap? {
    val cacheWriteKey = cacheKey.takeIf { publishToCache }
    if (!canUseResourceImageDecode(decodeConfig = decodeConfig) || controllerId.isNullOrEmpty()) return null
    if (mediaResId == null && rawFilePath.isNullOrEmpty()) return null
    val targetSizeDecodeEnabled =
        resolveTargetSizeDecodeEnabled(
            targetWidthPx,
            targetHeightPx,
            enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
        )
    val decodeSession = decodeSessionKey ?: resolveOhosImageDecodeSessionKey(controllerId, directContext)
    maybeGetCachedNoCopyImageBitmap(
        cacheKey = cacheWriteKey,
        decodeSession = decodeSession,
        directContext = directContext,
        sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
    )?.let { return it }
    val contentScaleMode = resolveTargetSizeContentScaleMode(contentScale)
    val useTargetSize = targetSizeDecodeEnabled && contentScaleMode != null
    val request =
        OhosResourceImageDecodeRequest(
            targetWidthPx = targetWidthPx.takeIf { useTargetSize },
            targetHeightPx = targetHeightPx.takeIf { useTargetSize },
            contentScaleMode = contentScaleMode ?: OhosTargetSizeContentScaleMode.Default,
            decodeSizeBucketPx = (decodeConfig?.decodeSizeBucketPx ?: OhosImageLoadConfig.decodeSizeBucketPx),
        )
    return runOnDecodeMain {
        if (OhosImageLoadConfig.parallelDecodeEnabled) {
            OhosPackagedDecodeScheduler.decode(
                controllerId = controllerId,
                sourceKey = sourceKey,
                cacheKey = cacheWriteKey,
                rawFilePath = rawFilePath,
                mediaResId = mediaResId,
                request = request,
                expectedGeneration = expectedManagerGeneration,
                decodeSession = decodeSession,
                directContext = directContext,
            )
        } else {
            OhosAssetReader.withAcquiredNativeResourceManagerLease(controllerId) { lease ->
                OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
                val source =
                    if (mediaResId != null) {
                        OhosResourceImageSource.MediaResource(lease.manager, mediaResId)
                    } else {
                        OhosResourceImageSource.RawFile(
                            lease.manager,
                            OhosAssetReader.normalizeRawFilePath(rawFilePath!!),
                        )
                    }
                decodePackagedResourceImage(source, request, sourceKey)?.let {
                    cacheAndReturn(
                        cacheWriteKey,
                        it,
                        decodeSession,
                        directContext,
                        sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
                    )
                }
            }
        }
    }
}

internal suspend fun loadImageBitmapDmaPhase(
    bytes: ByteArray,
    directContext: DirectContext?,
    controllerId: String?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    cacheKey: String?,
    rawFilePath: String? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
    cropAtDecode: Boolean = true,
    dispatchTargetSizeDecode: Boolean = true,
    targetSizeDecodeBucketPx: Int = 1,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    publishToCache: Boolean = true,
    expectedManagerGeneration: Long? = null,
    decodeSessionKey: OhosImageDecodeSessionKey? = null,
): ImageBitmap? {
    if (expectedManagerGeneration != null && !rawFilePath.isNullOrEmpty() && !controllerId.isNullOrEmpty()) {
        return OhosAssetReader.withAcquiredNativeResourceManagerLeaseSuspend(controllerId) { lease ->
            OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
            loadImageBitmapDmaPhase(
                decodeSessionKey = decodeSessionKey,
                bytes = bytes,
                directContext = directContext,
                controllerId = controllerId,
                sourceKey = sourceKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                cacheKey = cacheKey,
                rawFilePath = rawFilePath,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                cropAtDecode = cropAtDecode,
                dispatchTargetSizeDecode = dispatchTargetSizeDecode,
                targetSizeDecodeBucketPx = targetSizeDecodeBucketPx,
                decodeConfig = decodeConfig,
                publishToCache = publishToCache,
            )
        }
    }
    val cacheWriteKey = cacheKey.takeIf { publishToCache }
    if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable)) return null
    val targetSizeDecodeEnabled =
        resolveTargetSizeDecodeEnabled(
            targetWidthPx,
            targetHeightPx,
            enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
        )
    val useTargetSizeDma =
        canUseTargetSizeDmaDecode(
            targetWidthPx,
            targetHeightPx,
            enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
            decodeConfig = decodeConfig,
        )
    if (!useTargetSizeDma && directContext == null) return null
    val decodeSession = decodeSessionKey ?: resolveOhosImageDecodeSessionKey(controllerId, directContext)
    if (useTargetSizeDma) {
        val targetSizeBucket = targetSizeDecodeBucketPx.coerceAtLeast(1)
        val decodeTargetWidthPx = ceilToBucket(targetWidthPx!!, targetSizeBucket)
        val decodeTargetHeightPx = ceilToBucket(targetHeightPx!!, targetSizeBucket)
        val targetSizeDmaFlightKey =
            if (publishToCache) {
                buildTargetSizeDmaCacheKey(
                    sourceKey = sourceKey,
                    decodeSession = decodeSession,
                    targetWidthPx = decodeTargetWidthPx,
                    targetHeightPx = decodeTargetHeightPx,
                    contentScale = contentScale,
                )
            } else {
                null
            }
        // The outer owner handles cache and in-flight deduplication when publishToCache is false.
        val targetSizeDmaCacheKey = cacheWriteKey ?: targetSizeDmaFlightKey

        fun cachedTarget(): ImageBitmap? =
            maybeGetCachedNoCopyImageBitmap(
                cacheKey = targetSizeDmaCacheKey,
                decodeSession = decodeSession,
                directContext = directContext,
                sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
            )
        cachedTarget()?.let { return it }

        suspend fun decodeTargetSizeDma(): ImageBitmap? {
            return NativeDmaDecodeFlightRegistry.decodeOnce(targetSizeDmaFlightKey) {
                cachedTarget() ?: run {
                    val targetSizeDmaBytes =
                        resolveEncodedBytesForSkiaFallback(
                            encodedBytes = bytes,
                            rawFilePath = rawFilePath,
                            controllerId = controllerId.orEmpty(),
                        )
                    val targetSizeDmaRequest =
                        resolveNativeDmaDecodeRequest(
                            bytes = targetSizeDmaBytes,
                            targetWidthPx = decodeTargetWidthPx,
                            targetHeightPx = decodeTargetHeightPx,
                            contentScale = contentScale,
                            allowFullDecode = true,
                            cropAtDecode = cropAtDecode,
                            decodeConfig = decodeConfig,
                        )
                    if (
                        targetSizeDmaRequest.desiredWidthPx <= 0 ||
                        targetSizeDmaRequest.desiredHeightPx <= 0
                    ) {
                        return@run null
                    }
                    decodeTargetSizeDmaImage(
                        targetSizeDmaBytes,
                        targetSizeDmaRequest,
                        sourceKey,
                    )?.let { bitmap ->
                        cacheAndReturn(
                            targetSizeDmaCacheKey,
                            bitmap,
                            decodeSession,
                            directContext,
                            sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
                        )
                    }
                }
            }
        }
        val targetSizeDmaBitmap =
            if (dispatchTargetSizeDecode) {
                runOnDecodeDefault { decodeTargetSizeDma() }
            } else {
                decodeTargetSizeDma()
            }
        if (targetSizeDmaBitmap != null) {
            return targetSizeDmaBitmap
        }
    }
    return loadSkiaDmaImportPhase(
        bytes = bytes,
        directContext = directContext ?: return null,
        controllerId = controllerId,
        sourceKey = sourceKey,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        cacheKey = cacheWriteKey,
        rawFilePath = rawFilePath,
        decodeSession = decodeSession,
        targetSizeDecodeEnabled = targetSizeDecodeEnabled,
        decodeConfig = decodeConfig,
    )
}
