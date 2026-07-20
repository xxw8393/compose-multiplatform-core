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
     * Returns [surface] to the pool for reuse. When full, entries with the largest pixel count are
     * evicted first to make room. If eviction cannot free enough space, the surface is closed.
     */
    fun returnSurface(surface: Surface)

    /**
     * Drain the pool on low-memory signal. Evicts largest-by-pixels entries until at most
     * [retainRatio] of current count remains. 0f = drain all, 0.5f = keep approximately half.
     */
    fun drainPool(retainRatio: Float)
}

private data class PoolEntry(val width: Int, val height: Int, val surface: Surface) {
    val pixels: Long get() = width.toLong() * height
}

/**
 * Default implementation of [OffscreenSurfacePool] with exact width/height matching.
 *
 * @param maxEntries Maximum number of surfaces in the pool.
 * @param maxTotalPixels Maximum total pixels across pooled surfaces; 0 = unlimited.
 */
@InternalComposeUiApi
class DefaultOffscreenSurfacePool(
    private val maxEntries: Int = Defaults.maxEntries,
    private val maxTotalPixels: Long = Defaults.maxTotalPixels
) : OffscreenSurfacePool {

    companion object Defaults {
        const val maxEntries: Int = 64
        val maxTotalPixels: Long = 16L * 1024 * 1024
    }

    private val entries = ArrayDeque<PoolEntry>()
    private var totalPixels: Long = 0

    private fun evictLargest() {
        if (entries.isEmpty()) return
        var maxIdx = 0
        var maxPixels = entries[0].pixels
        for (i in 1 until entries.size) {
            val pixels = entries[i].pixels
            if (pixels > maxPixels) {
                maxPixels = pixels
                maxIdx = i
            }
        }
        val evicted = entries.removeAt(maxIdx)
        evicted.surface.close()
        totalPixels -= evicted.pixels
    }

    override fun borrowSurface(width: Int, height: Int): Surface? {
        if (width <= 0 || height <= 0) return null
        val idx = entries.indexOfFirst { it.width == width && it.height == height }
        if (idx < 0) return null
        val entry = entries.removeAt(idx)
        totalPixels -= entry.pixels
        return entry.surface
    }

    override fun returnSurface(surface: Surface) {
        val width = surface.width
        val height = surface.height
        if (width <= 0 || height <= 0) {
            surface.close()
            return
        }
        val pixels = width.toLong() * height
        val overEntries = entries.size >= maxEntries
        val overPixels = maxTotalPixels > 0 && totalPixels + pixels > maxTotalPixels

        if (!overEntries && !overPixels) {
            entries.addLast(PoolEntry(width, height, surface))
            totalPixels += pixels
            return
        }

        while (
            entries.isNotEmpty() &&
                (entries.size >= maxEntries || (maxTotalPixels > 0 && totalPixels + pixels > maxTotalPixels))
        ) {
            evictLargest()
        }

        if (entries.size < maxEntries && (maxTotalPixels == 0L || totalPixels + pixels <= maxTotalPixels)) {
            entries.addLast(PoolEntry(width, height, surface))
            totalPixels += pixels
        } else {
            surface.close()
        }
    }

    override fun drainPool(retainRatio: Float) {
        if (retainRatio >= 1f || entries.isEmpty()) return
        val targetCount = (entries.size * retainRatio).toInt().coerceAtLeast(0)
        while (entries.size > targetCount) {
            evictLargest()
        }
    }
}
