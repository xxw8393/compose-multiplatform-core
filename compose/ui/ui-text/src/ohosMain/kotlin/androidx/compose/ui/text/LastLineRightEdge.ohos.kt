/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

// On OHOS/fusion getRectsForRange(start, endIndex - 1) omits the line's last glyph box, so the
// rects-based right edge falls one glyph short and pulls far-right taps to the second-to-last
// character. Clamp the last line's right edge up to the measured content width (lineRight), which
// covers the full line. maxOf only ever extends the edge, so where the rects edge is already
// correct (e.g. OHOS self-render) this is a no-op.
internal actual fun lastLineRightEdge(rectsRight: Float?, lineRight: Float): Float =
    maxOf(rectsRight ?: lineRight, lineRight)
