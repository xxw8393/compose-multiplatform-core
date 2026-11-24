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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DelegatingImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.GpuImageBitmapDrawGate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapAutoDecodeModifierBridge
import androidx.compose.ui.graphics.ImageBitmapComposeBridge
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import kotlin.concurrent.Volatile

/**
 * Stable [ImageBitmap] host for session remember + [Image](bitmap=…) auto-target.
 *
 * [androidx.compose.foundation.Image] uses [ImageBitmapComposeBridge] /
 * [ImageBitmapAutoDecodeModifierBridge] to draw via [OhosSessionHostAutoTargetPainter] and attach
 * [layoutModifier]; pixel ops forward to [displayBitmap]. Display swaps are snapshot-state reads
 * inside the painter (no painter recreate).
 */
internal class OhosSessionAutoTargetImageBitmap(
    val decodeTarget: OhosImageDecodeTarget,
    layoutModifier: Modifier,
    intrinsicHint: Size?,
    /**
     * Raw encoded header size (uncapped). Canvas no-layout decode applies
     * [OhosImageLoadConfig.autoTargetIntrinsicCapPx] to this — not to [intrinsicHint]
     * (which may already be shrunk by [OhosImageLoadConfig.autoTargetMaxMeasureHintPx]).
     */
    encodedIntrinsicSize: Size? = null,
    initialDisplay: ImageBitmap,
) : ImageBitmap, DelegatingImageBitmap {
    var layoutModifier: Modifier by mutableStateOf(layoutModifier)

    var intrinsicHint: Size? by mutableStateOf(intrinsicHint)
        private set

    var encodedIntrinsicSize: Size? by mutableStateOf(encodedIntrinsicSize)
        private set

    private var displayState by mutableStateOf(initialDisplay)

    val displayBitmap: ImageBitmap
        get() = displayState

    override val underlyingImageBitmap: ImageBitmap
        get() = displayState

    fun updateDisplay(bitmap: ImageBitmap) {
        if (displayState === bitmap) return
        displayState = bitmap
    }

    fun updateIntrinsicHint(hint: Size?) {
        if (intrinsicHint == hint) return
        intrinsicHint = hint
    }

    fun updateEncodedIntrinsicSize(size: Size?) {
        if (encodedIntrinsicSize == size) return
        encodedIntrinsicSize = size
    }

    fun updateLayoutModifier(modifier: Modifier) {
        if (layoutModifier === modifier) return
        layoutModifier = modifier
    }

    override val width: Int
        get() = displayState.width

    override val height: Int
        get() = displayState.height

    override val colorSpace: ColorSpace
        get() = displayState.colorSpace

    override val hasAlpha: Boolean
        get() = displayState.hasAlpha

    override val config: ImageBitmapConfig
        get() = displayState.config

    override fun readPixels(
        buffer: IntArray,
        startX: Int,
        startY: Int,
        width: Int,
        height: Int,
        bufferOffset: Int,
        stride: Int,
    ) {
        displayState.readPixels(buffer, startX, startY, width, height, bufferOffset, stride)
    }

    override fun prepareToDraw() {
        // Do not seed no-layout fallback here: prepareToDraw can run before Image's
        // ohosImageBitmapAutoDecode DisposableEffect attaches the layout consumer, which would
        // start a capped decode and then a second layout-sized decode. Direct Canvas.drawImage
        // seeds from [seedDecodeTargetForDirectDraw] via GpuImageBitmapDrawGate; Image(bitmap)
        // Painter.onDraw also calls it when there is still no layout consumer.
        displayState.prepareToDraw()
    }

    /**
     * Single no-layout decode-size entry for both Painter.onDraw and direct [Canvas.drawImage]
     * (SkiaBackedCanvas → [GpuImageBitmapDrawGate.notifyBeforeNoCopyDraw]).
     *
     * Prefer a real destination larger than the pending 1×1 placeholder; otherwise use the capped
     * intrinsic hint. No-ops once a layout consumer attached or a size was already reported.
     */
    internal fun seedDecodeTargetForDirectDraw(drawWidthPx: Int, drawHeightPx: Int) {
        if (decodeTarget.hasLayoutConsumer || decodeTarget.layoutReported || decodeTarget.widthPx != null) {
            return
        }
        // Canvas.drawImage(bitmap) uses image.width/height as dst; while still on the 1×1
        // placeholder that is not a useful decode target — fall through to decode-cap on
        // **raw** encoded size (not the measure-capped intrinsicHint).
        if (drawWidthPx > 1 && drawHeightPx > 1) {
            decodeTarget.updateDecodeTargetSize(drawWidthPx, drawHeightPx, fromLayout = false)
            return
        }
        val sourceForDecodeCap = encodedIntrinsicSize ?: intrinsicHint
        val fallback = resolveSessionNoLayoutFallbackDecodeTarget(sourceForDecodeCap) ?: return
        decodeTarget.updateDecodeTargetSize(fallback.first, fallback.second, fromLayout = false)
    }
}

