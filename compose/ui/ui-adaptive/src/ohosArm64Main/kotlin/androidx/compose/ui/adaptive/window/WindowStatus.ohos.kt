/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.window

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.getWindowStatus as uiWindowGetWindowStatus

@Composable
internal actual fun getWindowStatus(): WindowStatusType {
    val uiStatus = uiWindowGetWindowStatus()
    return WindowStatusType.fromValue(uiStatus.value)
}
