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

import androidx.annotation.RestrictTo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.synchronized
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.peekEncodedImageDimensionsFromRawFile
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

private class OhosDecodeFlight<T> {
    val result = CompletableDeferred<T>()
    var users = 0
}

private class OhosDecodeFlightRetryException : Exception()

private class OhosDecodeFlightRegistry<K : Any, T> {
    private val guard = platformLockObject()
    private val flights = mutableMapOf<K, OhosDecodeFlight<T>>()

    /**
     * Shares one result only among callers that overlap in time; this is not a persistent cache.
     */
    suspend fun decodeOnce(key: K, block: suspend () -> T): T {
        while (true) {
            var isProducer = false
            val entry =
                synchronized(guard) {
                    flights[key]?.also { it.users++ }
                        ?: OhosDecodeFlight<T>().also {
                            it.users = 1
                            flights[key] = it
                            isProducer = true
                        }
                }
            try {
                if (isProducer) {
                    try {
                        val value = block()
                        entry.result.complete(value)
                        return value
                    } catch (error: CancellationException) {
                        synchronized(guard) { if (flights[key] === entry) flights.remove(key) }
                        entry.result.completeExceptionally(OhosDecodeFlightRetryException())
                        throw error
                    } catch (error: Throwable) {
                        entry.result.completeExceptionally(error)
                        throw error
                    }
                }
                return entry.result.await()
            } catch (_: OhosDecodeFlightRetryException) {
                // The cancelled producer removed the flight; retry to elect a new producer.
            } finally {
                synchronized(guard) {
                    entry.users--
                    if (entry.users == 0 && flights[key] === entry) {
                        flights.remove(key)
                    }
                }
            }
        }
    }
}

private enum class OhosPackagedResourceSource {
    RawFile,
    MediaResource,
}

private const val RAW_FILE_RESOURCE_DECODE_PARALLELISM = 6
private const val MEDIA_RESOURCE_DECODE_PARALLELISM = 4

private object OhosPackagedResourceDecodeLimiter {
    private val rawFileSemaphore = Semaphore(RAW_FILE_RESOURCE_DECODE_PARALLELISM)
    private val mediaResourceSemaphore = Semaphore(MEDIA_RESOURCE_DECODE_PARALLELISM)

    suspend fun <T> withPermit(source: OhosPackagedResourceSource, block: suspend () -> T): T {
        val semaphore =
            when (source) {
                OhosPackagedResourceSource.RawFile -> rawFileSemaphore
                OhosPackagedResourceSource.MediaResource -> mediaResourceSemaphore
            }
        var acquired = false
        return try {
            semaphore.acquire()
            acquired = true
            block()
        } finally {
            if (acquired) semaphore.release()
        }
    }
}

private data class OhosPainterDecodeFlightKey(
    val cacheKey: String,
    val source: OhosPackagedResourceSource,
    val targetSizeDecodeEnabled: Boolean,
    val nativeDmaEnabled: Boolean,
    val skiaEncodedNoCopyEnabled: Boolean,
    val dmaSkipFirstWhenTargetToSrcMaxAxisRatio: Float,
    val decodeSizeBucketPx: Int,
)

private val OhosPainterDecodeFlightRegistry =
    OhosDecodeFlightRegistry<OhosPainterDecodeFlightKey, ImageBitmap>()

@Immutable
class OhosPainterResource(
    val painter: Painter,
    val modifier: Modifier,
    val isLoading: Boolean = false,
)

@Composable
fun rememberOhosPainterResource(
    path: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    decodeOnlyWhenVisible: Boolean = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
): OhosPainterResource = rememberOhosResourcePainterBundle(
    sourceKey = "path_$path",
    rawFilePath = path,
    explicitTargetWidthPx = targetWidthPx,
    explicitTargetHeightPx = targetHeightPx,
    contentScale = contentScale,
    decodeOnlyWhenVisible = decodeOnlyWhenVisible,
)

@Composable
fun rememberOhosPainterResource(
    resId: Int,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    decodeOnlyWhenVisible: Boolean = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
): OhosPainterResource = rememberOhosResourcePainterBundle(
    sourceKey = "resId_$resId",
    mediaResId = resId,
    explicitTargetWidthPx = targetWidthPx,
    explicitTargetHeightPx = targetHeightPx,
    contentScale = contentScale,
    decodeOnlyWhenVisible = decodeOnlyWhenVisible,
)

