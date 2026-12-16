/*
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

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.KLogLevel
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import org.jetbrains.skia.DirectContext

/**
 * Off-draw-thread reload for stale [OhosSessionBoundImageBitmap] after Skia `@gen` / EGL drift.
 * Draw path must never call [OhosImageReloadContext.reload] synchronously.
 */
internal object OhosSessionBoundImageReloadScheduler {
    private const val MAX_RELOADS_PER_FLUSH: Int = 4

    /**
     * Cooldown before a reload that already failed for the current session `@gen` may be retried.
     * Without it a single transient failure (GPU busy, buffer refused, EGL not ready yet) blanked
     * that node until the next `@gen` bump — and hide no longer bumps, so it stayed blank for
     * good. Scope is one retry per cooldown, driven by draw (no busy loop).
     */
    private const val RELOAD_ABANDONED_RETRY_COOLDOWN_MS: Long = 1000L

    private val lock = platformLockObject()
    private val pending = LinkedHashSet<OhosSessionBoundImageBitmap>()
    /**
     * Session `@gen` at which async reload was attempted and failed, bucketed by controllerId.
     * No further reload for that wrapper until [OhosSkiaDirectContextRegistry] generation bumps.
     */
    private val reloadAbandonedAtSessionGen =
        mutableMapOf<String, MutableMap<OhosSessionBoundImageBitmap, Int>>()
    /** Wall-clock mark of the abandonment above, used to allow a cooled-down retry. */
    private val reloadAbandonedAtMark = mutableMapOf<OhosSessionBoundImageBitmap, TimeMark>()
    /** Session `@gen` in which a bitmap already consumed its single retry (see `schedule`). */
    private val reloadRetryGrantedAtSessionGen =
        mutableMapOf<OhosSessionBoundImageBitmap, Int>()
    /** One-time CPU soft-decode fallback per wrapper per session `@gen` after [reloadAbandonedAtSessionGen]. */
    private val reloadAbandonedCpuFallbackAttempted =
        mutableMapOf<String, MutableMap<OhosSessionBoundImageBitmap, Int>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var flushJob: Job? = null

    /** Called from [androidx.compose.ui.platform.SelfRenderBackendHooks.disposeControllerSession]. */
    fun removeController(controllerId: String) {
        val id = controllerId.takeIf { it.isNotBlank() } ?: return
        synchronized(lock) {
            pending.removeAll { it.controllerIdForReload() == id }
            reloadAbandonedAtSessionGen.remove(id)?.keys?.forEach {
                reloadAbandonedAtMark.remove(it)
                reloadRetryGrantedAtSessionGen.remove(it)
            }
            reloadAbandonedCpuFallbackAttempted.remove(id)
        }
    }

