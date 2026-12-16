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

@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.ExperimentalSkikoApi::class,
)
@file:Suppress(
    "LongParameterList",
    "LongMethod",
    "CyclomaticComplexMethod",
    "TooManyFunctions",
    "TooGenericExceptionCaught",
    "ReturnCount",
)

package androidx.compose.ui.res

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.KLogLevel
import androidx.compose.ui.graphics.OhosResourceImageDecodeRequest
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.toComposeImageBitmapNoCopy
import androidx.compose.ui.napi.OhosFfrtUiBridge
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.OhosImageDecodeSessionKey
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.staticCFunction
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.OhosFfrtUi
import org.jetbrains.skia.adopt
import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext

private const val RAW_FILE_LIMIT = 6
private const val MEDIA_LIMIT = 4
private const val SLOT_COUNT = RAW_FILE_LIMIT + MEDIA_LIMIT
private const val KIND_RAW_FILE = 0
private const val KIND_MEDIA = 1

private enum class PackagedSource {
    RawFile,
    Media,
}

/**
 * Queues, permits, and the in-flight table are read and written on
 * [androidx.compose.ui.platform.OhosUiDispatcher] only. The ffrt task body stays in C.
 */
internal object OhosPackagedDecodeScheduler {
    private val rawQueue = ArrayDeque<Pending>()
    private val mediaQueue = ArrayDeque<Pending>()
    private val byKey = HashMap<String, InFlight>()
    private val bySlot = arrayOfNulls<InFlight>(SLOT_COUNT)
    private val done = ArrayDeque<COpaquePointer>()
    private var rawInUse = 0
    private var mediaInUse = 0
    private var draining = false

    internal suspend fun decode(
        controllerId: String,
        sourceKey: String,
        cacheKey: String?,
        rawFilePath: String?,
        mediaResId: Int?,
        request: OhosResourceImageDecodeRequest,
        expectedGeneration: Long?,
        decodeSession: OhosImageDecodeSessionKey,
        directContext: DirectContext?,
    ): ImageBitmap? {
        maybeGetCachedNoCopyImageBitmap(
            cacheKey = cacheKey,
            decodeSession = decodeSession,
            directContext = directContext,
            sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
        )?.let { return it }
        val source = if (mediaResId != null) PackagedSource.Media else PackagedSource.RawFile
        val path =
            if (source == PackagedSource.RawFile) {
                OhosAssetReader.normalizeRawFilePath(rawFilePath.orEmpty())
            } else {
                null
            }
        val mediaId = mediaResId ?: 0
        if (!canSubmit(source, path, mediaId, request)) return null
        return suspendCancellableCoroutine { continuation ->
            val pending =
                Pending(
                    continuation = continuation,
                    source = source,
                    controllerId = controllerId,
                    sourceKey = sourceKey,
                    cacheKey = cacheKey,
                    path = path,
                    mediaId = mediaId,
                    request = request,
                    expectedGeneration = expectedGeneration,
                    decodeSession = decodeSession,
                    directContext = directContext,
                )
            continuation.invokeOnCancellation {
                pending.cancelled = true
                MainDispatcherFactory.getDispatcher().dispatch(
                    EmptyCoroutineContext,
                    Runnable { onCancel(pending) },
                )
            }
            if (pending.cancelled) return@suspendCancellableCoroutine
            queue(source).addLast(pending)
            drain()
        }
    }

    internal fun onNativeDone(job: COpaquePointer) {
        done.addLast(job)
        drain()
    }

    private fun drain() {
        if (draining) return
        draining = true
        try {
            // A completion queued by an inlined submit is finished before the next submit.
            do {
                OhosFfrtUi.dispatchOrphans()
                while (done.isNotEmpty()) {
                    finish(done.removeFirst())
                }
                submitLane(PackagedSource.RawFile)
                submitLane(PackagedSource.Media)
            } while (done.isNotEmpty())
        } finally {
            draining = false
        }
    }

    private fun submitLane(source: PackagedSource) {
        val lane = queue(source)
        val limit = if (source == PackagedSource.RawFile) RAW_FILE_LIMIT else MEDIA_LIMIT
        while (inUse(source) < limit && lane.isNotEmpty()) {
            val pending = lane.removeFirst()
            if (pending.cancelled || pending.delivered) continue
            if (!trySubmit(pending)) {
                lane.addFirst(pending)
                return
            }
        }
    }

