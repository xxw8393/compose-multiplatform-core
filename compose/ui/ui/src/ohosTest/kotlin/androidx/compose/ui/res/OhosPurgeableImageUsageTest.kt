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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OhosPurgeableImageUsageTest {
    private class NativePixels {
        val calls = mutableListOf<String>()
        var pinSucceeds = true
        var unpinSucceeds = true
        var exclusive = true
        val usage =
            OhosPurgeableImageUsage(
                pin = {
                    calls.add("pin")
                    pinSucceeds
                },
                unpin = {
                    calls.add("unpin")
                    unpinSucceeds
                },
                hasExclusiveNativeReference = { exclusive },
            )
    }

    @Test
    fun sharedUsersKeepPixelsPinnedUntilTheLastRelease() {
        val pixels = NativePixels()
        pixels.usage.retainCache()
        assertTrue(pixels.usage.acquire())
        assertTrue(pixels.usage.acquire())
        pixels.usage.release()
        assertTrue(pixels.calls.isEmpty())
        pixels.usage.release()
        assertEquals(listOf("unpin"), pixels.calls)
        assertEquals(1, pixels.usage.cacheReferences)
    }

    @Test
    fun idleCachedImageIsPinnedBeforeAcquireReturns() {
        val pixels = NativePixels()
        pixels.usage.retainCache()
        assertTrue(pixels.usage.unpinIfUnused())
        assertTrue(pixels.usage.acquire())
        assertTrue(pixels.usage.pinned)
        assertEquals(listOf("unpin", "pin"), pixels.calls)
    }

    @Test
    fun failedPinDoesNotHandOutAUse() {
        val pixels = NativePixels()
        pixels.usage.retainCache()
        pixels.usage.unpinIfUnused()
        pixels.pinSucceeds = false
        assertFalse(pixels.usage.acquire())
        assertEquals(0, pixels.usage.activeUses)
        assertFalse(pixels.usage.pinned)
        pixels.pinSucceeds = true
        assertTrue(pixels.usage.acquire())
    }

    @Test
    fun failedUnpinKeepsTheSuccessfulPinnedState() {
        val pixels = NativePixels()
        pixels.usage.retainCache()
        pixels.unpinSucceeds = false
        assertFalse(pixels.usage.unpinIfUnused())
        assertTrue(pixels.usage.pinned)
        pixels.unpinSucceeds = true
        assertTrue(pixels.usage.unpinIfUnused())
    }

    @Test
    fun nativeShaderOrPictureReferencePreventsIdleUnpin() {
        val pixels = NativePixels()
        pixels.usage.retainCache()
        pixels.usage.acquire()
        pixels.exclusive = false
        pixels.usage.release()
        assertTrue(pixels.calls.isEmpty())
        assertTrue(pixels.usage.pinned)
    }

    @Test
    fun rawBorrowPermanentlyKeepsThisEntryPinned() {
        val pixels = NativePixels()
        pixels.usage.retainCache()
        pixels.usage.unpinIfUnused()
        assertTrue(pixels.usage.borrowUnmanaged())
        pixels.usage.acquire()
        pixels.usage.release()
        assertEquals(listOf("unpin", "pin"), pixels.calls)
        assertTrue(pixels.usage.pinned)
    }

    @Test
    fun removingCacheEntryDoesNotUnpinAnActiveUse() {
        val pixels = NativePixels()
        pixels.usage.retainCache()
        pixels.usage.acquire()
        pixels.usage.releaseCache()
        pixels.usage.release()
        assertTrue(pixels.calls.isEmpty())
        assertEquals(0, pixels.usage.activeUses)
    }

    @Test
    fun multipleCacheKeysShareOneProtectionState() {
        val pixels = NativePixels()
        repeat(2) { pixels.usage.retainCache() }
        pixels.usage.acquire()
        pixels.usage.releaseCache()
        pixels.usage.release()
        assertEquals(listOf("unpin"), pixels.calls)
        assertTrue(pixels.usage.acquire())
        assertEquals(listOf("unpin", "pin"), pixels.calls)
    }
}
