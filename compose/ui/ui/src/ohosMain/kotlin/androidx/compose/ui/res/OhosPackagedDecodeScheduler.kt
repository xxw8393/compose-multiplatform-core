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

package androidx.compose.ui.res

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.KLogLevel
import androidx.compose.ui.graphics.OhosResourceImageDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageSource
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.toComposeImageBitmapNoCopy
import androidx.compose.ui.graphics.toSkiaRequest
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.OhosImageDecodeSessionKey
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlinx.cinterop.COpaquePointer
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.OhosImageDecodeRequest
import org.jetbrains.skia.OhosImageDecoder
import kotlin.coroutines.EmptyCoroutineContext

/**
 * The N-API owner thread owns both queues and the cache. A submitted job keeps its read
 * permit and capacity until completion, even if all of its callers have cancelled.
 */
internal object OhosPackagedDecodeScheduler {
    private val rawFiles = Lane(limit = 6)
    private val media = Lane(limit = 4)
    private val byKey = mutableMapOf<String, InFlight>()
    private var draining = false

    @Suppress("LongParameterList")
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
        val env = if (JsEnv.isOnNapiOwnerThread()) JsEnv.getEnv() else null
        if (env == null) return null
        val lane = if (mediaResId == null) rawFiles else media
        return suspendCancellableCoroutine { continuation ->
            val pending =
                Pending(
                    continuation,
                    env,
                    controllerId,
                    sourceKey,
                    cacheKey,
                    rawFilePath,
                    mediaResId,
                    request,
                    expectedGeneration,
                    decodeSession,
                    directContext,
                )
            lane.queue.addLast(pending)
            continuation.invokeOnCancellation {
                MainDispatcherFactory.getDispatcher().dispatch(
                    EmptyCoroutineContext,
                    Runnable {
                        lane.queue.remove(pending)
                        cacheKey?.let { byKey[it]?.followers?.remove(pending) }
                    },
                )
            }
            drain()
        }
    }

    private fun drain() {
        if (draining) return
        draining = true
        try {
            // Resuming a cache hit or a rejected request may enqueue work in either lane.
            while (rawFiles.hasCapacity() || media.hasCapacity()) {
                if (rawFiles.hasCapacity()) submit(rawFiles)
                if (media.hasCapacity()) submit(media)
            }
        } finally {
            draining = false
        }
    }

    private fun submit(lane: Lane) {
        val pending = lane.queue.removeFirst()
        if (!pending.continuation.isActive) return
        if (pending.env != JsEnv.getEnv()) {
            pending.resume(Result.success(null))
            return
        }
        val key = pending.cacheKey
        if (key != null) {
            byKey[key]?.let { flight ->
                flight.addFollower(pending)
                return
            }
            maybeGetCachedNoCopyImageBitmap(
                key,
                pending.decodeSession,
                pending.directContext,
                sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
            )?.let {
                pending.resume(Result.success(it))
                return
            }
        }
        val permit =
            try {
                OhosAssetReader.acquireReadPermit(pending.controllerId, pending.expectedGeneration)
            } catch (error: IllegalStateException) {
                pending.resume(Result.failure(error))
                return
            }
        val flight = InFlight(lane, pending, permit)
        val submission =
            runCatching {
                pending.continuation.isActive &&
                    OhosImageDecoder.decodeResourceAsync(pending.env, pending.requestFor(permit), flight)
            }
        if (submission.getOrNull() == true) {
            lane.inUse++
            if (key != null) byKey[key] = flight
        } else {
            permit.finish()
            pending.resume(submission.exceptionOrNull()?.let { pending.failure(it) } ?: Result.success(null))
        }
    }

    private class Lane(
        private val limit: Int,
    ) {
        val queue = ArrayDeque<Pending>()
        var inUse = 0

        fun hasCapacity(): Boolean = inUse < limit && queue.isNotEmpty()
    }

    private class InFlight(
        private val lane: Lane,
        private val leader: Pending,
        private val permit: OhosAssetReader.ReadPermit,
    ) : (Result<Image?>) -> Unit {
        var followers: MutableList<Pending>? = null
            private set

        fun addFollower(pending: Pending) {
            val list = followers ?: mutableListOf<Pending>().also { followers = it }
            list.add(pending)
        }

        override fun invoke(result: Result<Image?>) {
            // A rejected continuation must not prevent releasing the read permit or filling
            // the next slot. Kotlin exceptions must not escape into the N-API event loop.
            runCatching { deliver(result) }.onFailure(::logFailure)
            lane.inUse--
            runCatching { permit.finish() }.onFailure(::logFailure)
            runCatching { drain() }.onFailure(::logFailure)
        }

        private fun deliver(result: Result<Image?>) {
            // Detach before resuming callers, which can immediately request the same key again.
            leader.cacheKey?.let { byKey.remove(it) }
            val published = result.mapCatching { publish(it) }
            val outcome = published.exceptionOrNull()?.let { leader.failure(it) } ?: published
            var delivered = leader.resume(outcome)
            followers?.forEach { delivered = it.resume(outcome) || delivered }
            val bitmap = outcome.getOrNull() ?: return
            if (!delivered && leader.cacheKey?.let { OhosImageCache.get(it) } !== bitmap) {
                result.getOrNull()?.close()
            }
        }

        private fun publish(image: Image?): ImageBitmap? {
            if (image == null) return null
            if (leader.env != JsEnv.getEnv() ||
                (!leader.continuation.isActive && followers?.any { it.continuation.isActive } != true)
            ) {
                image.close()
                return null
            }
            return runCatching {
                val bitmap = image.toComposeImageBitmapNoCopy()
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                    kLog.d(
                        "ImageDecode:, path=resource_handle source=${leader.sourceKey} " +
                            "decoded=${bitmap.width}x${bitmap.height}",
                    )
                }
                cacheAndReturn(
                    leader.cacheKey,
                    bitmap,
                    leader.decodeSession,
                    leader.directContext,
                    sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
                )
            }.onFailure { image.close() }.getOrThrow()
        }
    }

    private class Pending(
        val continuation: CancellableContinuation<ImageBitmap?>,
        val env: COpaquePointer,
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
        fun requestFor(permit: OhosAssetReader.ReadPermit): OhosImageDecodeRequest {
            val source =
                if (mediaResId != null) {
                    OhosResourceImageSource.MediaResource(permit.nativeMgr, mediaResId)
                } else {
                    OhosResourceImageSource.RawFile(
                        permit.nativeMgr,
                        OhosAssetReader.normalizeRawFilePath(rawFilePath.orEmpty()),
                    )
                }
            return source.toSkiaRequest(request)
        }

        fun failure(error: Throwable): Result<ImageBitmap?> {
            logFailure(error)
            return if (error is Exception) Result.success(null) else Result.failure(error)
        }

        fun resume(result: Result<ImageBitmap?>): Boolean {
            if (!continuation.isActive) return false
            return runCatching {
                if (cacheKey == null && result.isSuccess) {
                    // No cache or followers can own this image if resumption loses to cancellation.
                    continuation.resume(result.getOrNull()) { _, image, _ ->
                        image?.asSkiaImageOrNull()?.close()
                    }
                } else {
                    continuation.resumeWith(result)
                }
                true
            }.onFailure(::logFailure).getOrDefault(false)
        }
    }

    private fun logFailure(error: Throwable) {
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
            kLog.e("Packaged image decode failed: ${error.message}")
        }
    }
}
