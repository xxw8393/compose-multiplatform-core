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
import androidx.compose.ui.graphics.GpuImageBitmapSessionBinding
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmapOrNull
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.gpuSessionBinding
import androidx.compose.ui.graphics.releaseSkiaBackingIfHeld
import androidx.compose.ui.platform.OHOS_GPU_PROBE_API_ENABLED
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import kotlin.concurrent.Volatile

/**
 * Refcount for Skia-backed [ImageBitmap] instances shared by L2, composables, and session-bound
 * wrappers — both no-copy [org.jetbrains.skia.Image] and soft CPU [org.jetbrains.skia.Bitmap].
 * [unpin] closes the Skia backing only when the count reaches zero.
 *
 * **Not** a GrResource / GLES lock: a positive pin keeps the Skia Image/Bitmap (and often its
 * GPU-backed texture) alive, so an unlocked GPU purge cannot free it. Soft CPU bitmaps
 * (parallel-render decode without a Main DirectContext) previously skipped pin tracking entirely,
 * leaving Native Heap slabs until delayed GC — pin/unpin now closes those [Bitmap]s too.
 *
 * Rising GLES with a high [diagnosticSummary] pin count usually means reclaim needs an
 * unpin/L2-evict first, not a more aggressive GPU purge.
 */
internal object OhosNoCopyImageBitmapPins {
    private val lock = platformLockObject()
    private val counts = mutableMapOf<ImageBitmap, Int>()
    private val controllerBinding = mutableMapOf<ImageBitmap, String>()

    /**
     * Invoked after a pin drop closes a no-copy Skia [Image] so the caller can purge+drain the
     * deferred `OhosTextureReleaseProc` queue on the GL owner. Set from
     * [androidx.compose.ui.platform.OhosImageMemoryPolicy] to avoid a module cycle.
     */
    @Volatile var onNoCopySkiaImageClosed: ((controllerId: String) -> Unit)? = null

    private fun ImageBitmap.hasReleasableSkiaBacking(): Boolean =
        asSkiaImageOrNull() != null || asSkiaBitmapOrNull() != null

    /** Probe-only: unpin when key absent — distinguishes "dispose never ran" vs "key mismatch". */
    @Volatile
    var probeUnpinMissCount: Int = 0
        private set

    fun resetProbeCounters() {
        probeUnpinMissCount = 0
    }

    fun pin(bitmap: ImageBitmap, controllerId: String? = null) {
        if (!bitmap.hasReleasableSkiaBacking()) return
        val targetControllerId =
            controllerId?.takeIf { it.isNotBlank() }
                ?: bitmap.gpuSessionBinding()?.controllerId?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            counts[bitmap] = (counts[bitmap] ?: 0) + 1
            if (targetControllerId != null) {
                controllerBinding[bitmap] = targetControllerId
            }
        }
    }

    fun unpin(bitmap: ImageBitmap) {
        // Always clear the pin table entry even if the Skia backing was already closed; otherwise
        // the diagnostic pin count leaks forever and a purge can never reclaim.
        var releasedControllerId: String? = null
        val shouldRelease =
            synchronized(lock) {
                val count = counts[bitmap]
                if (count == null) {
                    if (OHOS_GPU_PROBE_API_ENABLED) probeUnpinMissCount++
                    return
                }
                if (count <= 1) {
                    counts.remove(bitmap)
                    releasedControllerId =
                        controllerBinding.remove(bitmap) ?: bitmap.gpuSessionBinding()?.controllerId
                    true
                } else {
                    counts[bitmap] = count - 1
                    false
                }
            }
        if (shouldRelease && bitmap.hasReleasableSkiaBacking()) {
            // SkImages::BorrowTextureFrom only enqueues OhosTextureReleaseProc on destroy; the
            // NativeBuffer stays mapped until DrainOhosReleaseQueue runs with EGL current.
            bitmap.releaseSkiaBackingIfHeld()
            val id = releasedControllerId?.takeIf { it.isNotBlank() }
            if (id != null) {
                onNoCopySkiaImageClosed?.invoke(id)
            }
        }
    }

    /** Pin/unpin the Skia delegate behind a session-bound wrapper. */
    fun pinDisplayBitmap(bitmap: ImageBitmap, controllerId: String? = null) {
        pin(displayDelegateForPin(bitmap), controllerId)
    }

    fun unpinDisplayBitmap(bitmap: ImageBitmap) {
        unpin(displayDelegateForPin(bitmap))
    }

    /** True when a releasable Skia delegate still has a positive pin count. */
    fun isPinned(bitmap: ImageBitmap): Boolean {
        val delegate = displayDelegateForPin(bitmap)
        if (!delegate.hasReleasableSkiaBacking()) return false
        synchronized(lock) {
            return (counts[delegate] ?: 0) > 0
        }
    }

    /** Unique bitmaps with pin>0 (for foreground maintenance GPU reclaim pin gate). */
    fun pinnedBitmapCount(): Int = synchronized(lock) { counts.size }

    /** Diagnostic: unique bitmaps with pin>0 and total refcount (for GLES / Native Heap A/B). */
    fun diagnosticSummary(): String =
        synchronized(lock) {
            val refs = counts.values.sum()
            "pinBitmaps=${counts.size} pinRefs=$refs unpinMiss=$probeUnpinMissCount"
        }

    /**
     * Hide / close teardown: composition may still hold SessionBound pins after an L2 clear, which
     * keeps no-copy DMA textures locked. Drop matching pins and close the Skia backing **before**
     * the GPU purge, so the borrowed textures can be released before `eglDestroyContext`.
     *
     * Call only on the GL-owner teardown path.
     *
     * @return number of unique bitmaps force-closed for [controllerId]
     */
    fun forceReleaseBackingsForController(controllerId: String): Int {
        val id = controllerId.takeIf { it.isNotBlank() } ?: return 0
        val toRelease =
            synchronized(lock) {
                val matched =
                    counts.keys.filter { bmp ->
                        controllerBinding[bmp] == id || bmp.gpuSessionBinding()?.controllerId == id
                    }
                matched.forEach {
                    counts.remove(it)
                    controllerBinding.remove(it)
                }
                matched
            }
        // Holders (painters, L2-less composables) may still reference these; they only stop drawing
        // and reload when their binding generation is stale. Bump before closing if nobody did.
        val session = OhosSkiaDirectContextRegistry.peekSession(id)
        if (session != null) {
            val currentGen = session.currentGeneration()
            if (toRelease.any { it.gpuSessionBinding()?.generation == currentGen }) {
                session.invalidateImageCacheSession()
            }
        }
        var closed = 0
        toRelease.forEach { bmp ->
            if (bmp.hasReleasableSkiaBacking()) {
                bmp.releaseSkiaBackingIfHeld()
                closed++
            }
        }
        if (closed > 0) {
            onNoCopySkiaImageClosed?.invoke(id)
        }
        return toRelease.size
    }
}

