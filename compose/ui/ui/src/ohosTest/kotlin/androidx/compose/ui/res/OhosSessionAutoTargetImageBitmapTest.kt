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

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/**
 * Covers the proxy bitmap that lets `Image(bitmap = …)` receive a layout-driven decode target:
 * display swapping, intrinsic hint and delegated bitmap geometry. See `feat(ohos): auto layout
 * target for image bitmap decode`.
 */
class OhosSessionAutoTargetImageBitmapTest {
    private fun proxy(
        initial: ImageBitmap = ImageBitmap(4, 3),
        target: OhosImageDecodeTarget = OhosImageDecodeTarget(),
        layoutModifier: Modifier = Modifier,
        intrinsicHint: Size? = Size(40f, 30f),
    ) =
        OhosSessionAutoTargetImageBitmap(
            decodeTarget = target,
            layoutModifier = layoutModifier,
            intrinsicHint = intrinsicHint,
            initialDisplay = initial,
        )

    @Test
    fun delegatesGeometryToInitialBitmap() {
        val initial = ImageBitmap(4, 3)
        val sut = proxy(initial = initial)
        assertEquals(initial.width, sut.width)
        assertEquals(initial.height, sut.height)
        assertEquals(initial.config, sut.config)
        assertEquals(initial.colorSpace, sut.colorSpace)
        assertEquals(initial.hasAlpha, sut.hasAlpha)
        assertSame(initial, sut.displayBitmap)
        assertSame(initial, sut.underlyingImageBitmap)
    }

    @Test
    fun updateDisplaySwapsGeometry() {
        val sut = proxy(initial = ImageBitmap(4, 3))
        val real = ImageBitmap(304, 480)
        sut.updateDisplay(real)
        assertSame(real, sut.displayBitmap)
        assertEquals(304, sut.width)
        assertEquals(480, sut.height)
    }

    @Test
    fun updateDisplayWithSameInstanceKeepsState() {
        val sut = proxy()
        val current = sut.displayBitmap
        sut.updateDisplay(current)
        assertSame(current, sut.displayBitmap)
    }

    @Test
    fun intrinsicHintIsReadableAndUpdatable() {
        val sut = proxy(intrinsicHint = Size(40f, 30f))
        assertEquals(Size(40f, 30f), sut.intrinsicHint)

        sut.updateIntrinsicHint(Size(80f, 60f))
        assertEquals(Size(80f, 60f), sut.intrinsicHint)

        sut.updateIntrinsicHint(null)
        assertEquals(null, sut.intrinsicHint)
    }

    @Test
    fun layoutModifierFollowsAutoDecodeModifier() {
        val target = OhosImageDecodeTarget()
        val sut = proxy(target = target, layoutModifier = Modifier)
        val auto = Modifier.ohosImageBitmapAutoDecode(target)
        sut.updateLayoutModifier(auto)
        assertSame(auto, sut.layoutModifier)
        assertNotNull(sut.layoutModifier)
    }

    @Test
    fun exposedDecodeTargetIsTheSameInstance() {
        val target = OhosImageDecodeTarget(requireVisibleForDecode = true)
        val sut =
            proxy(target = target, layoutModifier = Modifier.ohosImageBitmapAutoDecode(target))
        assertSame(target, sut.decodeTarget)
        assertEquals(true, sut.decodeTarget.requireVisibleForDecode)
    }

    @Test
    fun configOfDelegateIsPropagated() {
        val argb = ImageBitmap(2, 2, ImageBitmapConfig.Argb8888)
        val sut = proxy(initial = argb)
        assertEquals(ImageBitmapConfig.Argb8888, sut.config)
    }
}
