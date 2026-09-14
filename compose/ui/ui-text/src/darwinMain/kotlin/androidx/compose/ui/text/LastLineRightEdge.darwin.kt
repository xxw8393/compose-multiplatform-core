/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

// Real Skia's getRectsForRange already reaches the line content edge, so the original rects-based
// right edge is correct here. Keep the upstream behavior byte-identical.
internal actual fun lastLineRightEdge(rectsRight: Float?, lineRight: Float): Float =
    rectsRight ?: lineRight
