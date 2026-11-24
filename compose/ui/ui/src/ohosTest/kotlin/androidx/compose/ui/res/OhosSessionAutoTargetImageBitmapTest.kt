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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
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
    fun hostPainterPrefersHeaderHintOverPlaceholderForMeasure() {
        // Unspecified-height Lazy / unsized Image: measure must use encoded header, not 1×1.
        val placeholder = ImageBitmap(1, 1)
        val host = proxy(
            initial = placeholder,
            intrinsicHint = Size(96f, 48f),
        )
        val painter = OhosSessionHostAutoTargetPainter(host)
        assertEquals(Size(96f, 48f), painter.intrinsicSize)

        // After real pixels arrive, hint still wins for layout stability.
        host.updateDisplay(ImageBitmap(64, 32))
        assertEquals(Size(96f, 48f), painter.intrinsicSize)
    }

    @Test
    fun hostPainterWithoutHintStaysUnspecifiedOnPlaceholder() {
        val host = proxy(initial = ImageBitmap(1, 1), intrinsicHint = null)
        val painter = OhosSessionHostAutoTargetPainter(host)
        assertEquals(Size.Unspecified, painter.intrinsicSize)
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

    @Test
    fun prepareToDrawNeverSeedsDecodeTarget() {
        val target = OhosImageDecodeTarget()
        val host = proxy(target = target, intrinsicHint = Size(400f, 200f))
        host.prepareToDraw()
        // prepareToDraw must stay side-effect free on decode size (Image may attach later).
        assertEquals(null, target.widthPx)
        assertEquals(null, target.heightPx)
    }

    @Test
    fun prepareToDrawBeforeLayoutConsumerAttach_doesNotCauseCappedThenLayoutDoubleSeed() {
        val target = OhosImageDecodeTarget()
        val host = proxy(target = target, intrinsicHint = Size(400f, 200f))
        // Early GPU prepare before Image's auto-decode modifier attaches.
        host.prepareToDraw()
        assertEquals(null, target.widthPx)
        target.attachLayoutConsumer()
        target.updateDecodeTargetSize(800, 600, fromLayout = true)
        // Default bucket step 16: ceil(600/16)*16 = 608 (800 already aligned).
        assertEquals(800, target.widthPx)
        assertEquals(608, target.heightPx)
        assertEquals(true, target.layoutReported)
        // Still no capped size was ever written — single layout-sized target only.
        host.prepareToDraw()
        assertEquals(800, target.widthPx)
        assertEquals(608, target.heightPx)
    }

    @Test
    fun painterOnDrawWithLayoutConsumerDoesNotStealSize() {
        val target = OhosImageDecodeTarget()
        target.attachLayoutConsumer()
        val host = proxy(target = target, intrinsicHint = Size(100f, 100f))
        val painter = OhosSessionHostAutoTargetPainter(host)
        val canvas = Canvas(ImageBitmap(10, 10))
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(80f, 60f),
        ) {
            with(painter) { draw(Size(80f, 60f)) }
        }
        // Must NOT steal width/height from drawScope when layout consumer is present
        assertEquals(null, target.widthPx)
        assertEquals(null, target.heightPx)
        assertEquals(false, target.layoutReported)
    }

    @Test
    fun painterOnDrawWithoutLayoutConsumerSetsDrawSize() {
        val target = OhosImageDecodeTarget()
        val host = proxy(target = target, intrinsicHint = Size(100f, 100f))
        val painter = OhosSessionHostAutoTargetPainter(host)
        val canvas = Canvas(ImageBitmap(10, 10))
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(80f, 60f),
        ) {
            with(painter) { draw(Size(80f, 60f)) }
        }
        // Without layout consumer, sets decode target size from draw size (bucketed: 60px -> 64px)
        assertEquals(80, target.widthPx)
        assertEquals(64, target.heightPx)
        assertEquals(false, target.layoutReported)
    }

    @Test
    fun canvasDrawImageWithoutPainterSeedsCappedIntrinsic() {
        // Direct Canvas.drawImage goes through SkiaBackedCanvas — not Painter.onDraw.
        val target = OhosImageDecodeTarget()
        val host = proxy(
            initial = ImageBitmap(1, 1),
            target = target,
            intrinsicHint = Size(400f, 200f),
        )
        // Production stores raw encoded separately; tests without encoded fall back to measure hint.
        host.updateEncodedIntrinsicSize(Size(400f, 200f))
        installOhosImageBitmapComposeBridge()
        val canvas = Canvas(ImageBitmap(10, 10))
        val prevCap = OhosImageLoadConfig.autoTargetIntrinsicCapPx
        OhosImageLoadConfig.autoTargetIntrinsicCapPx = 256
        try {
            canvas.drawImage(host, Offset.Zero, Paint())
            assertEquals(256, target.widthPx)
            assertEquals(128, target.heightPx)
            assertEquals(false, target.layoutReported)
        } finally {
            OhosImageLoadConfig.autoTargetIntrinsicCapPx = prevCap
        }
    }

    @Test
    fun canvasFallbackIgnoresMeasureCapWhenDecodeCapIsZero() {
        val target = OhosImageDecodeTarget()
        val host =
            OhosSessionAutoTargetImageBitmap(
                decodeTarget = target,
                layoutModifier = Modifier,
                intrinsicHint = Size(2048f, 1536f), // measure-capped
                encodedIntrinsicSize = Size(4096f, 3072f), // raw header
                initialDisplay = ImageBitmap(1, 1),
            )
        val prevCap = OhosImageLoadConfig.autoTargetIntrinsicCapPx
        OhosImageLoadConfig.autoTargetIntrinsicCapPx = 0
        try {
            host.seedDecodeTargetForDirectDraw(1, 1)
            assertEquals(4096, target.widthPx)
            assertEquals(3072, target.heightPx)
        } finally {
            OhosImageLoadConfig.autoTargetIntrinsicCapPx = prevCap
        }
    }

    @Test
    fun canvasDrawImageRectWithExplicitDstSeedsDrawSize() {
        val target = OhosImageDecodeTarget()
        val host = proxy(
            initial = ImageBitmap(1, 1),
            target = target,
            intrinsicHint = Size(400f, 200f),
        )
        installOhosImageBitmapComposeBridge()
        val canvas = Canvas(ImageBitmap(100, 100))
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(100f, 100f),
        ) {
            // Real DrawScope.drawImage on the host (not via OhosSessionHostAutoTargetPainter).
            drawImage(
                image = host,
                dstSize = IntSize(80, 60),
            )
        }
        assertEquals(80, target.widthPx)
        assertEquals(64, target.heightPx)
        assertEquals(false, target.layoutReported)
    }

    @Test
    fun underlyingImageBitmapIsPureGetterWithoutSideEffects() {
        val target = OhosImageDecodeTarget()
        val host = proxy(target = target, intrinsicHint = Size(400f, 200f))
        assertSame(host.displayBitmap, host.underlyingImageBitmap)
        // Pure read: must NOT mutate target size or seed fallback
        assertEquals(null, target.widthPx)
        assertEquals(null, target.heightPx)
    }

    @Test
    fun onDrawFallbackThenLayoutReportLocksSize() {
        val target = OhosImageDecodeTarget()
        val host = proxy(target = target, intrinsicHint = Size(400f, 200f))
        val painter = OhosSessionHostAutoTargetPainter(host)
        val canvas = Canvas(ImageBitmap(10, 10))
        // 1. Painter path: onDraw seeds draw size (no prepareToDraw seed).
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(80f, 60f),
        ) {
            with(painter) { draw(Size(80f, 60f)) }
        }
        assertEquals(80, target.widthPx)
        assertEquals(64, target.heightPx)
        assertEquals(false, target.layoutReported)

        // 2. Later Image attaches and layout wins (bucketed: 600 → 608).
        target.attachLayoutConsumer()
        target.updateDecodeTargetSize(800, 600, fromLayout = true)
        assertEquals(800, target.widthPx)
        assertEquals(608, target.heightPx)
        assertEquals(true, target.layoutReported)

        // 3. Later onDraw / prepare cannot override layout.
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(40f, 40f),
        ) {
            with(painter) { draw(Size(40f, 40f)) }
        }
        host.prepareToDraw()
        assertEquals(800, target.widthPx)
        assertEquals(608, target.heightPx)
    }

    @Test
    fun emptyOrPlaceholderDrawSeedsCappedIntrinsicFallback() {
        val target = OhosImageDecodeTarget()
        val host = proxy(
            initial = ImageBitmap(1, 1),
            target = target,
            intrinsicHint = Size(400f, 200f),
        )
        host.updateEncodedIntrinsicSize(Size(400f, 200f))
        installOhosImageBitmapComposeBridge()
        val canvas = Canvas(ImageBitmap(10, 10))
        val prevCap = OhosImageLoadConfig.autoTargetIntrinsicCapPx
        OhosImageLoadConfig.autoTargetIntrinsicCapPx = 256
        try {
            // Painter.draw(Size.Zero) skips onDraw (size.width/height must be > 0).
            // Production empty/placeholder dst goes through Canvas.drawImage → seedDecodeTargetForDirectDraw.
            canvas.drawImage(host, Offset.Zero, Paint())
            assertEquals(256, target.widthPx)
            assertEquals(128, target.heightPx)
            assertEquals(false, target.layoutReported)

            // Explicit zero dst also hits the shared seed entry (same as onDraw would call).
            val target2 = OhosImageDecodeTarget()
            val host2 = proxy(
                initial = ImageBitmap(1, 1),
                target = target2,
                intrinsicHint = Size(400f, 200f),
            )
            host2.updateEncodedIntrinsicSize(Size(400f, 200f))
            host2.seedDecodeTargetForDirectDraw(0, 0)
            assertEquals(256, target2.widthPx)
            assertEquals(128, target2.heightPx)
        } finally {
            OhosImageLoadConfig.autoTargetIntrinsicCapPx = prevCap
        }
    }
}
