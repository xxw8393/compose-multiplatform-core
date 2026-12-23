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

// Serialize display changes and external reads without allocating a native lock per image.
private val pixelAccessLock = platformLockObject()

/** Drawing roots share the native protection of one decoded image. */
internal class OhosPurgeableImageUsage(
    private val pin: () -> Boolean,
    private val unpin: () -> Boolean,
    private val hasExclusiveNativeReference: () -> Boolean,
) {
    var displayRootCount = 0
        private set

    var pinned = true
        private set

    private var hasExternalUse = false

    init {
        // A prefetched image may never be drawn. Release the initial pin before publication.
        unpinIfUnused()
    }

    fun acquireDisplay(): Boolean =
        synchronized(pixelAccessLock) {
            if (!ensurePinned()) return@synchronized false
            displayRootCount++
            true
        }

    fun releaseDisplay(allowReclaim: Boolean) {
        synchronized(pixelAccessLock) {
            check(displayRootCount > 0)
            displayRootCount--
            if (allowReclaim) unpinIfUnused()
        }
    }

    fun beforeExternalUse(): Boolean =
        synchronized(pixelAccessLock) {
            // A shader or pixel view can outlive the last displayed frame.
            if (!ensurePinned()) return@synchronized false
            hasExternalUse = true
            true
        }

    private fun unpinIfUnused() {
        if (!pinned || displayRootCount != 0 || hasExternalUse) return
        if (hasExclusiveNativeReference() && unpin()) pinned = false
    }

    private fun ensurePinned(): Boolean {
        if (!pinned && pin()) pinned = true
        return pinned
    }
}
