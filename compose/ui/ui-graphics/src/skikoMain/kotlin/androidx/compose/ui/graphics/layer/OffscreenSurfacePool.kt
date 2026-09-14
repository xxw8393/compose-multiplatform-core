/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.graphics.layer

import androidx.compose.ui.InternalComposeUiApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.jetbrains.skia.Surface

/**
 * Pool of offscreen [Surface] instances for reuse when producing layer snapshots.
 * Reduces Surface create/destroy overhead when [CompositingStrategy.Offscreen] is used.
 *
 * Callers must use from the same thread that performs drawing (same as [LayerSnapshotCache]).
 * When borrowing a surface, the caller should clear it before drawing (e.g. [org.jetbrains.skia.Canvas.clear])
 * to avoid reusing previous content.
 */
@InternalComposeUiApi
interface OffscreenSurfacePool {
    /**
     * Returns a reusable [Surface] of the given size, or null if none available.
     * The returned surface may contain stale pixels; caller must clear before drawing.
     */
    fun borrowSurface(width: Int, height: Int): Surface?

    /**
 * Returns [surface] to the pool for reuse. When full, entries with the largest pixel count are evicted first to make room.
 * If eviction cannot free enough space (e.g. maxTotalPixels), the surface is closed.
 */
    fun returnSurface(surface: Surface)

    /**
     * Drain the pool on low-memory signal. Evicts largest-by-pixels entries until at most [retainRatio] of current
     * count remains. 0f = drain all, 0.5f = keep ~half (by count).
     * Called by platform (e.g. OHOS LowMemoryMonitor callback).
     */
    fun drainPool(retainRatio: Float)
}

private data class PoolEntry(val width: Int, val height: Int, val surface: Surface) {
    val pixels: Long get() = width.toLong() * height
}

/**
 * Default implementation of [OffscreenSurfacePool] with exact (width, height) matching,
 * [maxEntries] and optional [maxTotalPixels] limits. When full, evicts the largest-by-pixels entry first to favor keeping small textures (better hit rate for typical CMP offscreen layers).
 *
 * @param maxEntries Maximum number of surfaces in the pool.
 * @param maxTotalPixels Maximum total pixels (sum of width*height) across pooled surfaces; 0 = unlimited.
 */
@InternalComposeUiApi
class DefaultOffscreenSurfacePool(
    private val maxEntries: Int = Defaults.maxEntries,
    private val maxTotalPixels: Long = Defaults.maxTotalPixels
) : OffscreenSurfacePool {

    companion object Defaults {
        /** Default max entries; single source for [ComposeArkUIViewControllerConfiguration] and pool. */
        const val maxEntries: Int = 64
        /** Default max total pixels (e.g. 16M ≈ 8×1080p). */
        val maxTotalPixels: Long = 16L * 1024 * 1024
    }

    private val lock = SynchronizedObject()

    // Pool storage; eviction picks largest-by-pixels first (not LRU)
    private val entries = ArrayDeque<PoolEntry>()
    private var totalPixels: Long = 0

    /** Removes and closes the entry with the largest pixel count; updates [totalPixels]. */
    private fun evictLargest() {
        if (entries.isEmpty()) return
        var maxIdx = 0
        var maxPixels = entries[0].pixels
        for (i in 1 until entries.size) {
            val p = entries[i].pixels
            if (p > maxPixels) {
                maxPixels = p
                maxIdx = i
            }
        }
        val evicted = entries.removeAt(maxIdx)
        evicted.surface.close()
        totalPixels -= evicted.pixels
    }

    override fun borrowSurface(width: Int, height: Int): Surface? =
        synchronized(lock) {
            if (width <= 0 || height <= 0) return@synchronized null
            val idx = entries.indexOfFirst { it.width == width && it.height == height }
            if (idx < 0) return@synchronized null
            val entry = entries.removeAt(idx)
            totalPixels -= entry.pixels
            return@synchronized entry.surface
        }

    override fun returnSurface(surface: Surface) =
        synchronized(lock) {
            val w = surface.width
            val h = surface.height
            if (w <= 0 || h <= 0) {
                surface.close()
                return@synchronized
            }
            val pixels = w.toLong() * h
            val overEntries = entries.size >= maxEntries
            val overPixels = maxTotalPixels > 0 && totalPixels + pixels > maxTotalPixels

            if (!overEntries && !overPixels) {
                entries.addLast(PoolEntry(w, h, surface))
                totalPixels += pixels
                return@synchronized
            }

            // Evict largest-by-pixels until we can accept
            while (
                entries.isNotEmpty() &&
                    (entries.size >= maxEntries ||
                        (maxTotalPixels > 0 && totalPixels + pixels > maxTotalPixels))
            ) {
                evictLargest()
            }

            if (
                entries.size < maxEntries &&
                    (maxTotalPixels == 0L || totalPixels + pixels <= maxTotalPixels)
            ) {
                entries.addLast(PoolEntry(w, h, surface))
                totalPixels += pixels
            } else {
                surface.close()
            }
        }

    override fun drainPool(retainRatio: Float) =
        synchronized(lock) {
            if (retainRatio >= 1f || entries.isEmpty()) return@synchronized
            val targetCount = (entries.size * retainRatio).toInt().coerceAtLeast(0)
            while (entries.size > targetCount) {
                evictLargest()
            }
        }
}
