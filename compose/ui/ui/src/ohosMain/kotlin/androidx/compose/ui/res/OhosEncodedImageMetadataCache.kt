/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.res

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized

internal data class OhosEncodedImageMetadata(val width: Int, val height: Int)

private data class OhosEncodedImageMetadataKey(
    val resourceManagerGeneration: Long,
    val normalizedRawFilePath: String,
)

/** Small manager-aware cache for encoded dimensions. No pixel/native buffers are retained here. */
internal object OhosEncodedImageMetadataCache {
    private const val MAX_ENTRIES = 256

    private val lock = platformLockObject()
    private val entries = LinkedHashMap<OhosEncodedImageMetadataKey, OhosEncodedImageMetadata>()

    fun getOrLoad(
        resourceManagerGeneration: Long,
        normalizedRawFilePath: String,
        load: () -> Pair<Int, Int>?,
    ): OhosEncodedImageMetadata? =
        synchronized(lock) {
            val key =
                OhosEncodedImageMetadataKey(
                    resourceManagerGeneration = resourceManagerGeneration,
                    normalizedRawFilePath = normalizedRawFilePath,
                )
            entries.remove(key)?.let { cached ->
                entries[key] = cached
                return@synchronized cached
            }
            val loaded =
                load()?.let { (width, height) ->
                    if (width > 0 && height > 0) OhosEncodedImageMetadata(width, height) else null
                } ?: return@synchronized null
            entries[key] = loaded
            while (entries.size > MAX_ENTRIES) {
                val iterator = entries.entries.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            loaded
        }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    internal fun sizeForTest(): Int = synchronized(lock) { entries.size }
}