internal fun displayDelegateForPin(bitmap: ImageBitmap): ImageBitmap =
    when (bitmap) {
        is OhosSessionBoundImageBitmap -> bitmap.unwrapDelegateForDraw()
        else -> bitmap
    }

/**
 * Public test hooks for pin-key unification and close→drain contracts (busytown HAP / ohosTest).
 * Production code should keep using [OhosNoCopyImageBitmapPins] directly.
 */
object OhosNoCopyImageBitmapPinsForTesting {
    var onNoCopySkiaImageClosed: ((controllerId: String) -> Unit)?
        get() = OhosNoCopyImageBitmapPins.onNoCopySkiaImageClosed
        set(value) {
            OhosNoCopyImageBitmapPins.onNoCopySkiaImageClosed = value
        }

    fun pin(bitmap: ImageBitmap, controllerId: String? = null) {
        OhosNoCopyImageBitmapPins.pin(bitmap, controllerId)
    }

    fun unpin(bitmap: ImageBitmap) {
        OhosNoCopyImageBitmapPins.unpin(bitmap)
    }

    fun pinDisplayBitmap(bitmap: ImageBitmap, controllerId: String? = null) {
        OhosNoCopyImageBitmapPins.pinDisplayBitmap(bitmap, controllerId)
    }

    fun unpinDisplayBitmap(bitmap: ImageBitmap) {
        OhosNoCopyImageBitmapPins.unpinDisplayBitmap(bitmap)
    }

    fun isPinned(bitmap: ImageBitmap): Boolean = OhosNoCopyImageBitmapPins.isPinned(bitmap)

    fun forceReleaseBackingsForController(controllerId: String): Int =
        OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)

    fun displayDelegate(bitmap: ImageBitmap): ImageBitmap = displayDelegateForPin(bitmap)

    fun diagnosticSummary(): String = OhosNoCopyImageBitmapPins.diagnosticSummary()

    fun resetProbeCounters() {
        OhosNoCopyImageBitmapPins.resetProbeCounters()
    }

    /** Builds a session-bound wrapper so HAP/ohosTest can assert pin-key unwrap. */
    fun sessionBoundForTesting(
        delegate: ImageBitmap,
        controllerId: String,
        generation: Int = 1,
    ): ImageBitmap =
        OhosSessionBoundImageBitmap(
            initial = delegate,
            binding =
                GpuImageBitmapSessionBinding(controllerId = controllerId, generation = generation),
            reloadContext =
                OhosImageReloadContext.Bytes(
                    bytes = byteArrayOf(0x1),
                    sourceKey = "pins-for-testing",
                    targetWidthPx = null,
                    targetHeightPx = null,
                    contentScale = null,
                    enableTargetSizeDecodeOverride = null,
                    tryNativeDma = false,
                    trySkia = true,
                ),
        )
}
