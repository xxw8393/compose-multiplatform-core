@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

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

package androidx.compose.ui.graphics

import androidx.compose.ui.graphics.layer.GraphicsLayer
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Per-[SkiaGraphicsContext] pool of reusable [GraphicsLayer] instances (RenderNode kept alive).
 */
internal class SkiaGraphicsLayerPool {
    private val lock = SynchronizedObject()
    private val pool = ArrayList<GraphicsLayer>(GraphicsLayerPoolConfig.MAX_POOL_SIZE_PER_CONTEXT)

    fun acquireOrNull(): GraphicsLayer? = synchronized(lock) {
        if (pool.isNotEmpty()) pool.removeAt(pool.lastIndex) else null
    }

    fun release(layer: GraphicsLayer): Boolean = synchronized(lock) {
        if (pool.size >= GraphicsLayerPoolConfig.MAX_POOL_SIZE_PER_CONTEXT) return false
        if (!layer.recycleForPool()) return false
        pool.add(layer)
        return true
    }

    fun drain() = synchronized(lock) {
        pool.clear()
    }

    fun discardLayers(graphicsContext: SkiaGraphicsContext) = synchronized(lock) {
        discardAllLocked(graphicsContext)
    }

    /**
     * Evict pooled layers (oldest first) until at most [retainRatio] of the current pool remains, so
     * a graded low-memory signal can shrink the pool instead of being all-or-nothing.
     * [retainRatio] <= 0 discards every pooled layer.
     *
     * Mirrors [androidx.compose.ui.graphics.layer.OffscreenSurfacePool.drainPool], which the same
     * low-memory callback drives with the same ratio.
     */
    fun discardExcessLayers(
        graphicsContext: SkiaGraphicsContext,
        retainRatio: Float,
    ) = synchronized(lock) {
        if (retainRatio <= 0f) {
            discardAllLocked(graphicsContext)
            return@synchronized
        }
        val targetSize = (pool.size * retainRatio.coerceIn(0f, 1f)).toInt()
        while (pool.size > targetSize) {
            val layer = pool.removeAt(0)
            graphicsContext.discardPooledLayer(layer)
        }
    }

    private fun discardAllLocked(graphicsContext: SkiaGraphicsContext) {
        for (i in pool.indices) {
            graphicsContext.discardPooledLayer(pool[i])
        }
        pool.clear()
    }
}
