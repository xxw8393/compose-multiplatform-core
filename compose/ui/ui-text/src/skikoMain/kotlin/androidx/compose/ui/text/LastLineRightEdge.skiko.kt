/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

/**
 * Resolves the right edge of the paragraph's last line for click-to-offset correction.
 *
 * Real Skia implementations keep the rectangles-based edge. OHOS Fusion Renderer overrides this
 * value because its range query omits the last glyph box.
 */
internal expect fun lastLineRightEdge(rectsRight: Float?, lineRight: Float): Float
