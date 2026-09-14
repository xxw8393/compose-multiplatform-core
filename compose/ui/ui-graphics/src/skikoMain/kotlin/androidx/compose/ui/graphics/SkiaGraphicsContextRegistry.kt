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

import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Tracks live [SkiaGraphicsContext] instances for low-memory GfxLayer pool draining. */
internal object SkiaGraphicsContextRegistry {
    private val lock = SynchronizedObject()
    private val contexts = hashSetOf<SkiaGraphicsContext>()

    init {
        LayerSnapshotCacheHolder.drainGraphicsLayerPools = ::drainLayerPools
    }

    fun register(context: SkiaGraphicsContext) {
        synchronized(lock) {
            contexts.add(context)
        }
    }

    fun unregister(context: SkiaGraphicsContext) {
        synchronized(lock) {
            contexts.remove(context)
        }
    }

    fun drainLayerPools(retainRatio: Float) {
        val list = synchronized(lock) {
            contexts.toList()
        }
        list.forEach { it.drainLayerPool(retainRatio) }
    }
}
