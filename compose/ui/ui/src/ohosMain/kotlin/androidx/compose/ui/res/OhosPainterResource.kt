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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.synchronized
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.peekEncodedImageDimensionsFromRawFile
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalOhosComposeControllerId
import androidx.compose.ui.platform.LocalOhosSkiaDirectContext
import androidx.compose.ui.platform.LocalOhosSkiaDirectContextGeneration
import androidx.compose.ui.platform.resolveOhosImageDecodeSessionKey
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive

internal enum class OhosPackagedResourceSource {
    RawFile,
    MediaResource,
}

@Immutable
internal data class OhosPainterDecodeKey(
    val cacheKey: String,
    val source: OhosPackagedResourceSource,
    val resourceManagerGeneration: Long,
    val options: OhosImageDecodeConfigSnapshot,
    val targetWidthPx: Int? = null,
    val targetHeightPx: Int? = null,
)

private const val COMPOSE_RESOURCE_MAX_CALLSITE_JOBS = 16

internal sealed interface OhosCallsiteLoadResult<out T> {
    data class Success<T>(val value: T) : OhosCallsiteLoadResult<T>

    data class Failure(val error: Throwable) : OhosCallsiteLoadResult<Nothing>
}

/**
 * Owns producer jobs for one Compose call site. A resource-keyed waiter may be cancelled without
 * cancelling its producer; leaving composition cancels the remembered scope and all producers.
 */
internal class OhosCallsiteLoadController<K : Any, T>(
    private val scope: CoroutineScope,
    private val maxJobs: Int = COMPOSE_RESOURCE_MAX_CALLSITE_JOBS,
) {
    private class Entry<T>(val sequence: Long, val deferred: Deferred<OhosCallsiteLoadResult<T>>)

    private val guard = platformLockObject()
    private val jobs = LinkedHashMap<K, Entry<T>>()
    private var nextSequence = 0L

    fun request(
        key: K,
        onCapacityEviction: (K) -> Unit = {},
        producer: suspend () -> T,
    ): Deferred<OhosCallsiteLoadResult<T>> {
        var existing: Deferred<OhosCallsiteLoadResult<T>>? = null
        var created: Deferred<OhosCallsiteLoadResult<T>>? = null
        var evicted: Deferred<OhosCallsiteLoadResult<T>>? = null
        var capacityEviction = false
        synchronized(guard) {
            jobs[key]
                ?.deferred
                ?.takeIf { !it.isCompleted }
                ?.let {
                    existing = it
                    return@synchronized
                }
            jobs.remove(key)
            if (jobs.size >= maxJobs.coerceAtLeast(1)) {
                val oldest = jobs.entries.minByOrNull { it.value.sequence }
                if (oldest != null) {
                    jobs.remove(oldest.key)
                    evicted = oldest.value.deferred
                    capacityEviction = !oldest.value.deferred.isCompleted
                }
            }
            val deferred =
                scope.async(start = CoroutineStart.LAZY) {
                    try {
                        OhosCallsiteLoadResult.Success(producer())
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        OhosCallsiteLoadResult.Failure(error)
                    }
                }
            val entry = Entry(sequence = ++nextSequence, deferred = deferred)
            jobs[key] = entry
            deferred.invokeOnCompletion {
                synchronized(guard) { if (jobs[key] === entry) jobs.remove(key) }
            }
            created = deferred
        }
        existing?.let {
            return it
        }
        evicted?.cancel(CancellationException("OHOS image call-site queue limit reached"))
        // Notify outside the lock, only for capacity eviction of unfinished work (queued or
        // running).
        // The new key requests progress for this call site, not a retry of the evicted resource.
        if (capacityEviction && scope.isActive) onCapacityEviction(key)
        return checkNotNull(created).also { it.start() }
    }

    internal fun activeJobCountForTest(): Int = synchronized(guard) { jobs.size }

    fun cancelAll() {
        val deferreds =
            synchronized(guard) { jobs.values.map { it.deferred }.also { jobs.clear() } }
        deferreds.forEach {
            it.cancel(CancellationException("OHOS image call-site fast path disabled"))
        }
    }
}

