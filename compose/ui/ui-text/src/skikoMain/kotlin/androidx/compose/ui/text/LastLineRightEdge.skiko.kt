/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

/**
 * Resolves the right edge (x, in pixels) of the paragraph's last line for the click-to-offset
 * workaround in [SkiaParagraph.getOffsetForPosition].
 *
 * The default (real-Skia) implementation returns the rects-based edge unchanged, so desktop,
 * darwin and web stay byte-identical to upstream. Backends whose `getRectsForRange(start,
 * endIndex - 1)` omits the line's last glyph box (OHOS) override this to clamp the edge up to the
 * measured line content width, so a tap to the right of the last line reaches the text end.
 *
 * Only the last line goes through this seam; non-last lines keep the original rects-based edge on
 * every platform (extending it there would resolve to the next line's start offset).
 *
 * @param rectsRight right edge of the last rect from `getRectsForRange`, or null when no rects.
 * @param lineRight measured line content width (`expectedLine.right`), used as the fallback.
 */
internal expect fun lastLineRightEdge(rectsRight: Float?, lineRight: Float): Float
