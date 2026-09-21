/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalArkUIViewController

@Composable
internal actual fun NotifySplitModeActive() {
    val controller = LocalArkUIViewController.current
    SideEffect { controller.setSplitModeEnabled(true) }
    DisposableEffect(controller) {
        onDispose { controller.setSplitModeEnabled(false) }
    }
}