private data class OhosComposeResourceMetadata(
    val resourceManagerGeneration: Long,
    val width: Int,
    val height: Int,
)

// Default scaling never decodes above source resolution. Only the decode and cache use this
// size. The painter still draws at the requested layout size and density.
internal fun resolveComposeResourceDecodeSize(
    sourceWidth: Int,
    sourceHeight: Int,
    targetWidth: Int?,
    targetHeight: Int?,
): Pair<Int?, Int?> {
    if (targetWidth == null || targetHeight == null) return targetWidth to targetHeight
    return if (targetWidth >= sourceWidth && targetHeight >= sourceHeight) {
        sourceWidth to sourceHeight
    } else {
        targetWidth to targetHeight
    }
}

/**
 * [Painter] plus the [Modifier] chain required for OHOS target-size decode (layout + optional visibility).
 *
 * ```
 * val resource = rememberOhosPainterResource("rawfile/photo.jpg")
 * Image(
 *     painter = resource.painter,
 *     contentDescription = null,
 *     modifier = resource.modifier.then(Modifier.size(96.dp)),
 * )
 * ```
 */
@Immutable
class OhosPainterResource(
    val painter: Painter,
    val modifier: Modifier,
    val isLoading: Boolean = false,
)

/**
 * Bundled painter + layout/visibility modifiers for rawfile paths.
 */
@Composable
fun rememberOhosPainterResource(
    path: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    decodeOnlyWhenVisible: Boolean = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
): OhosPainterResource {
    val skiaDirectContext = LocalOhosSkiaDirectContext.current
    val controllerId = LocalOhosComposeControllerId.current
    val skiaGeneration = LocalOhosSkiaDirectContextGeneration.current
    return rememberOhosResourcePainterBundle(
        cacheKey = "path_$path",
        explicitTargetWidthPx = targetWidthPx,
        explicitTargetHeightPx = targetHeightPx,
        contentScale = contentScale,
        skiaDirectContext = skiaDirectContext,
        skiaGeneration = skiaGeneration,
        controllerId = controllerId,
        encodedBytes = EmptyEncodedBytes,
        rawFilePath = path,
        decodeOnlyWhenVisible = decodeOnlyWhenVisible,
        sourceKey = "path_$path",
    )
}

/**
 * Bundled painter + layout/visibility modifiers for resource IDs.
 */
@Composable
fun rememberOhosPainterResource(
    resId: Int,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    decodeOnlyWhenVisible: Boolean = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
): OhosPainterResource {
    val skiaDirectContext = LocalOhosSkiaDirectContext.current
    val controllerId = LocalOhosComposeControllerId.current
    val skiaGeneration = LocalOhosSkiaDirectContextGeneration.current
    return rememberOhosResourcePainterBundle(
        cacheKey = "resId_$resId",
        explicitTargetWidthPx = targetWidthPx,
        explicitTargetHeightPx = targetHeightPx,
        contentScale = contentScale,
        skiaDirectContext = skiaDirectContext,
        skiaGeneration = skiaGeneration,
        controllerId = controllerId,
        encodedBytes = EmptyEncodedBytes,
        decodeOnlyWhenVisible = decodeOnlyWhenVisible,
        sourceKey = "resId_$resId",
        mediaResId = resId,
    )
}

