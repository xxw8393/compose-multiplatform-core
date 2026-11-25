/*
 * Copyright 2025 The Android Open Source Project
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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.unit.IntSize

/**
 * Layout-derived decode target in **pixels**.
 *
 * Layout size via [Modifier.ohosImageDecodeLayout] / bundled [OhosPainterResource.modifier].
 * [OhosAutoTargetPainter] falls back to draw size when layout was not reported.
 */
class OhosImageDecodeTarget internal constructor(
    internal val requireVisibleForDecode: Boolean = false,
) {
    var widthPx: Int? by mutableStateOf(null)
    var heightPx: Int? by mutableStateOf(null)
    /** When [requireVisibleForDecode], decode runs only while this is true. */
    var visibleForDecode by mutableStateOf(!requireVisibleForDecode)
    /** Set when [updateDecodeTargetSize] received a layout-time size. */
    internal var layoutReported: Boolean = false

    /**
     * Number of composed layout reporters ([Modifier.ohosImageDecodeTarget] /
     * [Modifier.ohosImageBitmapAutoDecode]). Canvas.drawImage never attaches these; Image(bitmap)
     * does via [androidx.compose.ui.graphics.ImageBitmapAutoDecodeModifierBridge].
     */
    private var layoutConsumerCount by mutableIntStateOf(0)

    internal val hasLayoutConsumer: Boolean
        get() = layoutConsumerCount > 0

    internal fun attachLayoutConsumer() {
        layoutConsumerCount++
    }

    internal fun detachLayoutConsumer() {
        if (layoutConsumerCount > 0) layoutConsumerCount--
    }
}

@Composable
fun rememberOhosImageDecodeTarget(
    decodeOnlyWhenVisible: Boolean = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
): OhosImageDecodeTarget = remember(decodeOnlyWhenVisible) {
    OhosImageDecodeTarget(requireVisibleForDecode = decodeOnlyWhenVisible)
}

internal fun bucketDecodeTargetPx(
    value: Int,
    step: Int = OhosImageLoadConfig.decodeSizeBucketPx,
): Int {
    if (value <= 0) return 0
    val safeStep = if (step > 0) step else 16
    return ((value + safeStep - 1) / safeStep) * safeStep
}

internal fun bucketDecodeTargetSize(widthPx: Int, heightPx: Int): Pair<Int, Int> =
    bucketDecodeTargetPx(widthPx) to bucketDecodeTargetPx(heightPx)

/**
 * Caps an encoded size when [capPx] > 0; [capPx] <= 0 keeps the source size.
 *
 * Call sites must pass the **appropriate** source:
 * - measure / [OhosSessionAutoTargetImageBitmap.intrinsicHint] → [OhosImageLoadConfig.autoTargetMaxMeasureHintPx]
 * - Canvas no-layout decode fallback → raw header + [OhosImageLoadConfig.autoTargetIntrinsicCapPx]
 *   (never feed an already measure-capped size into the decode-cap path).
 */
internal fun capEncodedIntrinsicHint(srcWidth: Int, srcHeight: Int, capPx: Int): Size {
    if (srcWidth <= 0 || srcHeight <= 0) return Size.Unspecified
    if (capPx <= 0) return Size(srcWidth.toFloat(), srcHeight.toFloat())
    val longEdge = maxOf(srcWidth, srcHeight)
    if (longEdge <= capPx) return Size(srcWidth.toFloat(), srcHeight.toFloat())
    val scale = capPx.toFloat() / longEdge.toFloat()
    return Size(srcWidth * scale, srcHeight * scale)
}

internal fun OhosImageDecodeTarget.updateDecodeTargetSize(
    widthPx: Int,
    heightPx: Int,
    fromLayout: Boolean,
) {
    if (widthPx <= 0 || heightPx <= 0) return
    if (layoutReported && !fromLayout) return
    val (bucketW, bucketH) = bucketDecodeTargetSize(widthPx, heightPx)
    if (this.widthPx == bucketW && this.heightPx == bucketH) return
    this.widthPx = bucketW
    this.heightPx = bucketH
    if (fromLayout) layoutReported = true
}

internal fun OhosImageDecodeTarget.shouldStartDecode(targetReady: Boolean): Boolean {
    if (!targetReady) return false
    if (!requireVisibleForDecode) return true
    return visibleForDecode
}

/**
 * Reports laid-out size to [target] (bucketed). Use with explicit [rememberOhosImageDecodeTarget].
 *
 * Also marks [target] as having a layout consumer so session auto-target can distinguish
 * Image(bitmap) (wait for measure) from Canvas.drawImage (capped fallback, no wall-clock guess).
 */
fun Modifier.ohosImageDecodeTarget(target: OhosImageDecodeTarget): Modifier =
    composed {
        DisposableEffect(target) {
            target.attachLayoutConsumer()
            onDispose { target.detachLayoutConsumer() }
        }
        Modifier.onSizeChanged { size: IntSize ->
            target.updateDecodeTargetSize(size.width, size.height, fromLayout = true)
        }
    }

/**
 * Gates decode until the node intersects the viewport (Lazy: layout may prefetch, decode waits).
 */
fun Modifier.ohosDecodeWhenVisible(target: OhosImageDecodeTarget): Modifier =
    onVisibilityChanged(minFractionVisible = 0.01f) { visible ->
        target.visibleForDecode = visible
    }

internal fun buildOhosAutoDecodeModifier(
    painter: Painter,
    decodeOnlyWhenVisible: Boolean,
): Modifier {
    val autoPainter = painter as? OhosAutoTargetPainter ?: return Modifier
    var modifier = Modifier.ohosImageDecodeTarget(autoPainter.decodeTarget)
    if (decodeOnlyWhenVisible || autoPainter.decodeTarget.requireVisibleForDecode) {
        modifier = modifier.then(Modifier.ohosDecodeWhenVisible(autoPainter.decodeTarget))
    }
    return modifier
}

/**
 * Layout-time target reporting for legacy [painterResource] auto mode.
 *
 * Prefer [rememberOhosPainterResource] which bundles the same modifier.
 */
fun Modifier.ohosImageDecodeLayout(
    painter: Painter,
    decodeOnlyWhenVisible: Boolean = false,
): Modifier = then(buildOhosAutoDecodeModifier(painter, decodeOnlyWhenVisible))

/**
 * Layout (+ optional visibility) reporting for `OhosImageBitmapResource` / session bitmap
 * auto-target. Same gate as [buildOhosAutoDecodeModifier], but driven by a decode target instead
 * of a painter so `Image(bitmap=…)` can opt into auto-target without a painter instance.
 */
fun Modifier.ohosImageBitmapAutoDecode(
    target: OhosImageDecodeTarget,
    decodeOnlyWhenVisible: Boolean = false,
): Modifier {
    var result: Modifier = ohosImageDecodeTarget(target)
    if (decodeOnlyWhenVisible || target.requireVisibleForDecode) {
        result = result.ohosDecodeWhenVisible(target)
    }
    return result
}
