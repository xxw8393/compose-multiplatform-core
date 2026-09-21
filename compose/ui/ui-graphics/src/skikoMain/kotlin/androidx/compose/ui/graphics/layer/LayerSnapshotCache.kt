@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

/*
 * Copyright 2026 Eazytec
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

package androidx.compose.ui.graphics.layer

import androidx.compose.ui.InternalComposeUiApi
import org.jetbrains.skia.Image

/**
 * Opaque entry representing a cached layer snapshot. Do not depend on its concrete type.
 */
interface LayerSnapshotCacheEntry

/**
 * Cache for offscreen layer snapshots (Skia [Image]) to avoid re-rendering when content is unchanged.
 * Used when [CompositingStrategy.Offscreen] is set and this cache is provided by the platform.
 *
 * Thread-safety is implementation-defined; callers must use from the same thread that performs drawing.
 */
@InternalComposeUiApi
interface LayerSnapshotCache {
    /**
     * Returns a cached entry for [key], or null if none. The returned entry remains valid until [release].
     */
    fun get(key: Any): LayerSnapshotCacheEntry?

    /**
     * Stores [image] in the cache under [key] and returns an entry. Caller must call [release]
     * when the snapshot is invalidated (e.g. on next [GraphicsLayer.record]).
     */
    fun put(key: Any, image: Image, widthPx: Int, heightPx: Int): LayerSnapshotCacheEntry

    /**
     * Releases the entry so it can be evicted. Must be called when the layer content is invalidated.
     */
    fun release(entry: LayerSnapshotCacheEntry)

    /**
     * Uses the entry's image inside [block]. Returns true if the image was still valid and [block]
     * was invoked; false if the entry was already released or evicted.
     */
    fun use(entry: LayerSnapshotCacheEntry, block: (Image) -> Unit): Boolean
}

/**
 * Holder for the platform-provided [LayerSnapshotCache]. Set by compose/ui on platforms that
 * support offscreen snapshot caching (e.g. OHOS). ui-graphics reads this when creating
 * [GraphicsLayer] and uses it when [CompositingStrategy.Offscreen] is set.
 *
 * Optional [onHitDrawTimeUs]: when set, called from the cache-hit draw path with the layer key
 * (the [GraphicsLayer] instance used as cache key) and draw time in microseconds (for demo/observability).
 * Invoked on the same thread as [GraphicsLayer.draw]. Demos can map layer identity to per-panel display.
 */
// @InternalComposeUiApi
object LayerSnapshotCacheHolder {
    var cache: LayerSnapshotCache? = null

    /**
     * Optional pool for reusing offscreen [Surface] when producing layer snapshots.
     * When set, [SkiaGraphicsLayer] will borrow/return surfaces instead of creating and closing each time.
     */
    var surfacePool: OffscreenSurfacePool? = null

    var onHitDrawTimeUs: ((layerKey: Any, timeUs: Long) -> Unit)? = null

    /** Drains idle GfxLayer pools across live [SkiaGraphicsContext] instances; wired from ui-graphics. */
    var drainGraphicsLayerPools: ((retainRatio: Float) -> Unit)? = null
}
