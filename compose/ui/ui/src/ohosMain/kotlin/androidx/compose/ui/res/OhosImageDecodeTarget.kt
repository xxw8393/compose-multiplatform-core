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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.unit.IntSize

/** Layout-derived image decode target in physical pixels. */
class OhosImageDecodeTarget internal constructor(
    internal val requireVisibleForDecode: Boolean = false,
) {
    var widthPx: Int? by mutableStateOf(null)
    var heightPx: Int? by mutableStateOf(null)
    var visibleForDecode by mutableStateOf(!requireVisibleForDecode)
    internal var layoutReported: Boolean = false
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

internal fun OhosImageDecodeTarget.updateDecodeTargetSize(
    widthPx: Int,
    heightPx: Int,
    fromLayout: Boolean,
) {
    if (widthPx <= 0 || heightPx <= 0) return
    val bucketWidth = bucketDecodeTargetPx(widthPx)
    val bucketHeight = bucketDecodeTargetPx(heightPx)
    if (this.widthPx == bucketWidth && this.heightPx == bucketHeight) return
    this.widthPx = bucketWidth
    this.heightPx = bucketHeight
    if (fromLayout) layoutReported = true
}

internal fun OhosImageDecodeTarget.shouldStartDecode(targetReady: Boolean): Boolean {
    if (!targetReady) return false
    return !requireVisibleForDecode || visibleForDecode
}

fun Modifier.ohosImageDecodeTarget(target: OhosImageDecodeTarget): Modifier =
    onSizeChanged { size: IntSize ->
        target.updateDecodeTargetSize(size.width, size.height, fromLayout = true)
    }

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

fun Modifier.ohosImageDecodeLayout(
    painter: Painter,
    decodeOnlyWhenVisible: Boolean = false,
): Modifier = then(buildOhosAutoDecodeModifier(painter, decodeOnlyWhenVisible))
