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
import org.jetbrains.skiko.currentNanoTime

/**
 * Cache with weak keys.
 */
internal expect class WeakKeysCache<K : Any, V: Any>()  {
    fun getOrPut(key: K, loader: (K) -> V): V

    /**
     * Drops every entry, releasing the values as soon as no other reference keeps them alive.
     *
     * Weak keys alone are not enough for caches whose values own unmanaged native memory: an entry
     * only disappears after its key has been collected and a maintenance sweep runs, which may
     * never happen for a low-traffic cache. Callers that know the owning scope is gone (hide,
     * dispose) must clear explicitly.
     */
    fun clear()
}

/**
 * Cache with expiring entries after `expireAfter` after last access.
 */
internal class ExpireAfterAccessCache<K, V>(
    val expireAfterNanos: Long,
    val currentNanos: () -> Long = ::currentNanoTime
) {
    internal val map = HashMap<K, V>()
    internal val accessTime = LinkedHashMap<K, Long>()
    private val lock = makeSynchronizedObject()

    fun getOrPut(key: K, loader: (K) -> V): V = synchronized(lock) {
        accessTime.remove(key)
        return@synchronized map.getOrPut(key) {
            loader(key)
        }.also {
            val now = currentNanos()
            accessTime[key] = now
            checkEvicted(now)
        }
    }

    private fun checkEvicted(now: Long) {
        val expireTime = now - expireAfterNanos
        val iterator = accessTime.entries.iterator()
        for (entry in iterator) {
            if (entry.value < expireTime) {
                map.remove(entry.key)
                iterator.remove()
            } else break
        }
    }

    fun clearAll() = synchronized(lock) {
        map.clear()
        accessTime.clear()
    }
}
