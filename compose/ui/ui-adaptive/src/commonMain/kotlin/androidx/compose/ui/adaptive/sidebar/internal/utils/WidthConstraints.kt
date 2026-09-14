/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar.internal.utils

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Width constraint utility for sidebar width validation and clamping.
 */
internal object WidthConstraints {
    fun constrain(width: Dp, minWidth: Dp, maxWidth: Dp): Dp {
        return when {
            width < minWidth -> minWidth
            width > maxWidth -> maxWidth
            else -> width
        }
    }
}
