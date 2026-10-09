/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text

/**
 * When a tap lies to the left of the line content band, [SkiaParagraph.getOffsetForPosition] may
 * apply `snap_left` using `leftX + 1`, which overwrites a correct line-end [glyphPosition] on RTL
 * paragraphs (OHOS/fusion). Non-OHOS platforms return null and keep upstream snap behavior.
 *
 * @return caret offset to use instead of `snap_left`, or null to run the default snap.
 */
internal expect fun outsideLineRtlLeftCaretOverride(
    positionX: Float,
    glyphPosition: Int,
    lineLeft: Float,
    lineRight: Float,
    lineEndIndex: Int,
    textLength: Int,
    paragraphIsRtl: Boolean,
): Int?