    private fun trySubmit(pending: Pending): Boolean {
        if (pending.cancelled || pending.delivered) return true
        val key = pending.cacheKey
        if (key != null) {
            val existing = byKey[key]
            if (existing != null) {
                pending.next = existing.followers
                existing.followers = pending
                return true
            }
        }
        cached(pending)?.let { bitmap ->
            resumePending(pending, Result.success(bitmap))
            return true
        }
        if (!OhosFfrtUiBridge.ensureBound()) {
            resumePending(pending, Result.success(null))
            return true
        }
        val slot = allocSlot()
        if (slot < 0) return false
        val permit =
            try {
                OhosAssetReader.acquireReadPermit(pending.controllerId, pending.expectedGeneration)
            } catch (error: IllegalStateException) {
                resumePending(pending, Result.failure(error))
                return true
            }
        if (pending.cancelled) {
            permit.finish()
            return true
        }
        val payload =
            try {
                createPayload(pending, slot, permit)
            } catch (error: Throwable) {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                    kLog.e("OhosPackagedDecodeScheduler: payload failed: ${error.message}")
                }
                permit.finish()
                resumePending(pending, Result.success(null))
                return true
            }
        val submitted =
            try {
                payload != null &&
                    OhosFfrtUi.submit(
                        work = OhosFfrtUi.packagedWork(),
                        deliver = packagedDeliver,
                        releaseResult = OhosFfrtUi.packagedRelease(),
                        payload = payload,
                    )
            } catch (error: Throwable) {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                    kLog.e("OhosPackagedDecodeScheduler: submit failed: ${error.message}")
                }
                OhosFfrtUi.freePackagedPayload(payload)
                permit.finish()
                resumePending(pending, Result.success(null))
                return true
            }
        if (!submitted) {
            OhosFfrtUi.freePackagedPayload(payload)
            permit.finish()
            resumePending(pending, Result.success(null))
            return true
        }
        val flight = InFlight(leader = pending, permit = permit, slot = slot)
        bySlot[slot] = flight
        if (key != null) byKey[key] = flight
        if (pending.source == PackagedSource.RawFile) rawInUse += 1 else mediaInUse += 1
        return true
    }

    private fun finish(job: COpaquePointer) {
        val payload = OhosFfrtUi.payloadOf(job)
        val result = OhosFfrtUi.resultOf(job)
        val slot = if (payload != null) OhosFfrtUi.packagedSlot(payload) else -1
        val flight = if (slot in bySlot.indices) bySlot[slot] else null
        OhosFfrtUi.free(job)
        OhosFfrtUi.freePackagedPayload(payload)
        if (flight == null) {
            closeAbandoned(result)
            return
        }
        try {
            publish(flight, result)
        } finally {
            releaseFlight(flight)
        }
    }

    private fun publish(
        flight: InFlight,
        result: COpaquePointer?,
    ) {
        var bitmap: ImageBitmap? = null
        var fatal: Throwable? = null
        var image: Image? = null
        try {
            if (result != null) {
                image = Image.adopt(result.rawValue)
                val wrapped = image.toComposeImageBitmapNoCopy()
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                    kLog.d(
                        "ImageDecode:, path=resource_handle source=${flight.leader.sourceKey} " +
                            "decoded=${wrapped.width}x${wrapped.height}",
                    )
                }
                bitmap =
                    cacheAndReturn(
                        flight.leader.cacheKey,
                        wrapped,
                        flight.leader.decodeSession,
                        flight.leader.directContext,
                        sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
                    )
            }
        } catch (error: Exception) {
            closeImage(image)
            bitmap = null
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                kLog.e("Resource image decode failed for ${flight.leader.sourceKey}: ${error.message}")
            }
        } catch (error: Throwable) {
            closeImage(image)
            bitmap = null
            fatal = error
        }
        var handed = deliver(flight.leader, bitmap, fatal)
        var follower = flight.followers
        flight.followers = null
        while (follower != null) {
            val next = follower.next
            follower.next = null
            handed = deliver(follower, bitmap, fatal) || handed
            follower = next
            if (follower == null && flight.followers != null) {
                follower = flight.followers
                flight.followers = null
            }
        }
        if (!handed) releaseUnowned(flight.leader.cacheKey, bitmap)
    }

    private fun deliver(
        pending: Pending,
        bitmap: ImageBitmap?,
        fatal: Throwable?,
    ): Boolean {
        if (pending.cancelled || pending.delivered || !pending.continuation.isActive) return false
        pending.delivered = true
        return try {
            if (fatal != null) {
                pending.continuation.resumeWith(Result.failure(fatal))
                false
            } else {
                pending.continuation.resumeWith(Result.success(bitmap))
                bitmap != null
            }
        } catch (error: Throwable) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                kLog.e("OhosPackagedDecodeScheduler: resume failed: ${error.message}")
            }
            false
        }
    }

    private fun releaseUnowned(
        cacheKey: String?,
        bitmap: ImageBitmap?,
    ) {
        if (bitmap == null) return
        if (cacheKey != null && OhosImageCache.get(cacheKey) === bitmap) return
        closeImage(bitmap.asSkiaImageOrNull())
    }

    private fun releaseFlight(flight: InFlight) {
        if (bySlot[flight.slot] === flight) bySlot[flight.slot] = null
        val key = flight.leader.cacheKey
        if (key != null && byKey[key] === flight) byKey.remove(key)
        if (flight.leader.source == PackagedSource.RawFile) {
            rawInUse -= 1
        } else {
            mediaInUse -= 1
        }
        flight.permit.finish()
    }

    private fun onCancel(pending: Pending) {
        if (pending.delivered) return
        queue(pending.source).remove(pending)
        for (index in bySlot.indices) {
            val flight = bySlot[index] ?: continue
            if (flight.leader === pending) {
                pending.cancelled = true
                return
            }
            flight.followers = unlink(flight.followers, pending)
        }
    }

    private fun cached(pending: Pending): ImageBitmap? =
        maybeGetCachedNoCopyImageBitmap(
            cacheKey = pending.cacheKey,
            decodeSession = pending.decodeSession,
            directContext = pending.directContext,
            sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
        )

    private fun queue(source: PackagedSource): ArrayDeque<Pending> =
        when (source) {
            PackagedSource.RawFile -> rawQueue
            PackagedSource.Media -> mediaQueue
        }

    private fun inUse(source: PackagedSource): Int =
        when (source) {
            PackagedSource.RawFile -> rawInUse
            PackagedSource.Media -> mediaInUse
        }

    private fun allocSlot(): Int {
        for (index in bySlot.indices) {
            if (bySlot[index] == null) return index
        }
        return -1
    }

    private fun resumePending(
        pending: Pending,
        result: Result<ImageBitmap?>,
    ) {
        if (pending.cancelled || pending.delivered || !pending.continuation.isActive) return
        pending.delivered = true
        try {
            pending.continuation.resumeWith(result)
        } catch (error: Throwable) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                kLog.e("OhosPackagedDecodeScheduler: resume failed: ${error.message}")
            }
        }
    }
}

