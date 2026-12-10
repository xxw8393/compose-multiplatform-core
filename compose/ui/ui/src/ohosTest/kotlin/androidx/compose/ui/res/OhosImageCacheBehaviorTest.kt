/*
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

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OhosImageCacheBehaviorTest {
    @Test
    fun trimDoesNotInvalidateDisplayedImageButConfigurationStillDoes() {
        OhosImageCache.setMaxSize(1024L)
        Snapshot.sendApplyNotifications()
        val observer = SnapshotStateObserver { it() }
        var invalidations = 0
        observer.start()
        try {
            observer.observeReads(Unit, { invalidations++ }) { OhosImageCache.snapshot() }
            val before = OhosImageCache.snapshot()
            OhosImageCache.clear() // Same entry point used by the low-memory callback.
            Snapshot.sendApplyNotifications()
            assertEquals(0, invalidations)
            assertNotEquals(before.epoch, OhosImageCache.snapshot().epoch)
            assertEquals(
                before.configurationGeneration,
                OhosImageCache.snapshot().configurationGeneration,
            )
            OhosImageCache.setMaxSize(0L)
            Snapshot.sendApplyNotifications()
            assertEquals(1, invalidations)
        } finally {
            observer.stop()
            observer.clear()
        }
    }

    @Test
    fun cacheIdentityIncludesDecoderChoicesButNotScheduling() {
        val config = OhosImageLoadConfig.snapshot()
        fun key(options: OhosImageDecodeConfigSnapshot) =
            buildDecodedBitmapCacheKey("image", 128, 128, null, options.decodeSizeBucketPx, options)
        assertNotEquals(key(config), key(config.copy(nativeDmaEnabled = !config.nativeDmaEnabled)))
        assertNotEquals(
            key(config),
            key(config.copy(skiaEncodedNoCopyEnabled = !config.skiaEncodedNoCopyEnabled)),
        )
        assertEquals(
            key(config),
            key(config.copy(decodeOnBackgroundThread = !config.decodeOnBackgroundThread)),
        )
    }

    @AfterTest
    fun disableCache() {
        OhosImageCache.setMaxSize(0L)
        OhosEncodedImageMetadataCache.clear()
    }

    @Test
    fun putReportsOversizedBitmap() {
        OhosImageCache.setMaxSize(3L)
        val snapshot = OhosImageCache.snapshot()

        assertEquals(
            OhosImageCachePutResult.RejectedTooLarge,
            OhosImageCache.putIfCurrentEpoch("too-large", ImageBitmap(1, 1), snapshot.epoch),
        )
        assertNull(OhosImageCache.get("too-large"))
    }

    @Test
    fun clearRejectsOldProducerEpoch() {
        OhosImageCache.setMaxSize(1024L)
        val oldSnapshot = OhosImageCache.snapshot()
        OhosImageCache.clear()

        assertEquals(
            OhosImageCachePutResult.RejectedStaleEpoch,
            OhosImageCache.putIfCurrentEpoch("stale", ImageBitmap(1, 1), oldSnapshot.epoch),
        )
        assertNull(OhosImageCache.get("stale"))
    }

    @Test
    fun currentEpochStoresBitmap() {
        OhosImageCache.setMaxSize(1024L)
        val snapshot = OhosImageCache.snapshot()
        val bitmap = ImageBitmap(1, 1)

        assertEquals(
            OhosImageCachePutResult.Stored,
            OhosImageCache.putIfCurrentEpoch("current", bitmap, snapshot.epoch),
        )
        assertSame(bitmap, OhosImageCache.get("current"))
    }

    @Test
    fun markDisposedOnMatchingKey_enablesRecentWindowEviction() {
        val prevEnabled = OhosImageCache.recentWindowEvictionEnabled
        val prevWindowMs = OhosImageCache.recentWindowMs
        try {
            OhosImageCache.setMaxSize(1024L)
            OhosImageCache.recentWindowEvictionEnabled = true
            OhosImageCache.recentWindowMs = 1L

            val putKey =
                buildSessionAwareDecodedBitmapCacheKey(
                    sourceKey = "path_rawfile/photo.jpg",
                    cacheOwnerKey = "controller",
                    targetWidthPx = 200,
                    targetHeightPx = 120,
                    contentScale = null,
                    targetSizeDecodeEnabled = false,
                    directContextGeneration = 0,
                )
            val mismatchedLeaveKey =
                buildSessionAwareDecodedBitmapCacheKey(
                    sourceKey = "path_rawfile/photo.jpg",
                    cacheOwnerKey = "controller",
                    targetWidthPx = 200,
                    targetHeightPx = 120,
                    contentScale = null,
                    targetSizeDecodeEnabled = true,
                    directContextGeneration = 0,
                )
            assertNotEquals(putKey, mismatchedLeaveKey)

            val bitmap = ImageBitmap(1, 1)
            assertEquals(
                OhosImageCachePutResult.Stored,
                OhosImageCache.putIfCurrentEpoch(putKey, bitmap, OhosImageCache.snapshot().epoch),
            )

            // Leave with the wrong @targetDecode bit never stamps the real entry.
            OhosImageCache.markDisposed(mismatchedLeaveKey, disposedAtNanos = 1L)
            OhosImageCache.evictStaleRecent(nowNanos = 10_000_000L)
            assertSame(bitmap, OhosImageCache.get(putKey))

            // Matching leave key stamps disposed time → recent trim removes the entry.
            OhosImageCache.markDisposed(putKey, disposedAtNanos = 1L)
            OhosImageCache.evictStaleRecent(nowNanos = 10_000_000L)
            assertNull(OhosImageCache.get(putKey))
        } finally {
            OhosImageCache.recentWindowEvictionEnabled = prevEnabled
            OhosImageCache.recentWindowMs = prevWindowMs
            OhosImageCache.setMaxSize(0L)
        }
    }

    @Test
    fun evictAllDisposedEntries_dropsDisposedPinsImmediately() {
        val prevEnabled = OhosImageCache.recentWindowEvictionEnabled
        val prevWindowMs = OhosImageCache.recentWindowMs
        try {
            OhosImageCache.setMaxSize(1024L)
            OhosImageCache.recentWindowEvictionEnabled = true
            // Keep recent window large so only evictAllDisposed (not time) should remove entries.
            OhosImageCache.recentWindowMs = 60_000L

            val a = ImageBitmap(1, 1)
            val b = ImageBitmap(1, 1)
            val live = ImageBitmap(1, 1)
            assertEquals(
                OhosImageCachePutResult.Stored,
                OhosImageCache.putIfCurrentEpoch("a", a, OhosImageCache.snapshot().epoch),
            )
            assertEquals(
                OhosImageCachePutResult.Stored,
                OhosImageCache.putIfCurrentEpoch("b", b, OhosImageCache.snapshot().epoch),
            )
            assertEquals(
                OhosImageCachePutResult.Stored,
                OhosImageCache.putIfCurrentEpoch("live", live, OhosImageCache.snapshot().epoch),
            )
            assertTrue(OhosNoCopyImageBitmapPins.isPinned(a))
            assertTrue(OhosNoCopyImageBitmapPins.isPinned(b))
            assertTrue(OhosNoCopyImageBitmapPins.isPinned(live))
            val pinsBefore = OhosNoCopyImageBitmapPins.pinnedBitmapCount()
            assertTrue(pinsBefore >= 3)

            OhosImageCache.markDisposed("a", disposedAtNanos = 1L)
            OhosImageCache.markDisposed("b", disposedAtNanos = 2L)
            // Within recent window: stale trim must not remove yet.
            // Do not get() disposed keys here — a hit clears lastDisposedAtNanos.
            OhosImageCache.evictStaleRecent(nowNanos = 3L)

            val removed = OhosImageCache.evictAllDisposedEntries()
            assertEquals(2, removed)
            assertNull(OhosImageCache.get("a"))
            assertNull(OhosImageCache.get("b"))
            assertSame(live, OhosImageCache.get("live"))
            assertFalse(OhosNoCopyImageBitmapPins.isPinned(a))
            assertFalse(OhosNoCopyImageBitmapPins.isPinned(b))
            assertTrue(OhosNoCopyImageBitmapPins.isPinned(live))
            assertEquals(pinsBefore - 2, OhosNoCopyImageBitmapPins.pinnedBitmapCount())
        } finally {
            OhosImageCache.recentWindowEvictionEnabled = prevEnabled
            OhosImageCache.recentWindowMs = prevWindowMs
            OhosImageCache.clear()
            OhosImageCache.setMaxSize(0L)
        }
    }

    @Test
    fun metadataCacheUsesManagerGenerationAndPath() {
        OhosEncodedImageMetadataCache.clear()
        var loads = 0
        val first =
            OhosEncodedImageMetadataCache.getOrLoad(1L, "frame.png") {
                loads++
                10 to 20
            }
        val same =
            OhosEncodedImageMetadataCache.getOrLoad(1L, "frame.png") {
                loads++
                30 to 40
            }
        val newManager =
            OhosEncodedImageMetadataCache.getOrLoad(2L, "frame.png") {
                loads++
                30 to 40
            }

        assertSame(first, same)
        assertEquals(OhosEncodedImageMetadata(30, 40), newManager)
        assertEquals(2, loads)
    }
}
