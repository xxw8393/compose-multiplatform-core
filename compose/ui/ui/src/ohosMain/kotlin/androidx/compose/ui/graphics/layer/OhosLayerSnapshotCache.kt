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

package androidx.compose.ui.graphics.layer

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.InternalComposeUiApi
import org.jetbrains.skia.Image

/**
 * OHOS implementation of [LayerSnapshotCache], backing entries with [OhosOffscreenSnapshotBudget].
 * Set [LayerSnapshotCacheHolder.cache] to an instance of this (e.g. when the Compose container
 * is created) to enable offscreen layer snapshot caching. Configure [OhosOffscreenSnapshotBudget.maxSizeBytes]
 * to control the budget (0 = disabled).
 */
@OptIn(InternalComposeUiApi::class, InternalComposeApi::class)
@InternalComposeUiApi
internal class OhosLayerSnapshotCache : LayerSnapshotCache {
    private val keyToEntry = mutableMapOf<Any, OhosEntry>()
    private val entryToKey = mutableMapOf<OhosEntry, Any>()

    private class OhosEntry(val budgetEntry: OhosOffscreenSnapshotBudget.Entry) : LayerSnapshotCacheEntry

    override fun get(key: Any): LayerSnapshotCacheEntry? = keyToEntry[key]

    override fun put(key: Any, image: Image, widthPx: Int, heightPx: Int): LayerSnapshotCacheEntry {
        keyToEntry.remove(key)?.let { replacedEntry ->
            entryToKey.remove(replacedEntry)
            OhosOffscreenSnapshotBudget.release(replacedEntry.budgetEntry)
        }
        val budgetEntry = OhosOffscreenSnapshotBudget.register(image, widthPx, heightPx)
        val entry = OhosEntry(budgetEntry)
        keyToEntry[key] = entry
        entryToKey[entry] = key
        return entry
    }

    override fun release(entry: LayerSnapshotCacheEntry) {
        val ohosEntry = entry as? OhosEntry ?: return
        val key = entryToKey.remove(ohosEntry)
        if (key != null) keyToEntry.remove(key)
        OhosOffscreenSnapshotBudget.release(ohosEntry.budgetEntry)
    }

    override fun use(entry: LayerSnapshotCacheEntry, block: (Image) -> Unit): Boolean {
        val ohosEntry = entry as? OhosEntry ?: return false
        val result = OhosOffscreenSnapshotBudget.use(ohosEntry.budgetEntry) { image ->
            block(image)
        }
        return result != null
    }

    fun clearAll() {
        keyToEntry.values.forEach { OhosOffscreenSnapshotBudget.release(it.budgetEntry) }
        keyToEntry.clear()
        entryToKey.clear()
    }

    fun pruneReleasedEntries(): Int {
        val releasedEntries = entryToKey.keys.filter { it.budgetEntry.imageOrNull == null }
        releasedEntries.forEach { entry ->
            entryToKey.remove(entry)?.let(keyToEntry::remove)
        }
        return releasedEntries.size
    }

    val entryCount: Int
        get() = keyToEntry.size
}