private class Pending(
    val continuation: CancellableContinuation<ImageBitmap?>,
    val source: PackagedSource,
    val controllerId: String,
    val sourceKey: String,
    val cacheKey: String?,
    val path: String?,
    val mediaId: Int,
    val request: OhosResourceImageDecodeRequest,
    val expectedGeneration: Long?,
    val decodeSession: OhosImageDecodeSessionKey,
    val directContext: DirectContext?,
) {
    @Volatile
    var cancelled: Boolean = false
    var delivered: Boolean = false
    var next: Pending? = null
}

private class InFlight(
    val leader: Pending,
    val permit: OhosAssetReader.ReadPermit,
    val slot: Int,
) {
    var followers: Pending? = null
}

private fun canSubmit(
    source: PackagedSource,
    path: String?,
    mediaId: Int,
    request: OhosResourceImageDecodeRequest,
): Boolean {
    val targetW = request.targetWidthPx
    val targetH = request.targetHeightPx
    val targetOk =
        (targetW == null && targetH == null) ||
            (targetW != null && targetH != null && targetW > 0 && targetH > 0)
    if (!targetOk) return false
    return if (source == PackagedSource.Media) mediaId > 0 else !path.isNullOrEmpty()
}

private fun createPayload(
    pending: Pending,
    slot: Int,
    permit: OhosAssetReader.ReadPermit,
): COpaquePointer? {
    val kind = if (pending.source == PackagedSource.RawFile) KIND_RAW_FILE else KIND_MEDIA
    return OhosFfrtUi.createPackagedPayload(
        slot = slot,
        kind = kind,
        manager = permit.nativeMgr,
        path = pending.path,
        mediaId = pending.mediaId,
        targetW = pending.request.targetWidthPx ?: 0,
        targetH = pending.request.targetHeightPx ?: 0,
        scale = pending.request.contentScaleMode.nativeValue,
        bucket = pending.request.decodeSizeBucketPx,
    )
}

private fun closeAbandoned(result: COpaquePointer?) {
    if (result == null) return
    closeImage(runCatching { Image.adopt(result.rawValue) }.getOrNull())
}

private fun closeImage(image: Image?) {
    if (image == null || image.isClosed) return
    runCatching { image.close() }
}

private fun unlink(
    head: Pending?,
    target: Pending,
): Pending? {
    var previous: Pending? = null
    var current = head
    while (current != null) {
        val next = current.next
        if (current === target) {
            current.next = null
            if (previous == null) return next
            previous.next = next
            return head
        }
        previous = current
        current = next
    }
    return head
}

private val packagedDeliver =
    staticCFunction<COpaquePointer?, Unit> { job ->
        if (job != null) {
            try {
                OhosPackagedDecodeScheduler.onNativeDone(job)
            } catch (error: Throwable) {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                    kLog.e("OhosPackagedDecodeScheduler: native completion failed: ${error.message}")
                }
            }
        }
    }
