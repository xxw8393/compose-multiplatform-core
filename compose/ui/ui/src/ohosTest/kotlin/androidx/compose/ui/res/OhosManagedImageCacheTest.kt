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

import androidx.compose.ui.graphics.ImageBitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val TEST_CACHE_SIZE_BYTES = 1024L

class OhosManagedImageCacheTest {
    private fun withCache(test: (MutableList<String>) -> Unit) {
        val backend = OhosPurgeableImageMemory.backend
        val size = OhosImageCache.snapshot().maxSizeBytes
        val calls = mutableListOf<String>()
        OhosImageCache.setMaxSize(TEST_CACHE_SIZE_BYTES)
        OhosPurgeableImageMemory.backend =
            OhosPurgeableImageBackend(
                identity = { it },
                pin = {
                    calls.add("pin")
                    true
                },
                unpin = {
                    calls.add("unpin")
                    true
                },
                hasExclusiveNativeReference = { true },
            )
        try {
            test(calls)
        } finally {
            OhosImageCache.setMaxSize(size)
            OhosPurgeableImageMemory.backend = backend
        }
    }

    @Test
    fun cacheHitPinsAndTheFinalUseUnpinsWithoutEviction() =
        withCache { calls ->
            assertTrue(OhosImageCache.putManaged("image", ImageBitmap(1, 1)))
            val first = assertNotNull(OhosImageCache.acquire("image"))
            val second = assertNotNull(OhosImageCache.acquire("image"))
            calls.clear()
            first.close()
            assertTrue(calls.isEmpty())
            second.close()
            assertEquals(listOf("unpin"), calls)
            val again = assertNotNull(OhosImageCache.acquire("image"))
            assertEquals(listOf("unpin", "pin"), calls)
            again.close()
        }

    @Test
    fun rawGetDisablesReclamationForManagedAliases() =
        withCache { calls ->
            val bitmap = ImageBitmap(1, 1)
            assertTrue(OhosImageCache.putManaged("a", bitmap))
            assertTrue(OhosImageCache.putManaged("b", bitmap))
            assertSame(bitmap, OhosImageCache.get("a"))
            calls.clear()
            val lease = assertNotNull(OhosImageCache.acquire("b"))
            lease.close()
            assertTrue(calls.isEmpty())
        }

    @Test
    fun rawPutPinsAnExistingManagedImage() =
        withCache { calls ->
            val bitmap = ImageBitmap(1, 1)
            assertTrue(OhosImageCache.putManaged("managed", bitmap))
            calls.clear()
            OhosImageCache.put("raw", bitmap)
            assertEquals(listOf("pin"), calls)
            val lease = assertNotNull(OhosImageCache.acquire("managed"))
            lease.close()
            assertEquals(listOf("pin"), calls)
        }

    @Test
    fun cacheDoesNotUpgradeAnExistingRawEntry() =
        withCache { _ ->
            val bitmap = ImageBitmap(1, 1)
            OhosImageCache.put("raw", bitmap)
            assertFalse(OhosImageCache.putManaged("raw", bitmap))
            assertNull(OhosImageCache.acquire("raw"))
        }

    @Test
    fun failedRestoreReturnsNoLeaseAndCanRetry() =
        withCache { _ ->
            var succeeds = false
            OhosPurgeableImageMemory.backend =
                OhosPurgeableImageMemory.backend!!.copy(pin = { succeeds })
            assertTrue(OhosImageCache.putManaged("image", ImageBitmap(1, 1)))
            assertNull(OhosImageCache.acquire("image"))
            succeeds = true
            assertNotNull(OhosImageCache.acquire("image")).close()
        }
}
