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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Covers the auto layout-target primitives behind `feat(ohos): auto layout target for image bitmap
 * decode`.
 */
class OhosAutoTargetDecodeTest {
    @Test
    fun bucketRoundsUpToStep() {
        assertEquals(0, bucketDecodeTargetPx(0))
        assertEquals(0, bucketDecodeTargetPx(-8))
        assertEquals(16, bucketDecodeTargetPx(1))
        assertEquals(16, bucketDecodeTargetPx(16))
        assertEquals(32, bucketDecodeTargetPx(17))
        assertEquals(304, bucketDecodeTargetPx(300))
        assertEquals(320, bucketDecodeTargetPx(305))
    }

    @Test
    fun bucketHonoursCustomStep() {
        assertEquals(100, bucketDecodeTargetPx(100, step = 100))
        assertEquals(200, bucketDecodeTargetPx(101, step = 100))
        // Invalid step falls back to 16; ceil(17/16)*16 = 32.
        assertEquals(32, bucketDecodeTargetPx(17, step = 0))
        assertEquals(32, bucketDecodeTargetPx(17, step = -4))
    }

    @Test
    fun bucketSizeBucketsEachAxis() {
        assertEquals(304 to 480, bucketDecodeTargetSize(300, 480))
        assertEquals(0 to 0, bucketDecodeTargetSize(0, 0))
    }

    @Test
    fun capKeepsSmallImageUntouched() {
        assertEquals(Size(200f, 100f), capEncodedIntrinsicHint(200, 100, capPx = 256))
        assertEquals(Size(256f, 256f), capEncodedIntrinsicHint(256, 256, capPx = 256))
    }

    @Test
    fun capScalesLongEdgeDown() {
        assertEquals(Size(256f, 128f), capEncodedIntrinsicHint(400, 200, capPx = 256))
        assertEquals(Size(128f, 256f), capEncodedIntrinsicHint(200, 400, capPx = 256))
    }

    @Test
    fun capEncodedIntrinsicHintRespectsMaxMeasureHintCap() {
        // Multi-megapixel camera original (4000x3000) scaled to max 2048px keeping 4:3 aspect ratio
        val capped = capEncodedIntrinsicHint(4000, 3000, capPx = 2048)
        assertEquals(Size(2048f, 1536f), capped)
    }

    @Test
    fun capHandlesDegenerateInput() {
        assertEquals(Size.Unspecified, capEncodedIntrinsicHint(0, 100, capPx = 256))
        assertEquals(Size.Unspecified, capEncodedIntrinsicHint(100, 0, capPx = 256))
        assertEquals(Size(400f, 200f), capEncodedIntrinsicHint(400, 200, capPx = 0))
    }

    @Test
    fun sessionAutoDecodeWaitsForLayoutOnly_noImmediateCappedPreview() {
        // Header size is measure-only; resolve must not start a capped decode that later re-decodes.
        assertEquals(
            null to null,
            resolveSessionAutoDecodeTarget(
                useAutoLayoutTarget = true,
                explicitWidthPx = null,
                explicitHeightPx = null,
                layoutWidthPx = null,
                layoutHeightPx = null,
            ),
        )
        assertEquals(
            96 to 48,
            resolveSessionAutoDecodeTarget(
                useAutoLayoutTarget = true,
                explicitWidthPx = null,
                explicitHeightPx = null,
                layoutWidthPx = 96,
                layoutHeightPx = 48,
            ),
        )
        // Zero-height layout (Lazy) is not ready — still wait / use deferred no-layout fallback.
        assertEquals(
            null to null,
            resolveSessionAutoDecodeTarget(
                useAutoLayoutTarget = true,
                explicitWidthPx = null,
                explicitHeightPx = null,
                layoutWidthPx = 96,
                layoutHeightPx = 0,
            ),
        )
    }