/**
 * Lazy list helper: layout prefetch may run off-screen, but decode waits until visible.
 *
 * ```
 * val image = rememberOhosLazyListImage(item.path, contentScale = ContentScale.Crop)
 * Image(
 *     painter = image.painter,
 *     contentDescription = item.title,
 *     contentScale = ContentScale.Crop,
 *     modifier = image.modifier.then(Modifier.size(96.dp)),
 * )
 * ```
 */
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
 * Restricted bridge for Compose Resources static raster drawables on OHOS. The call-site Painter
 * keeps its last successful frame while the next resource loads. Cache pressure uses the existing
 * synchronous decoder for a miss, not a second bitmap cache or a different Painter.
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
    )
        return null
    val cacheConfiguration = OhosImageCache.snapshotForComposition()
    if (!cacheConfiguration.isEnabled) return null

    val controllerId = LocalOhosComposeControllerId.current
    val skiaDirectContext = LocalOhosSkiaDirectContext.current
    val skiaGeneration = LocalOhosSkiaDirectContextGeneration.current
    val decodeSession = remember(controllerId, skiaDirectContext, skiaGeneration) {
        resolveOhosImageDecodeSessionKey(controllerId, skiaDirectContext)
    }
    val managerGeneration = OhosAssetReader.generationForComposition(controllerId)
    val target = rememberOhosImageDecodeTarget(decodeOnlyWhenVisible = false)
    val scope = rememberCoroutineScope()
    val loadController =
        remember(scope) {
            OhosCallsiteLoadController<Pair<OhosPainterDecodeKey, Long>, ImageBitmap>(scope)
        }
    val decodeConfig = OhosImageLoadConfig.snapshot()
    val cachePolicy =
        remember(cacheConfiguration.configurationGeneration, managerGeneration, decodeConfig, decodeSession) {
            OhosPainterCachePolicy<OhosPainterDecodeKey>()
        }
    val metadata =
        remember(path, controllerId, managerGeneration) {
            runCatching {
                    OhosAssetReader.withAcquiredNativeResourceManagerLease(controllerId) { lease ->
                        OhosAssetReader.checkGeneration(lease, managerGeneration)
                        val normalizedPath = OhosAssetReader.normalizeRawFilePath(path)
                        OhosEncodedImageMetadataCache.getOrLoad(lease.generation, normalizedPath) {
                                peekEncodedImageDimensionsFromRawFile(lease.manager, normalizedPath)
                            }
                            ?.let {
                                OhosComposeResourceMetadata(lease.generation, it.width, it.height)
                            }
                    }
                }
                .getOrNull()
        } ?: return null
    val intrinsicSize =
        remember(metadata, resourceDensityDpi, targetDensityDpi) {
            resolveComposeResourceIntrinsicHint(
                encodedWidth = metadata.width,
                encodedHeight = metadata.height,
                resourceDensityDpi = resourceDensityDpi,
                targetDensityDpi = targetDensityDpi,
            )
        } ?: return null
    val targetWidthPx = target.widthPx ?: intrinsicSize.width.roundToInt().takeIf { it > 0 }
    val targetHeightPx = target.heightPx ?: intrinsicSize.height.roundToInt().takeIf { it > 0 }
    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    val shouldDecode = target.shouldStartDecode(targetReady)
    val targetWidth = if (decodeConfig.targetSizeDecodeEnabled) targetWidthPx else null
    val targetHeight = if (decodeConfig.targetSizeDecodeEnabled) targetHeightPx else null
    val (decodeTargetWidthPx, decodeTargetHeightPx) =
        remember(metadata, targetWidth, targetHeight) {
            resolveComposeResourceDecodeSize(metadata.width, metadata.height, targetWidth, targetHeight)
        }
    val sourceIdentity =
        OhosPainterSourceIdentity(
            sourceKey = "compose_resource_$path",
            resourceManagerGeneration = metadata.resourceManagerGeneration,
        )
    val cacheKey =
        remember(
            sourceIdentity,
            decodeSession,
            resourceDensityDpi,
            targetDensityDpi,
            decodeTargetWidthPx,
            decodeTargetHeightPx,
            decodeConfig,
        ) {
            buildSessionAwareDecodedBitmapCacheKey(
                sourceKey =
                    "${sourceIdentity.sourceKey}_rm${sourceIdentity.resourceManagerGeneration}_" +
                        "rd${resourceDensityDpi}_td${targetDensityDpi}",
                cacheOwnerKey = decodeSession.cacheOwnerKey,
                targetWidthPx = decodeTargetWidthPx,
                targetHeightPx = decodeTargetHeightPx,
                contentScale = null,
                targetSizeDecodeEnabled = decodeConfig.targetSizeDecodeEnabled,
                directContextGeneration = decodeSession.generation,
                bucketStepPx = decodeConfig.decodeSizeBucketPx,
                decodeConfig = decodeConfig,
            )
        }
    val decodeKey =
        OhosPainterDecodeKey(
            cacheKey = cacheKey,
            source = OhosPackagedResourceSource.RawFile,
            resourceManagerGeneration = metadata.resourceManagerGeneration,
            options = decodeConfig,
            targetWidthPx = decodeTargetWidthPx,
            targetHeightPx = decodeTargetHeightPx,
        )
    // A cache trim changes write eligibility, not the resource requested by the UI.
    val request = OhosPainterRequest(sourceIdentity, decodeKey, intrinsicSize)
    val painter =
        remember(cacheKey, target) {
            OhosAutoTargetPainter(
                target,
                null,
                intrinsicSize,
                preferIntrinsicHintAfterDecode = true,
            )
        }
    val ownedPainterDisplayBitmap = remember(cacheKey) { arrayOfNulls<ImageBitmap>(1) }
    DisposableEffect(cacheKey) {
        val slot = ownedPainterDisplayBitmap
        onDispose {
            if (OhosImageLoadConfig.evictL2OnPainterDispose) {
                OhosImageCache.evict(cacheKey)
            } else {
                OhosImageCache.markDisposed(cacheKey)
            }
            releaseDecodedImageBitmapFromComposition(slot[0])
            slot[0] = null
            painter.releaseCommittedFrame()
        }
    }
    val latestRequest by rememberUpdatedState(request)
    var synchronousRequest by remember(cachePolicy) { mutableStateOf<OhosPainterRequest?>(null) }
    val cachedBitmap = if (shouldDecode) {
        getCachedOhosComposeResourceImage(cacheKey, decodeSession, skiaDirectContext)
    } else null
    SideEffect {
        // A warm frame is already ready. Apply it before drawing this composition instead of
        // postponing the cache hit to a coroutine and displaying the previous animation frame.
        if (cachedBitmap != null && !painter.isReadyFor(request)) {
            val token = painter.beginRequest(request)
            if (painter.commitIfCurrent(token, cachedBitmap)) {
                val prev = ownedPainterDisplayBitmap[0]
                if (prev !== cachedBitmap) {
                    ownedPainterDisplayBitmap[0] = cachedBitmap
                    adoptDecodedImageBitmapForComposition(cachedBitmap)
                    releaseDecodedImageBitmapFromComposition(prev)
                }
                cachePolicy.consumed(decodeKey, cacheConfiguration.epoch)
            }
        }
        val activeBitmap = painter.currentBitmap
        if (activeBitmap != null && ownedPainterDisplayBitmap[0] !== activeBitmap) {
            val prev = ownedPainterDisplayBitmap[0]
            ownedPainterDisplayBitmap[0] = activeBitmap
            adoptDecodedImageBitmapForComposition(activeBitmap)
            releaseDecodedImageBitmapFromComposition(prev)
        }
    }
    LaunchedEffect(cachePolicy) {
        cachePolicy.pressure.filterNotNull().collect { pressure ->
            val current = latestRequest
            if (
                pressure.isRelevantTo(current, OhosImageCache.snapshot().epoch) &&
                    !painter.isReadyFor(current)
            ) {
                // This observer belongs to the call site, not the cancelled resource waiter.
                synchronousRequest = current
            }
        }
    }

    LaunchedEffect(request, shouldDecode, synchronousRequest == request) {
        if (!shouldDecode || painter.isReadyFor(request)) return@LaunchedEffect
        val token = painter.beginRequest(request)
        val cacheSnapshot = OhosImageCache.snapshot()
        getCachedOhosComposeResourceImage(cacheKey, decodeSession, skiaDirectContext)?.let { cached ->
            if (painter.commitIfCurrent(token, cached)) {
                val prev = ownedPainterDisplayBitmap[0]
                if (prev !== cached) {
                    ownedPainterDisplayBitmap[0] = cached
                    adoptDecodedImageBitmapForComposition(cached)
                    releaseDecodedImageBitmapFromComposition(prev)
                }
                cachePolicy.consumed(decodeKey, cacheSnapshot.epoch)
            }
            return@LaunchedEffect
        }
        try {
            val decoded =
                if (
                    synchronousRequest == request ||
                        cachePolicy.requiresSynchronousLoadOnMiss(decodeKey, cacheSnapshot.epoch)
                ) {
                    // Equivalent scheduling to the original blocking resource fallback. Do not
                    // suspend between decoding and committing: a 100ms ticker must not starve it.
                    loadOhosComposeResourceImageSync(
                            path = path,
                            controllerId = controllerId,
                            expectedManagerGeneration = metadata.resourceManagerGeneration,
                            decodeConfig = decodeConfig,
                            cacheKey = cacheKey,
                            sourceKey = sourceIdentity.sourceKey,
                            targetWidthPx = decodeTargetWidthPx,
                            targetHeightPx = decodeTargetHeightPx,
                            contentScale = null,
                            directContext = skiaDirectContext,
                            decodeSession = decodeSession,
                        )
                        .also { bitmap ->
                            val result =
                                OhosImageCache.putIfCurrentEpoch(
                                    cacheKey,
                                    bitmap,
                                    cacheSnapshot.epoch,
                                )
                            cachePolicy.published(decodeKey, cacheSnapshot.epoch, result)
                        }
                } else {
                    val result =
                        loadController
                            .request(
                                decodeKey to cacheSnapshot.epoch,
                                onCapacityEviction = { (key, epoch) ->
                                    cachePolicy.onQueueCapacityEviction(key, epoch)
                                },
                            ) {
                                val bitmap =
                                    loadOhosComposeResourceImage(
                                        path = path,
                                        controllerId = controllerId,
                                        expectedManagerGeneration = metadata.resourceManagerGeneration,
                                        decodeConfig = decodeConfig,
                                        cacheKey = cacheKey,
                                        sourceKey = sourceIdentity.sourceKey,
                                        targetWidthPx = decodeTargetWidthPx,
                                        targetHeightPx = decodeTargetHeightPx,
                                        contentScale = null,
                                        directContext = skiaDirectContext,
                                        decodeSession = decodeSession,
                                        cacheEpoch = cacheSnapshot.epoch,
                                    )
                                currentCoroutineContext().ensureActive()
                                val putResult =
                                    OhosImageCache.putIfCurrentEpoch(
                                        cacheKey,
                                        bitmap,
                                        cacheSnapshot.epoch,
                                    )
                                cachePolicy.published(decodeKey, cacheSnapshot.epoch, putResult)
                                bitmap
                            }
                            .await()
                    when (result) {
                        is OhosCallsiteLoadResult.Success -> result.value
                        is OhosCallsiteLoadResult.Failure -> throw result.error
                    }
                }
            if (painter.commitIfCurrent(token, decoded)) {
                val prev = ownedPainterDisplayBitmap[0]
                if (prev !== decoded) {
                    ownedPainterDisplayBitmap[0] = decoded
                    adoptDecodedImageBitmapForComposition(decoded)
                    releaseDecodedImageBitmapFromComposition(prev)
                }
                cachePolicy.consumed(decodeKey, cacheSnapshot.epoch)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            OhosImageDecodeTrace.decodeFail(
                sourceIdentity.sourceKey,
                error.message ?: error::class.simpleName.orEmpty(),
            )
            kLog.e(
                "OhosPainterResource:",
                "decode failed source=${sourceIdentity.sourceKey} reason=${error.message}",
            )
            painter.failIfCurrent(token, error)
        }
    }
    return painter
}
