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
import org.jetbrains.skia.DirectContext

/**
 * Off-draw-thread reload for stale [OhosSessionBoundImageBitmap] after Skia `@gen` / EGL drift.
 * Draw path must never call [OhosImageReloadContext.reload] synchronously.
 */
internal object OhosSessionBoundImageReloadScheduler {
    private const val MAX_RELOADS_PER_FLUSH: Int = 4

    private val lock = platformLockObject()
    private val pending = LinkedHashSet<OhosSessionBoundImageBitmap>()
    /**
     * Session `@gen` at which async reload was attempted and failed, bucketed by controllerId.
     * No further reload for that wrapper until [OhosSkiaDirectContextRegistry] generation bumps.
     */
    private val reloadAbandonedAtSessionGen =
        mutableMapOf<String, MutableMap<OhosSessionBoundImageBitmap, Int>>()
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
            reloadAbandonedAtSessionGen.remove(id)
            reloadAbandonedCpuFallbackAttempted.remove(id)
        }
    }

    fun schedule(bitmap: OhosSessionBoundImageBitmap) {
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
            if (bucket != null && bucket[bitmap] == sessionGen) return
            pending.add(bitmap)
        }
        scheduleFlush()
    }

    private fun scheduleFlush() {
        synchronized(lock) {
            if (flushJob?.isActive == true) return
            flushJob = scope.launch {
                yield()
                while (true) {
                    val batch = synchronized(lock) {
                        pending.take(MAX_RELOADS_PER_FLUSH).also { chunk ->
                            pending.removeAll(chunk.toSet())
                        }
                    }
                    if (batch.isEmpty()) break
                    processBatch(batch)
                    yield()
                }
                synchronized(lock) {
                    flushJob = null
                    if (pending.isNotEmpty()) scheduleFlush()
                }
            }
        }
    }

    private suspend fun processBatch(batch: List<OhosSessionBoundImageBitmap>) {
        val controllersToInvalidate = mutableSetOf<String>()
        for (bitmap in batch) {
            if (bitmap.isBindingValid()) continue
            val controllerId = bitmap.controllerIdForReload()?.takeIf { it.isNotBlank() } ?: continue
            val session = OhosSkiaDirectContextRegistry.peekSession(controllerId) ?: continue
            val ctx = session.directContextState.value
            if (ctx == null || !session.isEglReady || !session.isDirectContextValid) {
                synchronized(lock) {
                    pending.add(bitmap)
                }
                continue
            }
            val sessionGen = session.currentGeneration()
            val reloaded = bitmap.reloadAsync(ctx, controllerId)
            if (reloaded == null || reloaded.asSkiaImageOrNull() == null) {
                reloaded?.releaseNoCopySkiaImageIfHeld()
                markReloadAbandoned(bitmap, controllerId, sessionGen)
                if (!isCpuFallbackAttempted(bitmap, controllerId, sessionGen)) {
                    markCpuFallbackAttempted(bitmap, controllerId, sessionGen)
                    val cpuReloaded = bitmap.reloadAsyncCpuOnly(ctx, controllerId)
                    if (cpuReloaded != null && cpuReloaded.asSkiaImageOrNull() != null) {
                        clearReloadAbandoned(bitmap)
                        applyReloadOnMain(bitmap, cpuReloaded)
                        controllersToInvalidate.add(controllerId)
                        kLog.d(
                            "ImageDecode:",
                            "sessionBoundCpuFallbackReload controllerId=$controllerId " +
                                "source=${bitmap.sourceKeyForLog()}",
                        )
                    } else {
                        cpuReloaded?.releaseNoCopySkiaImageIfHeld()
                        kLog.w(
                            "ImageDecode:",
                            "sessionBoundCpuFallbackFailed controllerId=$controllerId " +
                                "source=${bitmap.sourceKeyForLog()} sessionGen=$sessionGen",
                        )
                    }
                }
                continue
            }
            clearReloadAbandoned(bitmap)
            clearCpuFallbackAttempted(bitmap)
            applyReloadOnMain(bitmap, reloaded)
            controllersToInvalidate.add(controllerId)
            kLog.d(
                "ImageDecode:",
                "sessionBoundAsyncReload controllerId=$controllerId source=${bitmap.sourceKeyForLog()}",
            )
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
    }

    private suspend fun applyReloadOnMain(
        bitmap: OhosSessionBoundImageBitmap,
        reloaded: androidx.compose.ui.graphics.ImageBitmap,
    ) {
        withContext(MainDispatcherFactory.getDispatcher()) {
            if (!bitmap.isBindingValid()) {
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
            if (!alreadyAbandoned) {
                kLog.w(
                    "ImageDecode:",
                    "sessionBoundReloadAbandoned controllerId=$controllerId " +
                        "source=${bitmap.sourceKeyForLog()} sessionGen=$sessionGen " +
                        "(trying one-time CPU fallback)",
                )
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
