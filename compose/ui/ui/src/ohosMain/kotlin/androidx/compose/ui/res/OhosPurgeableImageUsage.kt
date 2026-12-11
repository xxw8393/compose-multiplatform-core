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

/** Image-use state. The owning cache serializes every call, including the native transitions. */
internal class OhosPurgeableImageUsage(
    private val pin: () -> Boolean,
    private val unpin: () -> Boolean,
    private val hasExclusiveNativeReference: () -> Boolean,
) {
    var cacheReferences = 0
        private set

    var activeUses = 0
        private set

    var pinned = true
        private set

    private var unmanaged = false

    fun retainCache() {
        cacheReferences++
    }

    fun releaseCache() {
        check(cacheReferences > 0)
        cacheReferences--
    }

    fun acquire(): Boolean {
        if (!ensurePinned()) return false
        activeUses++
        return true
    }

    fun release() {
        check(activeUses > 0)
        activeUses--
        unpinIfUnused()
    }

    fun borrowUnmanaged(): Boolean {
        unmanaged = true
        return ensurePinned()
    }

    fun unpinIfUnused(): Boolean {
        if (!pinned) return true
        val hasActiveUse = activeUses != 0 || unmanaged
        val cacheIsSoleOwner = cacheReferences > 0 && !hasActiveUse
        val canReclaim = cacheIsSoleOwner && hasExclusiveNativeReference()
        val released = canReclaim && unpin()
        if (released) pinned = false
        return released
    }

    private fun ensurePinned(): Boolean {
        if (!pinned && pin()) pinned = true
        return pinned
    }
}
