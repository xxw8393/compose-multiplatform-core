/*
 * Copyright 2024 The Android Open Source Project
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

package androidx.compose.ui.graphics

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.LayerSnapshotCache
import org.jetbrains.skiko.node.RenderNode
import org.jetbrains.skiko.node.RenderNodeContext

@InternalComposeUiApi
class SkiaGraphicsContext(
    measureDrawBounds: Boolean = false,
    layerSnapshotCache: LayerSnapshotCache? = null,
    layerSnapshotCacheProvider: (() -> LayerSnapshotCache?)? = null,
): GraphicsContext {
    private val resolveLayerSnapshotCache: () -> LayerSnapshotCache? =
        layerSnapshotCacheProvider ?: { layerSnapshotCache }
    private val layerPool = SkiaGraphicsLayerPool()

    private val renderNodeContext = RenderNodeContext(
        measureDrawBounds = measureDrawBounds,
    )
    private var isClosed = false

    init {
        SkiaGraphicsContextRegistry.register(this)
    }

    // Temporary workaround to disable state tracking workaround inside old internal layers
    var activeGraphicsLayersCount = 0
        private set

    fun dispose() {
        require(!isClosed) { "GraphicsContext is already closed" }
        isClosed = true
        SkiaGraphicsContextRegistry.unregister(this)
        layerPool.discardLayers(this)
        renderNodeContext.close()
    }

    internal fun drainLayerPool(retainRatio: Float) {
        if (isClosed) return
        if (retainRatio <= 0f) {
            layerPool.discardLayers(this)
        }
    }

    fun setLightingInfo(
        centerX: Float = Float.MIN_VALUE,
        centerY: Float = Float.MIN_VALUE,
        centerZ: Float = Float.MIN_VALUE,
        radius: Float = 0f,
        ambientShadowAlpha: Float = 0f,
        spotShadowAlpha: Float = 0f
    ) {
        require(!isClosed) { "GraphicsContext is already closed" }
        renderNodeContext.setLightingInfo(
            centerX,
            centerY,
            centerZ,
            radius,
            ambientShadowAlpha,
            spotShadowAlpha
        )
    }

    override fun createGraphicsLayer(): GraphicsLayer {
        require(!isClosed) { "GraphicsContext is already closed" }
        activeGraphicsLayersCount++
        val cache = resolveLayerSnapshotCache()
        // Pooled layers keep the cache ref from their first creation; skip pool when snapshot cache is on.
        if (GraphicsLayerPoolConfig.ENABLE_GRAPHICS_LAYER_POOL && cache == null) {
            layerPool.acquireOrNull()?.let { return it }
        }
        return GraphicsLayer(
            renderNode = RenderNode(renderNodeContext),
            layerSnapshotCache = cache
        )
    }

    override fun releaseGraphicsLayer(layer: GraphicsLayer) {
        if (layer.isReleased) return
        activeGraphicsLayersCount--
        if (
            !isClosed &&
                GraphicsLayerPoolConfig.ENABLE_GRAPHICS_LAYER_POOL &&
                layerPool.release(layer)
        ) {
            return
        }
        layer.release()
    }

    internal fun discardPooledLayer(layer: GraphicsLayer) {
        layer.release()
    }
}
