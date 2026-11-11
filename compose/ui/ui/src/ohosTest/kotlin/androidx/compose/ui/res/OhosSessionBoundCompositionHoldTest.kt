/*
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

import androidx.compose.ui.graphics.GpuImageBitmapSessionBinding
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Flight-shared [OhosSessionBoundImageBitmap]: one painter leaving composition must not blank
 * another still-visible painter (P1: boolean adopt/release stole the shared hold).
 */
class OhosSessionBoundCompositionHoldTest {
    @BeforeTest
    fun resetPins() {
        OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.resetProbeCounters()
    }

    @AfterTest
    fun cleanup() {
        OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.resetProbeCounters()
    }

    @Test
    fun twoAdopters_oneRelease_keepsOtherAlive() {
        val shared = sessionBound(ImageBitmap(4, 4))

        shared.adoptForComposition()
        shared.adoptForComposition()
        assertEquals(2, shared.compositionHoldCountForTest())
        assertFalse(shared.isReleasedFromComposition())
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(shared))

        shared.releaseFromComposition()
        assertEquals(1, shared.compositionHoldCountForTest())
        assertFalse(
            shared.isReleasedFromComposition(),
            "first painter leaving must not mark shared wrapper released",
        )
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(shared))

        shared.releaseFromComposition()
        assertEquals(0, shared.compositionHoldCountForTest())
        assertTrue(shared.isReleasedFromComposition())
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(shared))
    }

    @Test
    fun abandonUnconsumed_doesNotStealLiveHolder() {
        val shared = sessionBound(ImageBitmap(3, 3))
        shared.adoptForComposition()

        abandonUnconsumedDecodedImageBitmap(shared)

        assertEquals(1, shared.compositionHoldCountForTest())
        assertFalse(shared.isReleasedFromComposition())
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(shared))
    }

    @Test
    fun abandonUnconsumed_closesUnusedResult() {
        val unused = sessionBound(ImageBitmap(2, 2))

        abandonUnconsumedDecodedImageBitmap(unused)

        assertTrue(unused.isReleasedFromComposition())
        assertEquals(0, unused.compositionHoldCountForTest())
    }

    @Test
    fun releaseWithoutAdopt_isNoOp() {
        val wrapper = sessionBound(ImageBitmap(2, 2))
        wrapper.releaseFromComposition()
        assertFalse(wrapper.isReleasedFromComposition())
        assertEquals(0, wrapper.compositionHoldCountForTest())
    }

    @Test
    fun abandonUnconsumedRawBitmap_doesNotDecrementExistingPins() {
        val raw = ImageBitmap(4, 4)
        // Simulate L2 caching raw: pin count = 1
        OhosNoCopyImageBitmapPins.pinDisplayBitmap(raw, TEST_CONTROLLER)
        // Simulate visible painter (W2) adopting raw: pin count = 2
        OhosNoCopyImageBitmapPins.pinDisplayBitmap(raw, TEST_CONTROLLER)
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(raw))

        // W1 cancelled/released before consuming raw: abandonUnconsumedDecodedImageBitmap
        abandonUnconsumedDecodedImageBitmap(raw)

        // Must still have 2 pins (not decremented to 1)
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(raw))
        OhosNoCopyImageBitmapPins.unpinDisplayBitmap(raw) // W2 unpins -> 1 pin remains for L2
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(raw))
        OhosNoCopyImageBitmapPins.unpinDisplayBitmap(raw) // L2 evicts -> 0 pins
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(raw))
    }

    @Test
    fun abandonUnconsumedRawBitmap_closesUnpinnedBitmap() {
        val unpinned = ImageBitmap(4, 4)
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(unpinned))

        // Abandoning a raw bitmap that is not pinned by anyone must safely attempt closure
        abandonUnconsumedDecodedImageBitmap(unpinned)
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(unpinned))
    }

    @Test
    fun differentWrappers_sharingUnderlyingBitmap_trackIndependentHolds() {
        val sharedDelegate = ImageBitmap(4, 4)
        val w1 = sessionBound(sharedDelegate)
        val w2 = sessionBound(sharedDelegate)

        w1.adoptForComposition()
        assertEquals(1, w1.compositionHoldCountForTest())
        assertEquals(0, w2.compositionHoldCountForTest())
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(sharedDelegate))

        w2.adoptForComposition()
        assertEquals(1, w1.compositionHoldCountForTest())
        assertEquals(1, w2.compositionHoldCountForTest())

        // W1 leaves composition
        w1.releaseFromComposition()
        assertEquals(0, w1.compositionHoldCountForTest())
        assertTrue(w1.isReleasedFromComposition())
        assertFalse(w2.isReleasedFromComposition())
        assertTrue(
            OhosNoCopyImageBitmapPins.isPinned(sharedDelegate),
            "Shared delegate must remain pinned by W2 when W1 releases",
        )

        // W2 leaves composition
        w2.releaseFromComposition()
        assertEquals(0, w2.compositionHoldCountForTest())
        assertTrue(w2.isReleasedFromComposition())
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(sharedDelegate))
    }

    @Test
    fun cancelledReload_abandonDoesNotEvictL2AndVisibleUser() {
        val reloadedDelegate = ImageBitmap(4, 4)
        val w1 = sessionBound(ImageBitmap(4, 4))
        w1.adoptForComposition()

        // W1 started reload: puts reloadedDelegate into L2
        OhosNoCopyImageBitmapPins.pinDisplayBitmap(reloadedDelegate, TEST_CONTROLLER) // L2 holds pin (1)

        // W2 adopts reloadedDelegate from L2
        val w2 = sessionBound(reloadedDelegate)
        w2.adoptForComposition() // W2 holds pin (2)

        // W1 was cancelled / left composition during reload
        w1.releaseFromComposition()
        assertTrue(w1.isReleasedFromComposition())

        // W1's reload returns reloadedDelegate, sees W1 is released, calls abandon
        abandonUnconsumedDecodedImageBitmap(reloadedDelegate)

        // Verify reloadedDelegate is still pinned for L2 and W2
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(reloadedDelegate))

        // Simulate L2 eviction: pin count drops to 1 (W2 still holding)
        OhosNoCopyImageBitmapPins.unpinDisplayBitmap(reloadedDelegate)
        assertTrue(
            OhosNoCopyImageBitmapPins.isPinned(reloadedDelegate),
            "W2 must still be able to display reloadedDelegate after L2 eviction",
        )

        // Finally W2 leaves
        w2.releaseFromComposition()
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(reloadedDelegate))
    }

    private fun sessionBound(delegate: ImageBitmap): OhosSessionBoundImageBitmap =
        OhosSessionBoundImageBitmap(
            initial = delegate,
            binding = GpuImageBitmapSessionBinding(controllerId = TEST_CONTROLLER, generation = 1),
            reloadContext =
                OhosImageReloadContext.Bytes(
                    bytes = byteArrayOf(1, 2, 3),
                    sourceKey = "composition-hold-test",
                    targetWidthPx = null,
                    targetHeightPx = null,
                    contentScale = null,
                    enableTargetSizeDecodeOverride = null,
                    tryNativeDma = false,
                    trySkia = true,
                ),
        )

    companion object {
        private const val TEST_CONTROLLER = "Compose_session_hold_test"
    }
}
