/*
 * Copyright 2026 Huawei Device Co., Ltd.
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

package androidx.compose.ui.interop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class InteropWindowPositionTest {
    @Test
    fun addsHostWindowOffsetToComposeRootPosition() {
        val position = interopWindowPositionPx(
            originInComposeRootPx = Offset(120f, 280f),
            hostWindowOffsetPx = IntOffset(20, 120),
        )

        assertEquals(Offset(140f, 400f), position)
    }

    @Test
    fun hostOffsetIsAlreadyInPixelsAndMustNotBeScaledAgain() {
        val position = interopWindowPositionPx(
            originInComposeRootPx = Offset(120f, 280f),
            hostWindowOffsetPx = IntOffset(0, 120),
        )

        assertEquals(Offset(120f, 400f), position)
    }

    @Test
    fun changingWindowOffsetRepositionsTheSameInteropNode() {
        val origin = Offset(120f, 280f)
        val initial = interopWindowPositionPx(origin, IntOffset.Zero)
        val moved = interopWindowPositionPx(origin, IntOffset(0, 150))

        assertEquals(origin, initial)
        assertEquals(Offset(120f, 430f), moved)
    }

    @Test
    fun fractionalComposeOriginIsPreserved() {
        val position = interopWindowPositionPx(
            originInComposeRootPx = Offset(120.25f, 280.25f),
            hostWindowOffsetPx = IntOffset(1, 121),
        )

        assertEquals(Offset(121.25f, 401.25f), position)
    }
}
