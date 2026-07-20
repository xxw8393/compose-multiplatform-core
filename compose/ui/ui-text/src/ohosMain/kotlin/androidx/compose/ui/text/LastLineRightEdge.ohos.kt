/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

// Fusion Renderer omits the last glyph box from the range used by SkiaParagraph. The measured line
// edge still covers the full text, so use it when it extends beyond the rectangles-based edge.
internal actual fun lastLineRightEdge(rectsRight: Float?, lineRight: Float): Float =
    maxOf(rectsRight ?: lineRight, lineRight)
