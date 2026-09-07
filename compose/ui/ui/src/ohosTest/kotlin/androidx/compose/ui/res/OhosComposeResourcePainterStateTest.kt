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

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OhosComposeResourcePainterStateTest {
    @Test
    fun cachedCommitNotifiesSnapshotReadersWithoutReplacingPainter() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val first = request("a", targetSize = 10)
        painter.commitIfCurrent(painter.beginRequest(first), ImageBitmap(1, 1))
        Snapshot.sendApplyNotifications()
        val observer = SnapshotStateObserver { it() }
        var invalidations = 0
        observer.start()
        try {
            observer.observeReads(Unit, { invalidations++ }) { painter.currentBitmap }
            val next = request("b", targetSize = 10)
            val bitmap = ImageBitmap(2, 2)
            val token = painter.beginRequest(next)
            painter.commitIfCurrent(token, bitmap)
            Snapshot.sendApplyNotifications()
            assertEquals(1, invalidations)
            assertSame(bitmap, painter.currentBitmap)
            assertTrue(painter.isReadyFor(next))

            observer.observeReads(Unit, { invalidations++ }) { painter.currentBitmap }
            painter.commitIfCurrent(token, bitmap)
            Snapshot.sendApplyNotifications()
            assertEquals(1, invalidations) // Equal presentation does not schedule another draw.
        } finally {
            observer.stop()
            observer.clear()
        }
    }

    @Test
    fun loadingReplacementKeepsPreviousAtomicFrame() {
        val first = ImageBitmap(1, 1)
        val second = ImageBitmap(2, 2)
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val requestA = request("a", targetSize = 10, intrinsicSize = Size(10f, 20f))
        val tokenA = painter.beginRequest(requestA)

        assertTrue(painter.commitIfCurrent(tokenA, first))
        val requestB = request("b", targetSize = 20, intrinsicSize = Size(30f, 40f))
        val tokenB = painter.beginRequest(requestB)

        assertSame(first, painter.currentBitmap)
        assertEquals(Size(10f, 20f), painter.intrinsicSize)
        assertTrue(painter.commitIfCurrent(tokenB, second))
        assertSame(second, painter.currentBitmap)
        assertEquals(Size(30f, 40f), painter.intrinsicSize)
        assertEquals(requestB.sourceIdentity, painter.presentedFrame?.sourceIdentity)
    }

    @Test
    fun lateResultCannotOverwriteNewerRequest() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val tokenA = painter.beginRequest(request("a", targetSize = 10))
        val tokenB = painter.beginRequest(request("b", targetSize = 20))
        val bitmapA = ImageBitmap(1, 1)
        val bitmapB = ImageBitmap(2, 2)

        assertTrue(painter.commitIfCurrent(tokenB, bitmapB))
        assertFalse(painter.commitIfCurrent(tokenA, bitmapA))
        assertSame(bitmapB, painter.currentBitmap)
    }

    @Test
    fun sameRequestReusesTokenAcrossOrdinaryRecomposition() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val request = request("a", targetSize = 10)

        assertSame(painter.beginRequest(request), painter.beginRequest(request))
    }

    @Test
    fun differentSourceFailureDoesNotImpersonateOldResource() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val tokenA = painter.beginRequest(request("a", targetSize = 10))
        painter.commitIfCurrent(tokenA, ImageBitmap(1, 1))
        val tokenB = painter.beginRequest(request("b", targetSize = 10))

        assertTrue(painter.failIfCurrent(tokenB, IllegalStateException("broken b")))
        assertNull(painter.currentBitmap)
        assertEquals(Size(10f, 10f), painter.intrinsicSize)
    }

    @Test
    fun sameSourceResizeFailureKeepsUsableOldFrame() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val bitmap = ImageBitmap(1, 1)
        val tokenSmall = painter.beginRequest(request("a", targetSize = 10))
        painter.commitIfCurrent(tokenSmall, bitmap)
        val tokenLarge = painter.beginRequest(request("a", targetSize = 20))

        assertTrue(painter.failIfCurrent(tokenLarge, IllegalStateException("resize failed")))
        assertSame(bitmap, painter.currentBitmap)
        assertEquals(Size(10f, 10f), painter.intrinsicSize)
    }

    @Test
    fun lateFailureCannotClearNewerSuccess() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val tokenA = painter.beginRequest(request("a", targetSize = 10))
        val tokenB = painter.beginRequest(request("b", targetSize = 10))
        val bitmapB = ImageBitmap(2, 2)
        painter.commitIfCurrent(tokenB, bitmapB)

        assertFalse(painter.failIfCurrent(tokenA, IllegalStateException("late a")))
        assertSame(bitmapB, painter.currentBitmap)
    }

    @Test
    fun returningToSameSourceDoesNotAcceptItsOlderRequestToken() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val requestA = request("a", targetSize = 10)
        val oldA = painter.beginRequest(requestA)
        painter.beginRequest(request("b", targetSize = 10))
        val newA = painter.beginRequest(requestA)
        val bitmap = ImageBitmap(1, 1)
        assertFalse(painter.commitIfCurrent(oldA, bitmap))
        assertTrue(painter.commitIfCurrent(newA, bitmap))
    }

    @Test
    fun exactTargetSizeIsPartOfRequestEvenWithinOneCacheBucket() {
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val original = request("a", targetSize = 10)
        val resized = original.copy(decodeKey = original.decodeKey.copy(targetWidthPx = 11))
        painter.commitIfCurrent(painter.beginRequest(original), ImageBitmap(1, 1))
        assertTrue(painter.isReadyFor(original))
        assertFalse(painter.isReadyFor(resized))
        assertEquals(original.decodeKey.cacheKey, resized.decodeKey.cacheKey)
    }

    private fun request(
        source: String,
        targetSize: Int,
        intrinsicSize: Size = Size(targetSize.toFloat(), targetSize.toFloat()),
    ): OhosPainterRequest {
        val sourceIdentity = OhosPainterSourceIdentity(source, resourceManagerGeneration = 1L)
        return OhosPainterRequest(
            sourceIdentity = sourceIdentity,
            decodeKey =
                OhosPainterDecodeKey(
                    cacheKey = "$source@$targetSize",
                    source = OhosPackagedResourceSource.RawFile,
                    resourceManagerGeneration = 1L,
                    options =
                        OhosImageDecodeConfigSnapshot(
                            targetSizeDecodeEnabled = true,
                            nativeDmaEnabled = true,
                            skiaEncodedNoCopyEnabled = true,
                            decodeOnBackgroundThread = true,
                            dmaSkipFirstWhenTargetToSrcMaxAxisRatio = 0.2f,
                            decodeSizeBucketPx = 16,
                        ),
                ),
            intrinsicSize = intrinsicSize,
        )
    }
}