    @Test
    fun layoutConsumerAttachDetachTracksImageVersusCanvas() {
        val target = OhosImageDecodeTarget()
        assertFalse(target.hasLayoutConsumer)
        target.attachLayoutConsumer()
        assertTrue(target.hasLayoutConsumer)
        target.attachLayoutConsumer()
        target.detachLayoutConsumer()
        assertTrue(target.hasLayoutConsumer)
        target.detachLayoutConsumer()
        assertFalse(target.hasLayoutConsumer)
        // Extra detach is safe.
        target.detachLayoutConsumer()
        assertFalse(target.hasLayoutConsumer)
    }

    @Test
    fun noLayoutFallbackIsSingleCappedDecodeSize() {
        val previousCap = OhosImageLoadConfig.autoTargetIntrinsicCapPx
        OhosImageLoadConfig.autoTargetIntrinsicCapPx = 256
        try {
            assertEquals(
                256 to 128,
                resolveSessionNoLayoutFallbackDecodeTarget(Size(400f, 200f)),
            )
            assertEquals(
                96 to 48,
                resolveSessionNoLayoutFallbackDecodeTarget(Size(96f, 48f)),
            )
            assertNull(resolveSessionNoLayoutFallbackDecodeTarget(null))
            // Zero / Unspecified must return null without roundToInt(NaN).
            assertNull(resolveSessionNoLayoutFallbackDecodeTarget(Size(0f, 48f)))
            assertNull(resolveSessionNoLayoutFallbackDecodeTarget(Size(48f, 0f)))
            assertNull(resolveSessionNoLayoutFallbackDecodeTarget(Size.Unspecified))
        } finally {
            OhosImageLoadConfig.autoTargetIntrinsicCapPx = previousCap
        }
    }

    /**
     * P2: autoTargetIntrinsicCapPx=0 means full encoded size for Canvas fallback. Measure may
     * still be capped at 2048 — that size must not be fed into the decode-cap path.
     */
    @Test
    fun noLayoutFallbackUsesRawEncoded_notMeasureCappedSize() {
        val previousDecodeCap = OhosImageLoadConfig.autoTargetIntrinsicCapPx
        val previousMeasureCap = OhosImageLoadConfig.autoTargetMaxMeasureHintPx
        OhosImageLoadConfig.autoTargetIntrinsicCapPx = 0
        OhosImageLoadConfig.autoTargetMaxMeasureHintPx = 2048
        try {
            val hints =
                resolveAutoTargetSizeHints(
                    stableIntrinsicHint = null,
                    peekedEncodedSize = 4096 to 3072,
                    maxMeasureHintPx = 2048,
                )
            assertEquals(Size(2048f, 1536f), hints.measureHint)
            assertEquals(4096 to 3072, hints.encodedSize)
            // Decode fallback from raw encoded + capPx=0 → full (bucketed) size.
            assertEquals(
                4096 to 3072,
                resolveSessionNoLayoutFallbackDecodeTarget(
                    hints.encodedSize!!.let { (w, h) -> Size(w.toFloat(), h.toFloat()) },
                ),
            )
            // Wrong input (measure-capped) would incorrectly stay at 2048 even with decodeCap=0.
            assertEquals(
                2048 to 1536,
                resolveSessionNoLayoutFallbackDecodeTarget(hints.measureHint),
            )
        } finally {
            OhosImageLoadConfig.autoTargetIntrinsicCapPx = previousDecodeCap
            OhosImageLoadConfig.autoTargetMaxMeasureHintPx = previousMeasureCap
        }
    }

    @Test
    fun layoutReportBucketsAndFlagsTarget() {
        val target = OhosImageDecodeTarget()
        assertNull(target.widthPx)
        assertNull(target.heightPx)
        assertFalse(target.layoutReported)

        target.updateDecodeTargetSize(300, 480, fromLayout = true)
        assertEquals(304, target.widthPx)
        assertEquals(480, target.heightPx)
        assertTrue(target.layoutReported)

        // Once layout has reported, non-layout updates must NOT override the layout size.
        target.updateDecodeTargetSize(100, 100, fromLayout = false)
        assertEquals(304, target.widthPx)
        assertEquals(480, target.heightPx)
        assertTrue(target.layoutReported)
    }