/**
 * Reads [OhosSessionAutoTargetImageBitmap] snapshot state each draw so display/hint updates do not
 * require recreating the [Painter] instance.
 */
internal class OhosSessionHostAutoTargetPainter(
    private val host: OhosSessionAutoTargetImageBitmap,
    private val filterQuality: FilterQuality = FilterQuality.Low,
) : Painter() {
    private var localAlpha = 1f
    private var localColorFilter: ColorFilter? = null

    override val intrinsicSize: Size
        get() {
            // Prefer full encoded layout hint so unsized Image (e.g. stack+offset) does not
            // collapse to the pending-decode cap. Decoded bitmap size is for pixels only.
            val hint = host.intrinsicHint
            if (hint != null && hint.width > 0f && hint.height > 0f) return hint
            val bmp = host.displayBitmap
            return if (bmp.width > 1 && bmp.height > 1) {
                Size(bmp.width.toFloat(), bmp.height.toFloat())
            } else {
                Size.Unspecified
            }
        }

    override fun applyAlpha(alpha: Float): Boolean {
        localAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        localColorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        // Image(bitmap) attaches a layout consumer before draw, so seed stays idle there.
        // Direct Canvas.drawImage seeds via GpuImageBitmapDrawGate instead (see install below).
        host.seedDecodeTargetForDirectDraw(
            size.width.fastRoundToInt(),
            size.height.fastRoundToInt(),
        )
        val bmp = host.displayBitmap
        drawImage(
            image = bmp,
            dstSize = IntSize(
                size.width.fastRoundToInt(),
                size.height.fastRoundToInt(),
            ),
            alpha = localAlpha,
            colorFilter = localColorFilter,
            filterQuality = filterQuality,
        )
    }
}

@Volatile
private var imageBitmapComposeBridgeInstalled = false
private val imageBitmapComposeBridgeInstallLock = platformLockObject()

internal fun installOhosImageBitmapComposeBridge() {
    synchronized(imageBitmapComposeBridgeInstallLock) {
        if (imageBitmapComposeBridgeInstalled) return
        imageBitmapComposeBridgeInstalled = true
        ImageBitmapComposeBridge.contentKey = { null }
        ImageBitmapComposeBridge.createPainter = { bitmap, filterQuality ->
            createOhosAwareImageBitmapPainter(bitmap, filterQuality)
        }
        ImageBitmapAutoDecodeModifierBridge.resolve = { bitmap ->
            (bitmap as? OhosSessionAutoTargetImageBitmap)?.layoutModifier ?: Modifier
        }
        // Direct Canvas.drawImage / DrawScope.drawImage → SkiaBackedCanvas, not Painter.onDraw.
        val previousNotify = GpuImageBitmapDrawGate.notifyBeforeNoCopyDraw
        GpuImageBitmapDrawGate.notifyBeforeNoCopyDraw = { image, dstW, dstH ->
            previousNotify?.invoke(image, dstW, dstH)
            (image as? OhosSessionAutoTargetImageBitmap)
                ?.seedDecodeTargetForDirectDraw(dstW, dstH)
        }
    }
}

private fun createOhosAwareImageBitmapPainter(
    bitmap: ImageBitmap,
    filterQuality: FilterQuality,
): Painter {
    val host = bitmap as? OhosSessionAutoTargetImageBitmap
        ?: return BitmapPainter(bitmap, filterQuality = filterQuality)
    return OhosSessionHostAutoTargetPainter(host, filterQuality)
}
