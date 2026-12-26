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

package androidx.compose.ui.platform

/**
 * Simple byte-budgeted LRU cache reusable across:
 * - Downsampled image bitmaps (#8)
 * - Tiered paragraph / text style caches (#9)
 * - Complex vector rasterization caches (#26)
 */
internal class OhosByteBudgetLruCache<K, V>(
    private val maxBytes: Long,
    private val sizeOf: (K, V) -> Long,
    private val onEvict: ((K, V) -> Unit)? = null
) {
    private val map = LinkedHashMap<K, V>(16, 0.75f, accessOrder = true)

    var currentBytes: Long = 0L
        private set
    var hitCount: Long = 0L
        private set
    var missCount: Long = 0L
        private set
    var evictionCount: Long = 0L
        private set

    fun get(key: K): V? {
        val value = map[key]
        if (value != null) {
            hitCount++
        } else {
            missCount++
        }
        return value
    }

    fun put(key: K, value: V) {
        val entryBytes = sizeOf(key, value).coerceAtLeast(0L)
        remove(key)
        map[key] = value
        currentBytes += entryBytes
        trimToSize(maxBytes)
    }

    fun remove(key: K): V? {
        val removed = map.remove(key) ?: return null
        currentBytes = (currentBytes - sizeOf(key, removed)).coerceAtLeast(0L)
        return removed
    }

    /** Trims oldest entries until [currentBytes] <= [targetBytes]. */
    fun trimToSize(targetBytes: Long) {
        val iterator = map.entries.iterator()
        while (currentBytes > targetBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            val bytes = sizeOf(eldest.key, eldest.value).coerceAtLeast(0L)
            iterator.remove()
            currentBytes = (currentBytes - bytes).coerceAtLeast(0L)
            evictionCount++
            onEvict?.invoke(eldest.key, eldest.value)
        }
    }

    fun clear() = trimToSize(0L)

    /** Helper for computing integer downsample factor from source to target display size (#8). */
    companion object {
        fun computeSampleSize(
            srcWidth: Int,
            srcHeight: Int,
            targetWidth: Int,
            targetHeight: Int
        ): Int {
            if (targetWidth <= 0 || targetHeight <= 0) return 1
            var sampleSize = 1
            while (
                (srcHeight / (sampleSize * 2)) >= targetHeight &&
                (srcWidth / (sampleSize * 2)) >= targetWidth
            ) {
                sampleSize *= 2
            }
            return sampleSize
        }
    }
}
