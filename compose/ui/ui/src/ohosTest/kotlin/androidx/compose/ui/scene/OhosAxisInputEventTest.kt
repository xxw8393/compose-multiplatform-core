/*
 * Copyright 2026 Eazytec Co., Ltd.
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

package androidx.compose.ui.scene

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OhosAxisInputEventTest {
    @Test
    fun mouseWheel_usesScrollContract() {
        val delta = Offset(2f, -8f)

        val dispatch = resolveOhosAxisDispatch(actionValue = 2, isMouseWheel = true, delta = delta)

        assertEquals(PointerEventType.Scroll, dispatch?.eventType)
        assertEquals(delta, dispatch?.scrollDelta)
        assertEquals(Offset.Zero, dispatch?.panOffset)
    }

    @Test
    fun trackpadActions_usePanLifecycle() {
        val delta = Offset(3f, -12f)

        assertEquals(
            PointerEventType.PanStart,
            resolveOhosAxisDispatch(1, isMouseWheel = false, delta = delta)?.eventType,
        )
        assertEquals(
            PointerEventType.PanMove,
            resolveOhosAxisDispatch(2, isMouseWheel = false, delta = delta)?.eventType,
        )
        assertEquals(
            PointerEventType.PanEnd,
            resolveOhosAxisDispatch(3, isMouseWheel = false, delta = delta)?.eventType,
        )
        assertEquals(
            Offset.Zero,
            resolveOhosAxisDispatch(1, isMouseWheel = false, delta = delta)?.panOffset,
        )
        assertEquals(
            delta,
            resolveOhosAxisDispatch(2, isMouseWheel = false, delta = delta)?.panOffset,
        )
        assertEquals(
            Offset.Zero,
            resolveOhosAxisDispatch(3, isMouseWheel = false, delta = delta)?.panOffset,
        )
    }

    @Test
    fun trackpadCancel_endsWithoutAdditionalDelta() {
        val dispatch =
            resolveOhosAxisDispatch(actionValue = 4, isMouseWheel = false, delta = Offset(5f, 7f))

        assertEquals(PointerEventType.PanEnd, dispatch?.eventType)
        assertEquals(Offset.Zero, dispatch?.panOffset)
    }

    @Test
    fun legacyAxisWithoutLifecycle_fallsBackToScroll() {
        val delta = Offset(0f, 6f)

        val dispatch = resolveOhosAxisDispatch(actionValue = 0, isMouseWheel = false, delta = delta)

        assertEquals(PointerEventType.Scroll, dispatch?.eventType)
        assertEquals(delta, dispatch?.scrollDelta)
    }

    @Test
    fun emptyLegacyAxis_isIgnored() {
        assertNull(
            resolveOhosAxisDispatch(actionValue = 0, isMouseWheel = false, delta = Offset.Zero)
        )
    }
}
