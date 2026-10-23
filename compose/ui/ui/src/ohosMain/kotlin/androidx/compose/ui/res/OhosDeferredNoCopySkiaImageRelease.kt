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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.releaseSkiaBackingIfHeld
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.platform.SelfRenderBackendHooks

/**
 * Defers [org.jetbrains.skia.Image.close] until Skia reports in-flight GPU work has finished.
 *
 * [OhosSessionBoundImageBitmap.applyReloadResult] swaps delegates on Main after the frame that
 * sampled the previous no-copy texture has flushed. GPU sync + close run on
 * [onFramePresentCompleted] (one batched [syncGpuForController] per controller per present),
 * not inline on Main during reload.
 */
internal object OhosDeferredNoCopySkiaImageRelease {
    private val lock = platformLockObject()
    private val pending = ArrayDeque<PendingRelease>()

    private data class PendingRelease(
        val controllerId: String,
        val bitmap: ImageBitmap,
    )

    fun defer(bitmap: ImageBitmap, controllerId: String) {
        if (bitmap.asSkiaImageOrNull() == null) return
        val id = controllerId.takeIf { it.isNotBlank() } ?: return
        // Pin for the whole deferred window: the frame that sampled this texture has not flushed
        // yet, so a GPU purge must not close the backing out from under the compositor.
        OhosNoCopyImageBitmapPins.pin(bitmap)
        synchronized(lock) {
            pending.addLast(PendingRelease(id, bitmap))
        }
    }

    fun hasPending(): Boolean = synchronized(lock) { pending.isNotEmpty() }

    /**
     * Batched drain after present: one [syncGpuForController] per controller, then close all
     * deferred textures for that controller.
     */
    fun onFramePresentCompleted(controllerId: String) {
        // Called every frame; keep the empty case to a single cheap isEmpty check.
        if (!hasPending()) return
        tryDrainPendingForController(controllerId)
        // A teardown that skipped hide/dispose can leave another controllerId pinned forever;
        // opportunistically force-drain orphans whenever any frame completes.
        drainOrphanedControllers()
    }

    /** Hide / session teardown for [controllerId]; force close even when GL is already gone. */
    fun drainPendingImmediately(controllerId: String) {
        val id = controllerId.takeIf { it.isNotBlank() } ?: return
        val session = OhosSkiaDirectContextRegistry.peekSession(id)
        val syncGpu = session?.isDirectContextValid == true
        releasePendingForController(id, syncGpu = syncGpu, forceWhenContextGone = true)
    }

    private fun tryDrainPendingForController(controllerId: String) {
        val id = controllerId.takeIf { it.isNotBlank() } ?: return
        val session = OhosSkiaDirectContextRegistry.peekSession(id)
        if (session == null || !session.isDirectContextValid) {
            // Force-drain instead of returning: a bare return here left the pin and the Skia
            // backing held forever whenever the session was torn down without running the dispose
            // hooks. There is no GPU left to sync against, so closing is safe.
            releasePendingForController(id, syncGpu = false, forceWhenContextGone = true)
            return
        }
        releasePendingForController(id, syncGpu = true, forceWhenContextGone = false)
    }

    /**
     * Force-drains pending releases whose controller no longer has a live session. Nothing else
     * removes those entries, so without this they pin their bitmaps for the process lifetime.
     */
    private fun drainOrphanedControllers() {
        if (!hasPending()) return
        val ids = synchronized(lock) {
            pending.mapTo(linkedSetOf()) { it.controllerId }
        }
        for (id in ids) {
            if (OhosSkiaDirectContextRegistry.peekSession(id) == null) {
                releasePendingForController(id, syncGpu = false, forceWhenContextGone = true)
            }
        }
    }

    private fun releasePendingForController(
        controllerId: String,
        syncGpu: Boolean,
        forceWhenContextGone: Boolean,
    ) {
        val batch = synchronized(lock) {
            val drained = drainPendingForControllerLocked(controllerId)
            if (drained.isEmpty()) return
            drained
        }
        if (syncGpu) {
            syncGpuForController(controllerId)
        } else if (!forceWhenContextGone) {
            synchronized(lock) {
                batch.forEach { pending.addLast(it) }
            }
            return
        }
        batch.forEach { OhosNoCopyImageBitmapPins.unpin(it.bitmap) }
        SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
    }

    private fun syncGpuForController(controllerId: String) {
        val context = OhosSkiaDirectContextRegistry.peekSession(controllerId)
            ?.directContextState?.value ?: return
        runCatching {
            context.submit(syncCpu = true)
        }
    }

    private fun drainPendingForControllerLocked(controllerId: String): List<PendingRelease> {
        if (pending.isEmpty()) return emptyList()
        val released = ArrayList<PendingRelease>()
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.controllerId == controllerId) {
                released.add(entry)
                iterator.remove()
            }
        }
        return released
    }
}

/** Best-effort release of the Skia [Image] (no-copy) or CPU [Bitmap] (soft) held by [ImageBitmap]. */
internal fun ImageBitmap.releaseNoCopySkiaImageIfHeld() {
    releaseSkiaBackingIfHeld()
}