    fun schedule(bitmap: OhosSessionBoundImageBitmap) {
        if (bitmap.isReleasedFromComposition()) return
        if (bitmap.isBindingValid()) {
            synchronized(lock) {
                clearReloadAbandonedLocked(bitmap)
                clearCpuFallbackAttemptedLocked(bitmap)
            }
            return
        }
        val controllerId = bitmap.controllerIdForReload()?.takeIf { it.isNotBlank() } ?: return
        val session = OhosSkiaDirectContextRegistry.peekSession(controllerId) ?: return
        val sessionGen = session.currentGeneration()
        synchronized(lock) {
            evictStaleAbandonedForControllerLocked(controllerId, sessionGen)
            evictStaleCpuFallbackForControllerLocked(controllerId, sessionGen)
            val bucket = reloadAbandonedAtSessionGen[controllerId]
            if (bucket != null && bucket[bitmap] == sessionGen) {
                // Exactly one retry per session @gen: a second failure means the bitmap very
                // likely cannot be restored at this generation, so keep it abandoned instead of
                // retrying forever on every frame.
                if (reloadRetryGrantedAtSessionGen[bitmap] == sessionGen) return
                val abandonedAt = reloadAbandonedAtMark[bitmap]
                val cooling = abandonedAt != null &&
                    abandonedAt.elapsedNow() < RELOAD_ABANDONED_RETRY_COOLDOWN_MS.milliseconds
                if (cooling) return
                bucket.remove(bitmap)
                if (bucket.isEmpty()) reloadAbandonedAtSessionGen.remove(controllerId)
                reloadAbandonedCpuFallbackAttempted[controllerId]?.remove(bitmap)
                reloadAbandonedAtMark.remove(bitmap)
                reloadRetryGrantedAtSessionGen[bitmap] = sessionGen
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                    kLog.d(
                        "ImageDecode:",
                        "sessionBoundReloadRetry controllerId=$controllerId " +
                            "source=${bitmap.sourceKeyForLog()} sessionGen=$sessionGen (one-shot)",
                    )
                }
            }
            pending.add(bitmap)
        }
        scheduleFlush()
    }

    /** Drop pending / abandoned state when composition releases the wrapper. */
    fun cancel(bitmap: OhosSessionBoundImageBitmap) {
        synchronized(lock) {
            pending.remove(bitmap)
            clearReloadAbandonedLocked(bitmap)
            clearCpuFallbackAttemptedLocked(bitmap)
        }
    }

    private fun scheduleFlush() {
        synchronized(lock) {
            if (flushJob?.isActive == true) return
            flushJob = scope.launch {
                yield()
                var stoppedWaitingForEgl = false
                while (true) {
                    val batch = synchronized(lock) {
                        pending.take(MAX_RELOADS_PER_FLUSH).also { chunk ->
                            pending.removeAll(chunk.toSet())
                        }
                    }
                    if (batch.isEmpty()) break
                    val deferredForEgl = processBatch(batch)
                    if (deferredForEgl) {
                        // The whole batch went back to pending waiting for DC/EGL — do not tight-loop
                        // yield. onEglBecameReady / the next schedule / a `@gen` bump wakes us again.
                        stoppedWaitingForEgl = true
                        break
                    }
                    yield()
                }
                synchronized(lock) {
                    flushJob = null
                    if (pending.isNotEmpty() && !stoppedWaitingForEgl) scheduleFlush()
                }
            }
        }
    }

    /**
     * @return true when every item in [batch] was deferred waiting for DC/EGL, so the caller must
     * stop chaining flushes instead of spinning while the surface stays hidden.
     */
    private suspend fun processBatch(batch: List<OhosSessionBoundImageBitmap>): Boolean {
        val controllersToInvalidate = mutableSetOf<String>()
        var attemptedWork = false
        var deferredForEgl = 0
        for (bitmap in batch) {
            if (bitmap.isReleasedFromComposition()) continue
            if (bitmap.isBindingValid()) continue
            val controllerId = bitmap.controllerIdForReload()?.takeIf { it.isNotBlank() } ?: continue
            val session = OhosSkiaDirectContextRegistry.peekSession(controllerId) ?: continue
            // Parallel: Main Local DC is null — use render-owned DC for reload decode/import hop.
            val ctx = session.directContextState.value ?: session.renderDirectContext
            if (ctx == null || ctx.isClosed || !session.isEglReady || !session.isDirectContextValid) {
                synchronized(lock) {
                    if (!bitmap.isReleasedFromComposition()) pending.add(bitmap)
                }
                deferredForEgl++
                continue
            }
            attemptedWork = true
            val sessionGen = session.currentGeneration()
            try {
                val reloaded = bitmap.reloadAsync(ctx, controllerId)
                if (reloaded == null || reloaded.asSkiaImageOrNull() == null) {
                    reloaded?.let { discardReloadedNoCopyBitmap(it) }
                    markReloadAbandoned(bitmap, controllerId, sessionGen)
                    if (!isCpuFallbackAttempted(bitmap, controllerId, sessionGen)) {
                        markCpuFallbackAttempted(bitmap, controllerId, sessionGen)
                        val cpuReloaded = try {
                            bitmap.reloadAsyncCpuOnly(ctx, controllerId)
                        } catch (t: Throwable) {
                            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                                kLog.e("OhosSessionBoundImageReloadScheduler: cpuReloadAsync failed", t)
                            }
                            null
                        }
                        if (cpuReloaded != null && cpuReloaded.asSkiaImageOrNull() != null) {
                            clearReloadAbandoned(bitmap)
                            applyReloadOnMain(bitmap, cpuReloaded)
                            controllersToInvalidate.add(controllerId)
                            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                                kLog.d(
                                    "ImageDecode:",
                                    "sessionBoundCpuFallbackReload controllerId=$controllerId " +
                                        "source=${bitmap.sourceKeyForLog()}",
                                )
                            }
                        } else {
                            cpuReloaded?.let { discardReloadedNoCopyBitmap(it) }
                            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                                kLog.w(
                                    "ImageDecode:",
                                    "sessionBoundCpuFallbackFailed controllerId=$controllerId " +
                                        "source=${bitmap.sourceKeyForLog()} sessionGen=$sessionGen",
                                )
                            }
                        }
                    }
                    continue
                }
                clearReloadAbandoned(bitmap)
                clearCpuFallbackAttempted(bitmap)
                applyReloadOnMain(bitmap, reloaded)
                controllersToInvalidate.add(controllerId)
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                    kLog.d(
                        "ImageDecode:",
                        "sessionBoundAsyncReload controllerId=$controllerId source=${bitmap.sourceKeyForLog()}",
                    )
                }
            } catch (t: Throwable) {
                // An escaping throwable used to kill the flush job after these items had already
                // been removed from pending, so they were never reloaded or released again.
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.ERROR_LEVEL) {
                    kLog.e(
                        "OhosSessionBoundImageReloadScheduler: reloadAsync failed for controllerId=$controllerId",
                        t,
                    )
                }
                markReloadAbandoned(bitmap, controllerId, sessionGen)
            }
        }
        if (controllersToInvalidate.isNotEmpty()) {
            withContext(MainDispatcherFactory.getDispatcher()) {
                for (controllerId in controllersToInvalidate) {
                    BasicArkUIViewController.getController(controllerId)
                        ?.takeIf { it.isActive() }
                        ?.invalidate()
                }
            }
        }
        // Only "waiting for EGL" when at least one item deferred and none made progress.
        return deferredForEgl > 0 && !attemptedWork
    }

    private suspend fun applyReloadOnMain(
        bitmap: OhosSessionBoundImageBitmap,
        reloaded: androidx.compose.ui.graphics.ImageBitmap,
    ) {
        withContext(MainDispatcherFactory.getDispatcher()) {
            if (bitmap.isReleasedFromComposition()) {
                discardReloadedNoCopyBitmap(reloaded)
            } else if (!bitmap.isBindingValid()) {
                bitmap.applyReloadResult(reloaded)
            } else {
                reloaded.releaseNoCopySkiaImageIfHeld()
            }
        }
    }

    private fun markReloadAbandoned(
        bitmap: OhosSessionBoundImageBitmap,
        controllerId: String,
        sessionGen: Int,
    ) {
        synchronized(lock) {
            val bucket = reloadAbandonedAtSessionGen.getOrPut(controllerId) { mutableMapOf() }
            val alreadyAbandoned = bucket[bitmap] == sessionGen
            bucket[bitmap] = sessionGen
            reloadAbandonedAtMark[bitmap] = TimeSource.Monotonic.markNow()
            if (!alreadyAbandoned) {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                    kLog.w(
                        "ImageDecode:, sessionBoundReloadAbandoned controllerId=$controllerId " +
                            "source=${bitmap.sourceKeyForLog()} sessionGen=$sessionGen (trying one-time CPU fallback)",
                    )
                }
            }
        }
    }

    private fun isCpuFallbackAttempted(
        bitmap: OhosSessionBoundImageBitmap,
        controllerId: String,
        sessionGen: Int,
    ): Boolean = synchronized(lock) {
        reloadAbandonedCpuFallbackAttempted[controllerId]?.get(bitmap) == sessionGen
    }

    private fun markCpuFallbackAttempted(
        bitmap: OhosSessionBoundImageBitmap,
        controllerId: String,
        sessionGen: Int,
    ) {
        synchronized(lock) {
            val bucket = reloadAbandonedCpuFallbackAttempted.getOrPut(controllerId) { mutableMapOf() }
            bucket[bitmap] = sessionGen
        }
    }

    private fun clearReloadAbandoned(bitmap: OhosSessionBoundImageBitmap) {
        synchronized(lock) {
            clearReloadAbandonedLocked(bitmap)
        }
    }

    private fun clearCpuFallbackAttempted(bitmap: OhosSessionBoundImageBitmap) {
        synchronized(lock) {
            clearCpuFallbackAttemptedLocked(bitmap)
        }
    }

    /** Must be called under [lock]. Removes [bitmap] from every controllerId bucket. */
    private fun clearReloadAbandonedLocked(bitmap: OhosSessionBoundImageBitmap) {
        reloadAbandonedAtMark.remove(bitmap)
        reloadRetryGrantedAtSessionGen.remove(bitmap)
        val iter = reloadAbandonedAtSessionGen.values.iterator()
        while (iter.hasNext()) {
            val bucket = iter.next()
            bucket.remove(bitmap)
            if (bucket.isEmpty()) iter.remove()
        }
    }

    private fun clearCpuFallbackAttemptedLocked(bitmap: OhosSessionBoundImageBitmap) {
        val iter = reloadAbandonedCpuFallbackAttempted.values.iterator()
        while (iter.hasNext()) {
            val bucket = iter.next()
            bucket.remove(bitmap)
            if (bucket.isEmpty()) iter.remove()
        }
    }

    /** Must be called under [lock]. Purges stale abandoned entries when `@gen` advances. */
    private fun evictStaleAbandonedForControllerLocked(controllerId: String, currentGen: Int) {
        val bucket = reloadAbandonedAtSessionGen[controllerId] ?: return
        val iter = bucket.iterator()
        while (iter.hasNext()) {
            if (iter.next().value < currentGen) iter.remove()
        }
        if (bucket.isEmpty()) reloadAbandonedAtSessionGen.remove(controllerId)
    }

    private fun evictStaleCpuFallbackForControllerLocked(controllerId: String, currentGen: Int) {
        val bucket = reloadAbandonedCpuFallbackAttempted[controllerId] ?: return
        val iter = bucket.iterator()
        while (iter.hasNext()) {
            if (iter.next().value < currentGen) iter.remove()
        }
        if (bucket.isEmpty()) reloadAbandonedCpuFallbackAttempted.remove(controllerId)
    }

    /**
     * Called when Skia `@gen` advances so abandoned-reload entries from prior generations are
     * purged without waiting for the next draw-time [schedule].
     */
    fun onSessionGenerationChanged(controllerId: String, newGeneration: Int) {
        if (controllerId.isBlank()) return
        synchronized(lock) {
            evictStaleAbandonedForControllerLocked(controllerId, newGeneration)
            evictStaleCpuFallbackForControllerLocked(controllerId, newGeneration)
        }
    }

    /**
     * EGL became ready: flush SessionBound reloads that were waiting for a DC/EGL window. Pair with
     * controller.invalidate() at the call site so a static frame redraws without a scroll.
     */
    fun onEglBecameReady(controllerId: String) {
        if (controllerId.isBlank()) return
        scheduleFlush()
    }
}

private suspend fun OhosSessionBoundImageBitmap.reloadAsync(
    directContext: DirectContext,
    controllerId: String,
): androidx.compose.ui.graphics.ImageBitmap? =
    reloadContextForAsync()
        .reloadAsync(directContext, controllerId)
        .takeIf { it != null && (it.width > 1 || it.height > 1) }

private suspend fun OhosSessionBoundImageBitmap.reloadAsyncCpuOnly(
    directContext: DirectContext,
    controllerId: String,
): androidx.compose.ui.graphics.ImageBitmap? =
    reloadContextForAsync()
        .reloadAsyncCpuOnly(directContext, controllerId)
        .takeIf { it != null && (it.width > 1 || it.height > 1) }

/**
 * Drops a reload result that composition will not adopt. Reload results are never
 * composition-pinned, so an unpin-only release would leave the soft / no-copy slab until GC.
 */
private fun discardReloadedNoCopyBitmap(bitmap: androidx.compose.ui.graphics.ImageBitmap) {
    abandonUnconsumedDecodedImageBitmap(bitmap)
}