@Composable
fun rememberOhosLazyListImage(
    path: String,
    contentScale: ContentScale? = null,
): OhosPainterResource = rememberOhosPainterResource(
    path = path,
    contentScale = contentScale,
    decodeOnlyWhenVisible = true,
)

/**
 * Restricted bridge for Compose Resources static raster drawables on OHOS. Returns null when the
 * fast path cannot preserve the existing Painter contract.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP_PREFIX)
@Composable
fun rememberOhosComposeResourcePainter(
    path: String,
    resourceDensityDpi: Int,
    targetDensityDpi: Int,
): Painter? {
    if (
        !canUseComposeResourcePainterFastPath(
            enabled = OhosImageLoadConfig.useComposeResourcePainterFastPath,
            path = path,
            resourceDensityDpi = resourceDensityDpi,
            targetDensityDpi = targetDensityDpi,
            decodeOnlyWhenVisible = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
        )
    ) {
        return null
    }
    val encodedDimensions =
        remember(path) {
            runCatching {
                    OhosAssetReader.withAcquiredNativeResourceManager { manager ->
                        peekEncodedImageDimensionsFromRawFile(manager, path)
                    }
                }
                .getOrNull()
        } ?: return null
    val stableIntrinsicHint =
        remember(encodedDimensions, resourceDensityDpi, targetDensityDpi) {
            resolveComposeResourceIntrinsicHint(
                encodedWidth = encodedDimensions.first,
                encodedHeight = encodedDimensions.second,
                resourceDensityDpi = resourceDensityDpi,
                targetDensityDpi = targetDensityDpi,
            )
        } ?: return null
    remember(path, resourceDensityDpi, targetDensityDpi) {
        println(
            "zcstag ComposeResource painter fast path path=$path " +
                "resourceDensityDpi=$resourceDensityDpi targetDensityDpi=$targetDensityDpi"
        )
    }
    return rememberOhosResourcePainterBundle(
            sourceKey = "compose_resource_${path}_${resourceDensityDpi}_${targetDensityDpi}",
            rawFilePath = path,
            explicitTargetWidthPx = null,
            explicitTargetHeightPx = null,
            contentScale = null,
            decodeOnlyWhenVisible = false,
            stableIntrinsicHint = stableIntrinsicHint,
        )
        .painter
}

@Composable
internal fun rememberOhosResourcePainterBundle(
    sourceKey: String,
    rawFilePath: String? = null,
    mediaResId: Int? = null,
    explicitTargetWidthPx: Int? = null,
    explicitTargetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    decodeOnlyWhenVisible: Boolean,
    stableIntrinsicHint: Size? = null,
): OhosPainterResource {
    require((rawFilePath != null) xor (mediaResId != null))
    val context = LocalContext.current
    val target = rememberOhosImageDecodeTarget(decodeOnlyWhenVisible)
    val targetWidthPx = explicitTargetWidthPx ?: target.widthPx
    val targetHeightPx = explicitTargetHeightPx ?: target.heightPx
    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    val shouldDecode = target.shouldStartDecode(targetReady)
    val decodeTargetWidthPx =
        if (OhosImageLoadConfig.enableTargetSizeDecodeExperimental) targetWidthPx else null
    val decodeTargetHeightPx =
        if (OhosImageLoadConfig.enableTargetSizeDecodeExperimental) targetHeightPx else null
    var imageBitmap by remember(sourceKey) { mutableStateOf<ImageBitmap?>(null) }
    var isLoading by remember(sourceKey) { mutableStateOf(false) }

    LaunchedEffect(
        sourceKey,
        decodeTargetWidthPx,
        decodeTargetHeightPx,
        contentScale,
        shouldDecode,
    ) {
        if (!shouldDecode) return@LaunchedEffect
        val cacheKey =
            buildDecodedBitmapCacheKey(
                sourceKey = sourceKey,
                targetWidthPx = decodeTargetWidthPx,
                targetHeightPx = decodeTargetHeightPx,
                contentScale = contentScale,
            )
        if (OhosImageCache.isEnabled) {
            OhosImageCache.get(cacheKey)?.let {
                imageBitmap = it
                return@LaunchedEffect
            }
        }

        isLoading = true
        OhosImageDecodeTrace.decodeStart(
            sourceKey,
            decodeTargetWidthPx ?: -1,
            decodeTargetHeightPx ?: -1,
        )
        try {
            val source =
                if (rawFilePath != null) {
                    OhosPackagedResourceSource.RawFile
                } else {
                    OhosPackagedResourceSource.MediaResource
                }
            val flightKey =
                OhosPainterDecodeFlightKey(
                    cacheKey = cacheKey,
                    source = source,
                    targetSizeDecodeEnabled =
                        OhosImageLoadConfig.enableTargetSizeDecodeExperimental,
                    nativeDmaEnabled = OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable,
                    skiaEncodedNoCopyEnabled = OhosImageLoadConfig.useSkiaEncodedNoCopy,
                    dmaSkipFirstWhenTargetToSrcMaxAxisRatio =
                        OhosImageLoadConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio,
                    decodeSizeBucketPx = OhosImageLoadConfig.decodeSizeBucketPx,
                )
            val decoded =
                OhosPainterDecodeFlightRegistry.decodeOnce(flightKey) {
                    (if (OhosImageCache.isEnabled) OhosImageCache.get(cacheKey) else null)
                        ?: OhosPackagedResourceDecodeLimiter.withPermit(source) {
                            val bitmap =
                                if (rawFilePath != null) {
                                    if (OhosImageLoadConfig.decodeOnBackgroundThread) {
                                        withContext(Dispatchers.Default) {
                                            loadImageFromResource(
                                                context = context,
                                                path = rawFilePath,
                                                skiaDirectContext = null,
                                                targetWidthPx = decodeTargetWidthPx,
                                                targetHeightPx = decodeTargetHeightPx,
                                                contentScale = contentScale,
                                            )
                                        }
                                    } else {
                                        loadImageFromResource(
                                            context = context,
                                            path = rawFilePath,
                                            skiaDirectContext = null,
                                            targetWidthPx = decodeTargetWidthPx,
                                            targetHeightPx = decodeTargetHeightPx,
                                            contentScale = contentScale,
                                        )
                                    }
                                } else {
                                    val dmaResult =
                                        if (OhosImageLoadConfig.decodeOnBackgroundThread) {
                                            withContext(Dispatchers.Default) {
                                                tryLoadOhosMediaResourceWithDma(
                                                    resId = mediaResId!!,
                                                    targetWidthPx = decodeTargetWidthPx,
                                                    targetHeightPx = decodeTargetHeightPx,
                                                    contentScale = contentScale,
                                                )
                                            }
                                        } else {
                                            tryLoadOhosMediaResourceWithDma(
                                                resId = mediaResId!!,
                                                targetWidthPx = decodeTargetWidthPx,
                                                targetHeightPx = decodeTargetHeightPx,
                                                contentScale = contentScale,
                                            )
                                        }
                                    if (dmaResult != null) {
                                        OhosImageDecodeTrace.decodeSuccess(
                                            sourceKey,
                                            dmaResult.width,
                                            dmaResult.height,
                                            usedDma = true,
                                        )
                                    }
                                    dmaResult
                                        ?: loadImageFromResource(
                                            context = context,
                                            resId = mediaResId!!,
                                            skiaDirectContext = null,
                                            targetWidthPx = decodeTargetWidthPx,
                                            targetHeightPx = decodeTargetHeightPx,
                                            contentScale = contentScale,
                                            allowNativeDma = false,
                                        )
                                }
                            if (OhosImageCache.isEnabled) OhosImageCache.put(cacheKey, bitmap)
                            bitmap
                        }
                }
            imageBitmap = decoded
        } catch (error: CancellationException) {
            throw error
        } catch (t: Throwable) {
            OhosImageDecodeTrace.decodeFail(sourceKey, t.message ?: t::class.simpleName.orEmpty())
            kLog.e("OhosPainterResource:", "decode failed source=$sourceKey reason=${t.message}")
        } finally {
            isLoading = false
        }
    }

    val painter =
        remember(target, imageBitmap, stableIntrinsicHint) {
            OhosAutoTargetPainter(
                decodeTarget = target,
                bitmap = imageBitmap,
                intrinsicHint = stableIntrinsicHint,
                preferIntrinsicHintAfterDecode = stableIntrinsicHint != null,
            )
        }
    val modifier =
        remember(painter, decodeOnlyWhenVisible) {
            buildOhosAutoDecodeModifier(painter, decodeOnlyWhenVisible)
        }
    return OhosPainterResource(painter = painter, modifier = modifier, isLoading = isLoading)
}
