/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.interop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset

/** The host and Compose root positions are both in pixels; keep the native overlay in that space. */
internal fun interopWindowPositionPx(
    originInComposeRootPx: Offset,
    hostWindowOffsetPx: IntOffset,
): Offset = originInComposeRootPx + Offset(hostWindowOffsetPx.x.toFloat(), hostWindowOffsetPx.y.toFloat())
