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
import androidx.compose.ui.platform.Context
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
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
                    if (entry.users == 0 && flights[key] === entry) flights.remove(key)
                }
            }
        }
    }
}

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

private const val RAW_FILE_RESOURCE_DECODE_PARALLELISM = 6
private const val MEDIA_RESOURCE_DECODE_PARALLELISM = 4
private const val COMPOSE_RESOURCE_MAX_CALLSITE_JOBS = 16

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

private val OhosPainterDecodeFlightRegistry =
    OhosDecodeFlightRegistry<Pair<OhosPainterDecodeKey, Long>, ImageBitmap>()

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

    val context = LocalContext.current
    val managerGeneration = OhosAssetReader.generationForComposition()
    val target = rememberOhosImageDecodeTarget(decodeOnlyWhenVisible = false)
    val scope = rememberCoroutineScope()
    val loadController =
        remember(scope) {
            OhosCallsiteLoadController<Pair<OhosPainterDecodeKey, Long>, ImageBitmap>(scope)
        }
    val decodeConfig = OhosImageLoadConfig.snapshot()
    val cachePolicy =
        remember(cacheConfiguration.configurationGeneration, managerGeneration, decodeConfig) {
            OhosPainterCachePolicy<OhosPainterDecodeKey>()
        }
    val metadata =
        remember(path, managerGeneration) {
            runCatching {
                    OhosAssetReader.withAcquiredNativeResourceManagerLease { lease ->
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
    val targetWidthPx = target.widthPx
    val targetHeightPx = target.heightPx
    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    val shouldDecode = target.shouldStartDecode(targetReady)
    val decodeTargetWidthPx = if (decodeConfig.targetSizeDecodeEnabled) targetWidthPx else null
    val decodeTargetHeightPx = if (decodeConfig.targetSizeDecodeEnabled) targetHeightPx else null
    val sourceIdentity =
        OhosPainterSourceIdentity(
            sourceKey = "compose_resource_$path",
            resourceManagerGeneration = metadata.resourceManagerGeneration,
        )
    val cacheKey =
        remember(
            sourceIdentity,
            resourceDensityDpi,
            targetDensityDpi,
            decodeTargetWidthPx,
            decodeTargetHeightPx,
            decodeConfig,
        ) {
            buildDecodedBitmapCacheKey(
                sourceKey =
                    "${sourceIdentity.sourceKey}_rm${sourceIdentity.resourceManagerGeneration}_" +
                        "rd${resourceDensityDpi}_td${targetDensityDpi}",
                targetWidthPx = decodeTargetWidthPx,
                targetHeightPx = decodeTargetHeightPx,
                contentScale = null,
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
        remember(target) {
            OhosAutoTargetPainter(
                target,
                null,
                intrinsicSize,
                preferIntrinsicHintAfterDecode = true,
            )
        }
    val latestRequest by rememberUpdatedState(request)
    var synchronousRequest by remember(cachePolicy) { mutableStateOf<OhosPainterRequest?>(null) }
    val cachedBitmap = if (shouldDecode) OhosImageCache.get(cacheKey) else null
    SideEffect {
        // A warm frame is already ready. Apply it before drawing this composition instead of
        // postponing the cache hit to a coroutine and displaying the previous animation frame.
        if (cachedBitmap != null && !painter.isReadyFor(request)) {
            painter.commitIfCurrent(painter.beginRequest(request), cachedBitmap)
            cachePolicy.consumed(decodeKey, cacheConfiguration.epoch)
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
        OhosImageCache.get(cacheKey)?.let { cached ->
            painter.commitIfCurrent(token, cached)
            cachePolicy.consumed(decodeKey, cacheSnapshot.epoch)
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
                    loadImageFromResource(
                            context = context,
                            path = path,
                            skiaDirectContext = null,
                            targetWidthPx = decodeTargetWidthPx,
                            targetHeightPx = decodeTargetHeightPx,
                            contentScale = null,
                            decodeConfig = decodeConfig,
                            expectedManagerGeneration = metadata.resourceManagerGeneration,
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
                                    OhosPainterDecodeFlightRegistry.decodeOnce(
                                        decodeKey to cacheSnapshot.epoch
                                    ) {
                                        OhosPackagedResourceDecodeLimiter.withPermit(
                                            OhosPackagedResourceSource.RawFile
                                        ) {
                                            decodeRawFile(
                                                context = context,
                                                path = path,
                                                targetWidthPx = decodeTargetWidthPx,
                                                targetHeightPx = decodeTargetHeightPx,
                                                contentScale = null,
                                                decodeConfig = decodeConfig,
                                                expectedManagerGeneration =
                                                    metadata.resourceManagerGeneration,
                                            )
                                        }
                                    }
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

@Composable
internal fun rememberOhosResourcePainterBundle(
    sourceKey: String,
    rawFilePath: String? = null,
    mediaResId: Int? = null,
    explicitTargetWidthPx: Int? = null,
    explicitTargetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    decodeOnlyWhenVisible: Boolean,
): OhosPainterResource {
    require((rawFilePath != null) xor (mediaResId != null))
    val context = LocalContext.current
    val target = rememberOhosImageDecodeTarget(decodeOnlyWhenVisible)
    val targetWidthPx = explicitTargetWidthPx ?: target.widthPx
    val targetHeightPx = explicitTargetHeightPx ?: target.heightPx
    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    val shouldDecode = target.shouldStartDecode(targetReady)
    val decodeConfig = OhosImageLoadConfig.snapshot()
    val decodeTargetWidthPx = if (decodeConfig.targetSizeDecodeEnabled) targetWidthPx else null
    val decodeTargetHeightPx = if (decodeConfig.targetSizeDecodeEnabled) targetHeightPx else null
    val managerGeneration = OhosAssetReader.generationForComposition()
    val cacheKey =
        remember(
            sourceKey,
            decodeTargetWidthPx,
            decodeTargetHeightPx,
            contentScale,
            decodeConfig,
            managerGeneration,
        ) {
            buildDecodedBitmapCacheKey(
                sourceKey = "${sourceKey}_rm$managerGeneration",
                targetWidthPx = decodeTargetWidthPx,
                targetHeightPx = decodeTargetHeightPx,
                contentScale = contentScale,
                bucketStepPx = decodeConfig.decodeSizeBucketPx,
                decodeConfig = decodeConfig,
            )
        }
    var imageBitmap by remember(sourceKey) { mutableStateOf<ImageBitmap?>(null) }
    var isLoading by remember(sourceKey) { mutableStateOf(false) }

    LaunchedEffect(
        sourceKey,
        decodeTargetWidthPx,
        decodeTargetHeightPx,
        contentScale,
        shouldDecode,
        decodeConfig,
        managerGeneration,
    ) {
        if (!shouldDecode) return@LaunchedEffect
        val cacheSnapshot = OhosImageCache.snapshot()
        if (cacheSnapshot.isEnabled) {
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
            val decodeKey =
                OhosPainterDecodeKey(
                    cacheKey = cacheKey,
                    source = source,
                    resourceManagerGeneration = managerGeneration,
                    options = decodeConfig,
                    targetWidthPx = decodeTargetWidthPx,
                    targetHeightPx = decodeTargetHeightPx,
                )
            val decoded =
                OhosPainterDecodeFlightRegistry.decodeOnce(decodeKey to cacheSnapshot.epoch) {
                    (if (cacheSnapshot.isEnabled) OhosImageCache.get(cacheKey) else null)
                        ?: OhosPackagedResourceDecodeLimiter.withPermit(source) {
                            decodePackagedResource(
                                    context = context,
                                    sourceKey = sourceKey,
                                    rawFilePath = rawFilePath,
                                    mediaResId = mediaResId,
                                    targetWidthPx = decodeTargetWidthPx,
                                    targetHeightPx = decodeTargetHeightPx,
                                    contentScale = contentScale,
                                    decodeConfig = decodeConfig,
                                    expectedManagerGeneration = managerGeneration,
                                )
                                .also { bitmap ->
                                    if (cacheSnapshot.isEnabled) {
                                        OhosImageCache.putIfCurrentEpoch(
                                            key = cacheKey,
                                            bitmap = bitmap,
                                            expectedEpoch = cacheSnapshot.epoch,
                                        )
                                    }
                                }
                        }
                }
            imageBitmap = decoded
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            OhosImageDecodeTrace.decodeFail(
                sourceKey,
                error.message ?: error::class.simpleName.orEmpty())
            kLog.e("OhosPainterResource:",
                "decode failed source=$sourceKey reason=${error.message}",
            )
        } finally {
            isLoading = false
        }
    }

    val painter =
        remember(target, imageBitmap) {
            OhosAutoTargetPainter(decodeTarget = target, bitmap = imageBitmap)
        }
    val modifier =
        remember(painter, decodeOnlyWhenVisible) {
            buildOhosAutoDecodeModifier(painter, decodeOnlyWhenVisible)
        }
    return OhosPainterResource(painter = painter, modifier = modifier, isLoading = isLoading)
}

private suspend fun decodeRawFile(
    context: Context,
    path: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    decodeConfig: OhosImageDecodeConfigSnapshot,
    expectedManagerGeneration: Long? = null,
): ImageBitmap =
    if (decodeConfig.decodeOnBackgroundThread) {
        withContext(Dispatchers.Default) {
            loadImageFromResource(
                context = context,
                path = path,
                skiaDirectContext = null,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                decodeConfig = decodeConfig,
                expectedManagerGeneration = expectedManagerGeneration,
            )
        }
    } else {
        loadImageFromResource(
            context = context,
            path = path,
            skiaDirectContext = null,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            decodeConfig = decodeConfig,
            expectedManagerGeneration = expectedManagerGeneration,
        )
    }

private suspend fun decodePackagedResource(
    context: Context,
    sourceKey: String,
    rawFilePath: String?,
    mediaResId: Int?,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    decodeConfig: OhosImageDecodeConfigSnapshot,
    expectedManagerGeneration: Long,
): ImageBitmap {
    if (rawFilePath != null) {
        return decodeRawFile(
            context = context,
            path = rawFilePath,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            decodeConfig = decodeConfig,
            expectedManagerGeneration = expectedManagerGeneration,
        )
    }
    val id = checkNotNull(mediaResId)
    val dmaResult =
        if (decodeConfig.decodeOnBackgroundThread) {
            withContext(Dispatchers.Default) {
                tryLoadOhosMediaResourceWithDma(
                    resId = id,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = contentScale,
                    decodeConfig = decodeConfig,
                    expectedManagerGeneration = expectedManagerGeneration,
                )
            }
        } else {
            tryLoadOhosMediaResourceWithDma(
                resId = id,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                decodeConfig = decodeConfig,
                expectedManagerGeneration = expectedManagerGeneration,
            )
        }
    if (dmaResult != null) {
        OhosImageDecodeTrace.decodeSuccess(
            sourceKey,
            dmaResult.width,
            dmaResult.height,
            usedDma = true,
        )
        return dmaResult
    }
    return loadImageFromResource(
        context = context,
        resId = id,
        skiaDirectContext = null,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        allowNativeDma = false,
        decodeConfig = decodeConfig,
    )
}
