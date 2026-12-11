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
package androidx.compose.ui.res

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.concurrent.Volatile

/**
 * One explicit use of a cached image. Keep this lease while anything created from [bitmap] can use
 * its pixels, including shaders, filters, paints and retained pictures. All such uses must end
 * before [close]. Obtaining another Kotlin reference does not acquire another use.
 */
class OhosCachedImageLease internal constructor(
    val bitmap: ImageBitmap,
    private val release: () -> Unit,
) : AutoCloseable {
    private val lock = platformLockObject()
    private var closed = false

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            release()
        }
    }
}

/** Installed only by the Fusion backend. The identity groups aliases of the same native Image. */
internal data class OhosPurgeableImageBackend(
    val identity: (ImageBitmap) -> Any?,
    val pin: (ImageBitmap) -> Boolean,
    val unpin: (ImageBitmap) -> Boolean,
    val hasExclusiveNativeReference: (ImageBitmap) -> Boolean,
)

internal object OhosPurgeableImageMemory {
    @Volatile var backend: OhosPurgeableImageBackend? = null
}

/** Cache ownership is separate from the explicit active uses of each native image. */
internal object OhosPurgeableImageCache {
    private val lock = platformLockObject()
    private val entries = mutableMapOf<Any, Entry>()

    internal class Entry(
        val id: Any,
        val bitmap: ImageBitmap,
        val usage: OhosPurgeableImageUsage,
    )

    fun retain(bitmap: ImageBitmap): Entry? =
        synchronized(lock) {
            val backend = OhosPurgeableImageMemory.backend ?: return null
            val id = backend.identity(bitmap) ?: return null
            val entry =
                entries.getOrPut(id) {
                    Entry(
                        id,
                        bitmap,
                        OhosPurgeableImageUsage(
                            pin = { backend.pin(bitmap) },
                            unpin = { backend.unpin(bitmap) },
                            hasExclusiveNativeReference = { backend.hasExclusiveNativeReference(bitmap) },
                        ),
                    )
                }
            entry.usage.retainCache()
            entry
        }

    fun allowIdleReclamation(entry: Entry) = synchronized(lock) { entry.usage.unpinIfUnused() }

    fun borrowUnmanaged(entry: Entry): Boolean = synchronized(lock) { entry.usage.borrowUnmanaged() }

    fun borrowUnmanaged(bitmap: ImageBitmap): Boolean {
        return synchronized(lock) {
            val id = OhosPurgeableImageMemory.backend?.identity?.invoke(bitmap) ?: return true
            entries[id]?.usage?.borrowUnmanaged() ?: true
        }
    }

    fun acquire(entry: Entry): OhosCachedImageLease? {
        // Called while the LRU lock still protects the cache's backing reference.
        OhosNoCopyImageBitmapPins.pinDisplayBitmap(entry.bitmap)
        val acquired = synchronized(lock) { entry.usage.acquire() }
        if (!acquired) {
            OhosNoCopyImageBitmapPins.unpinDisplayBitmap(entry.bitmap)
            return null
        }
        return OhosCachedImageLease(entry.bitmap) {
            synchronized(lock) {
                entry.usage.release()
                removeUnused(entry)
            }
            OhosNoCopyImageBitmapPins.unpinDisplayBitmap(entry.bitmap)
        }
    }

    fun releaseCache(entry: Entry) =
        synchronized(lock) {
            entry.usage.releaseCache()
            removeUnused(entry)
        }

    private fun removeUnused(entry: Entry) {
        if (entry.usage.cacheReferences == 0 && entry.usage.activeUses == 0) {
            entries.remove(entry.id)
        }
    }
}
