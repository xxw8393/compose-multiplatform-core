/*
 * Copyright 2023 The Android Open Source Project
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

package androidx.compose.ui.text

import androidx.compose.ui.text.platform.makeSynchronizedObject
import androidx.compose.ui.text.platform.synchronized
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

internal actual class WeakKeysCache<K : Any, V: Any> {
    // Keep lookup semantics separate from bounded maintenance of the weak keys.
    private val cache = HashMap<Key<K>, Entry<K, V>>()
    private val probes = ArrayList<Entry<K, V>>()
    private var operationsSinceClean = 0
    private var scanCursor = 0
    private var sweepLimit = 0
    private var intervalShift = 0
    private var windowBatches = 0
    private var windowChecked = 0
    private var windowRemoved = 0
    private var backoffSize = 0
    private var intervalSize = -1
    private var baseInterval = 1024
    private val lock = makeSynchronizedObject()

    actual fun getOrPut(key: K, loader: (K) -> V): V = synchronized(lock) {
        val size = probes.size
        if (size > 0 && ++operationsSinceClean >= effectiveInterval(size)) {
            clean()
            operationsSinceClean = 0
        }
        val lookup = Key(key)
        val cached = cache[lookup]?.value
        if (cached != null) return@synchronized cached

        val value = loader(key)
        // The loader may re-enter the cache. Like getOrPut, the outer put wins.
        // A null value must also run the loader again without duplicating the probe.
        val existing = cache[lookup]
        if (existing != null) {
            existing.value = value
        } else {
            val entry = Entry(lookup, value)
            probes.add(entry)
            try {
                cache[lookup] = entry
            } catch (failure: Throwable) {
                probes.removeAt(probes.lastIndex)
                throw failure
            }
        }
        value
    }

    actual fun clear() = synchronized(lock) {
        cache.clear()
        probes.clear()
        // Maintenance cursors index into `probes`, so they have to restart with it.
        operationsSinceClean = 0
        scanCursor = 0
        sweepLimit = 0
        windowBatches = 0
        windowChecked = 0
        windowRemoved = 0
        backoffSize = 0
        intervalSize = -1
    }

    private fun effectiveInterval(size: Int): Int {
        if (size != intervalSize) {
            intervalSize = size
            // B = 8, D = 1024: ceil(min(B, N) * D / N), without Int overflow.
            baseInterval = ((minOf(8, size).toLong() * 1024 + size - 1) / size).toInt()
        }
        // Growth cancels low-yield backoff. Keep the anchor from entering backoff.
        if (intervalShift > 0 &&
            size.toLong() >= backoffSize.toLong() + maxOf(8, backoffSize / 4)
        ) {
            intervalShift = 0
            resetWindow()
        }
        val scaled = if (intervalShift > 0) {
            baseInterval shl intervalShift
        } else {
            baseInterval shr -intervalShift
        }
        return scaled.coerceIn(1, 1024)
    }

    private fun resetWindow() {
        windowBatches = 0
        windowChecked = 0
        windowRemoved = 0
    }

    private fun observeBatch(checked: Int, removed: Int) {
        if (checked == 0) return
        windowBatches++
        windowChecked += checked
        windowRemoved += removed
        if (removed > 0 && intervalShift > 0) intervalShift = 0
        // Above 25% dead: shorten the NEXT interval, never extend this batch.
        if (removed * 4 > checked) {
            intervalShift = (intervalShift - 1).coerceAtLeast(-3)
            resetWindow()
        } else if (windowBatches >= 4) {
            // At most 5% dead across four batches, with no deletion in the last one.
            if (removed == 0 && windowRemoved * 20 <= windowChecked) {
                val nextShift = (intervalShift + 1).coerceAtMost(1)
                if (intervalShift <= 0 && nextShift > 0) backoffSize = probes.size
                intervalShift = nextShift
            }
            resetWindow()
        }
    }

    private fun clean() {
        val sizeBefore = probes.size
        val count = minOf(8, sizeBefore)
        var checked = 0
        while (checked < count && probes.isNotEmpty()) {
            checked++
            if (scanCursor >= sweepLimit) {
                scanCursor = 0
                // Appending entries must not keep extending an unfinished sweep.
                sweepLimit = probes.size
            }
            val index = scanCursor
            val entry = probes[index]
            if (!entry.key.isAvailable) {
                check(cache.remove(entry.key) === entry)
                val lastIndex = probes.lastIndex
                val last = probes.removeAt(lastIndex)
                if (index < probes.size) probes[index] = last
                if (lastIndex < sweepLimit) {
                    // The moved tail was pending: check it at this position next.
                    sweepLimit--
                } else {
                    // The moved tail was appended during this sweep: defer it.
                    scanCursor++
                }
            } else {
                scanCursor++
            }
        }
        observeBatch(checked, sizeBefore - probes.size)
    }

    private class Entry<K : Any, V>(val key: Key<K>, var value: V)

    @OptIn(ExperimentalNativeApi::class)
    internal class Key<K : Any>(key: K) {
        private val ref = WeakReference(key)
        private val hash: Int = key.hashCode()

        val isAvailable get() = ref.value != null

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other == null) return false
            other as Key<*>
            val a = ref.get()
            val b = other.ref.get()
            if (a == null || b == null) {
                // If either side is cleared, they should not be considered equal
                return false
            }
            return a == b
        }

        override fun hashCode(): Int = hash
    }
}
