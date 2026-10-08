/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

import kotlin.math.min

// On OHOS/fusion, far-left taps on RTL lines already yield the line-end glyph from Skiko; snap_left
// (leftX + 1) pulls the caret back toward the line start. Preserve the glyph when the tap is left
// of the measured content band and Skiko already points at or past the line end.
internal actual fun outsideLineRtlLeftCaretOverride(
    positionX: Float,
    glyphPosition: Int,
    lineLeft: Float,
    lineRight: Float,
    lineEndIndex: Int,
    textLength: Int,
    paragraphIsRtl: Boolean,
): Int? {
    if (!paragraphIsRtl) return null
    val contentMin = min(lineLeft, lineRight)
    if (positionX >= contentMin) return null
    if (glyphPosition < lineEndIndex && glyphPosition < textLength) return null
    return glyphPosition.coerceAtMost(textLength)
}
