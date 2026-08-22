/*
 * Copyright 2026-2026 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.window.ComposeArkUIViewContainer

internal fun interface UiDvsyncStrategy {
    fun acquireForFling(container: ComposeArkUIViewContainer): (() -> Unit)?
}

/** Skia explicitly selects this strategy and never enters Fusion Renderer DVSync code. */
internal object NoOpUiDvsyncStrategy : UiDvsyncStrategy {
    override fun acquireForFling(container: ComposeArkUIViewContainer): (() -> Unit)? = null
}

fun ArkUIViewController.acquireUiDvsyncForFling(): (() -> Unit)? {
    val container = this as? ComposeArkUIViewContainer
    if (container == null) {
        kLog.w("Scrollable.Fling.ControllerBridge skipped reason=notComposeContainer")
        return null
    }
    return acquireRendererUiDvsyncForFling(container)
}
