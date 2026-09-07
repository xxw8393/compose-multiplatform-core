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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal data class OhosCachePressure<K>(val key: K, val epoch: Long, val sequence: Long)

internal fun OhosCachePressure<OhosPainterDecodeKey>.isRelevantTo(
    request: OhosPainterRequest,
    cacheEpoch: Long,
): Boolean =
    epoch == cacheEpoch &&
        key.resourceManagerGeneration == request.decodeKey.resourceManagerGeneration &&
        key.options == request.decodeKey.options

/**
 * Remembers bounded publication receipts, never Bitmaps. A miss after publication means that
 * asynchronous warming did not retain this frame. Load that request synchronously to make progress.
 * This is not an admission budget: encountering a new path or size never rejects a request.
 */
internal class OhosPainterCachePolicy<K : Any>(private val maxEntries: Int = 16) {
    private data class Receipt(val epoch: Long, var consumed: Boolean = false)

    private val lock = platformLockObject()
    private val receipts = LinkedHashMap<K, Receipt>()
    private var sequence = 0L
    private val pressureState = MutableStateFlow<OhosCachePressure<K>?>(null)
    val pressure: StateFlow<OhosCachePressure<K>?>
        get() = pressureState

    // A cancelled producer may never publish. Reuse the call-site progress signal, without a
    // receipt.
    fun onQueueCapacityEviction(key: K, epoch: Long) {
        synchronized(lock) { pressureState.value = OhosCachePressure(key, epoch, ++sequence) }
    }

    fun published(key: K, epoch: Long, result: OhosImageCachePutResult) {
        if (
            result != OhosImageCachePutResult.Stored &&
                result != OhosImageCachePutResult.RejectedTooLarge
        )
            return
        synchronized(lock) {
            receipts.remove(key)
            receipts[key] = Receipt(epoch)
            var unconsumedOverflow = false
            while (receipts.size > maxEntries.coerceAtLeast(1)) {
                val oldest = receipts.entries.first()
                unconsumedOverflow =
                    unconsumedOverflow || (oldest.value.epoch == epoch && !oldest.value.consumed)
                receipts.remove(oldest.key)
            }
            // A call-site collector survives resource-keyed waiter cancellation. Overflow also
            // guarantees progress for a slow animation larger than our bounded receipt window.
            if (result == OhosImageCachePutResult.RejectedTooLarge || unconsumedOverflow) {
                pressureState.value = OhosCachePressure(key, epoch, ++sequence)
            }
        }
    }

    fun consumed(key: K, epoch: Long) =
        synchronized(lock) { receipts[key]?.takeIf { it.epoch == epoch }?.consumed = true }

    fun requiresSynchronousLoadOnMiss(key: K, epoch: Long): Boolean =
        synchronized(lock) { receipts[key]?.epoch == epoch }

    internal fun receiptCountForTest(): Int = synchronized(lock) { receipts.size }
}
