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
