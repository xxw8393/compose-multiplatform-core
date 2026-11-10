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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Covers L2/composition pin-key unification and the close→drain hook from
 * `fix(ohos): drop DMA image NativeBuffer refcount leak on route leave`.
 */
class OhosNoCopyImageBitmapPinsTest {
    private var previousCloseHook: ((String) -> Unit)? = null
    private val closedControllerIds = mutableListOf<String>()

    @BeforeTest
    fun installCloseHook() {
        previousCloseHook = OhosNoCopyImageBitmapPins.onNoCopySkiaImageClosed
        closedControllerIds.clear()
        OhosNoCopyImageBitmapPins.resetProbeCounters()
        OhosNoCopyImageBitmapPins.onNoCopySkiaImageClosed = { id -> closedControllerIds += id }
    }

    @AfterTest
    fun restoreCloseHook() {
        OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(TEST_CONTROLLER_B)
        OhosNoCopyImageBitmapPins.onNoCopySkiaImageClosed = previousCloseHook
        previousCloseHook = null
        closedControllerIds.clear()
        OhosNoCopyImageBitmapPins.resetProbeCounters()
    }

    @Test
    fun displayDelegateForPinUnwrapsSessionBound() {
        val delegate = ImageBitmap(2, 2)
        val wrapper = sessionBound(delegate, TEST_CONTROLLER)
        assertSame(delegate, displayDelegateForPin(wrapper))
        assertSame(delegate, displayDelegateForPin(delegate))
    }

    @Test
    fun pinDisplayBitmapSharesKeyWithDelegate() {
        val delegate = ImageBitmap(3, 3)
        val wrapper = sessionBound(delegate, TEST_CONTROLLER)

        OhosNoCopyImageBitmapPins.pinDisplayBitmap(wrapper, TEST_CONTROLLER)
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(wrapper))
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(delegate))

        // A second pin on the raw delegate must share the same refcount bucket.
        OhosNoCopyImageBitmapPins.pin(delegate, TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.unpinDisplayBitmap(wrapper)
        assertTrue(
            OhosNoCopyImageBitmapPins.isPinned(delegate),
            "delegate should stay pinned after one of two refs drops",
        )
        assertTrue(closedControllerIds.isEmpty(), "close hook only fires when count hits zero")

        OhosNoCopyImageBitmapPins.unpin(delegate)
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(delegate))
        assertEquals(listOf(TEST_CONTROLLER), closedControllerIds)
    }

    @Test
    fun unpinToZeroInvokesCloseHookWithControllerId() {
        val bitmap = ImageBitmap(4, 4)
        OhosNoCopyImageBitmapPins.pin(bitmap, TEST_CONTROLLER)
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(bitmap))

        OhosNoCopyImageBitmapPins.unpin(bitmap)
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(bitmap))
        assertEquals(listOf(TEST_CONTROLLER), closedControllerIds)
    }

    @Test
    fun intermediateUnpinDoesNotFireCloseHook() {
        val bitmap = ImageBitmap(2, 2)
        OhosNoCopyImageBitmapPins.pin(bitmap, TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.pin(bitmap, TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.unpin(bitmap)
        assertTrue(OhosNoCopyImageBitmapPins.isPinned(bitmap))
        assertTrue(closedControllerIds.isEmpty())

        OhosNoCopyImageBitmapPins.unpin(bitmap)
        assertEquals(listOf(TEST_CONTROLLER), closedControllerIds)
    }

    @Test
    fun forceReleaseBackingsForControllerFiresHookOnce() {
        val a = ImageBitmap(2, 2)
        val b = ImageBitmap(3, 3)
        OhosNoCopyImageBitmapPins.pin(a, TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.pin(b, TEST_CONTROLLER)
        OhosNoCopyImageBitmapPins.pin(ImageBitmap(1, 1), TEST_CONTROLLER_B)

        val released = OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(TEST_CONTROLLER)
        assertEquals(2, released)
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(a))
        assertFalse(OhosNoCopyImageBitmapPins.isPinned(b))
        assertEquals(listOf(TEST_CONTROLLER), closedControllerIds)

        // Other controller still pinned until cleaned in @AfterTest.
        assertTrue(OhosNoCopyImageBitmapPins.diagnosticSummary().contains("pinBitmaps=1"))
    }

    @Test
    fun pinWithoutSkiaBackingIsNoOp() {
        // SessionBound whose delegate was already closed has no releasable backing for a fresh
        // empty-looking path: pinning a zero-size is impossible (ActualImageBitmap requires >0).
        // Contract covered instead: unpin of never-pinned bitmap must not throw / fire hook.
        OhosNoCopyImageBitmapPins.unpin(ImageBitmap(1, 1))
        assertTrue(closedControllerIds.isEmpty())
    }

    private fun sessionBound(delegate: ImageBitmap, controllerId: String): OhosSessionBoundImageBitmap =
        OhosSessionBoundImageBitmap(
            initial = delegate,
            binding = GpuImageBitmapSessionBinding(controllerId = controllerId, generation = 1),
            reloadContext =
                OhosImageReloadContext.Bytes(
                    bytes = byteArrayOf(1, 2, 3),
                    sourceKey = "pins-test",
                    targetWidthPx = null,
                    targetHeightPx = null,
                    contentScale = null,
                    enableTargetSizeDecodeOverride = null,
                    tryNativeDma = false,
                    trySkia = true,
                ),
        )

    companion object {
        private const val TEST_CONTROLLER = "Compose_pins_test_a"
        private const val TEST_CONTROLLER_B = "Compose_pins_test_b"
    }
}