    @Test
    fun targetIgnoresNonPositiveSize() {
        val target = OhosImageDecodeTarget()
        target.updateDecodeTargetSize(0, 480, fromLayout = true)
        assertNull(target.widthPx)
        target.updateDecodeTargetSize(300, -1, fromLayout = true)
        assertNull(target.widthPx)
        assertFalse(target.layoutReported)
    }

    /**
     * Ordinary LazyColumn + Image(painter) without explicit height: Unspecified intrinsic →
     * measured 0 height → onSizeChanged cannot seed decode target → stays blank forever.
     * Encoded header measure hint breaks the deadlock so layout can report a positive size.
     */
    @Test
    fun unsizedLazyColumnItem_needsHeaderMeasureHint_toBecomeVisible() {
        assertNull(
            resolveAutoTargetMeasureHint(
                stableIntrinsicHint = null,
                peekedEncodedSize = null,
                maxMeasureHintPx = 2048,
            ),
        )
        val hint =
            resolveAutoTargetMeasureHint(
                stableIntrinsicHint = null,
                peekedEncodedSize = 200 to 100,
                maxMeasureHintPx = 2048,
            )
        assertEquals(Size(200f, 100f), hint)

        // No hint: Lazy reports 0-height → ignored (deadlock).
        val blankTarget = OhosImageDecodeTarget()
        blankTarget.updateDecodeTargetSize(widthPx = 360, heightPx = 0, fromLayout = true)
        assertNull(blankTarget.widthPx)
        assertFalse(
            shouldStartOhosResourceDecode(
                useAutoLayoutTarget = true,
                targetReady = resolveTargetSizeState(blankTarget.widthPx, blankTarget.heightPx) ==
                    TargetSizeState.READY,
                visibilityTarget = null,
            ),
        )

        // Header hint → painter intrinsic non-zero → Lazy measures height → layout seeds target.
        val target = OhosImageDecodeTarget()
        val painter =
            OhosAutoTargetPainter(
                decodeTarget = target,
                bitmap = null,
                intrinsicHint = hint,
                preferIntrinsicHintAfterDecode = true,
            )
        assertEquals(Size(200f, 100f), painter.intrinsicSize)
        // Parent width 360 with 2:1 aspect → height 180.
        target.updateDecodeTargetSize(widthPx = 360, heightPx = 180, fromLayout = true)
        assertEquals(TargetSizeState.READY, resolveTargetSizeState(target.widthPx, target.heightPx))
        assertTrue(
            shouldStartOhosResourceDecode(
                useAutoLayoutTarget = true,
                targetReady = true,
                visibilityTarget = null,
            ),
        )

        // Caller stable hint still wins over peek.
        assertEquals(
            Size(64f, 32f),
            resolveAutoTargetMeasureHint(
                stableIntrinsicHint = Size(64f, 32f),
                peekedEncodedSize = 200 to 100,
                maxMeasureHintPx = 2048,
            ),
        )
    }

    @Test
    fun shouldStartDecodeHonoursReadinessAndVisibility() {
        val eager = OhosImageDecodeTarget()
        assertFalse(eager.shouldStartDecode(targetReady = false))
        assertTrue(eager.shouldStartDecode(targetReady = true))

        val lazyTarget = OhosImageDecodeTarget(requireVisibleForDecode = true)
        assertFalse(lazyTarget.visibleForDecode, "visible-gated target starts hidden")
        assertFalse(lazyTarget.shouldStartDecode(targetReady = true))
        lazyTarget.visibleForDecode = true
        assertFalse(lazyTarget.shouldStartDecode(targetReady = false))
        assertTrue(lazyTarget.shouldStartDecode(targetReady = true))
    }

    @Test
    fun autoDecodeModifierForNonAutoPainterIsIdentity() {
        val plain =
            object : Painter() {
                override val intrinsicSize: Size
                    get() = Size(1f, 1f)

                override fun DrawScope.onDraw() = Unit
            }
        assertSame(Modifier, buildOhosAutoDecodeModifier(plain, decodeOnlyWhenVisible = false))
        assertSame(Modifier, buildOhosAutoDecodeModifier(plain, decodeOnlyWhenVisible = true))
    }
}
