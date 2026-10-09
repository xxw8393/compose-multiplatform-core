/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

internal actual fun outsideLineRtlLeftCaretOverride(
    positionX: Float,
    glyphPosition: Int,
    lineLeft: Float,
    lineRight: Float,
    lineEndIndex: Int,
    textLength: Int,
    paragraphIsRtl: Boolean,
): Int? = null
