/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * Android empty stub implementation of [ShareManager].
 *
 * The real Android implementation is intentionally not provided in this build.
 * All operations return [ShareResult.Failed] and [isShareAvailable] returns `false`.
 */
actual class ShareManager internal constructor() {

    actual suspend fun share(item: ShareItem, config: ShareConfig): ShareResult =
        ShareResult.Failed("ShareManager is not implemented on Android")

    actual suspend fun shareMultiple(
        items: List<ShareItem>, config: ShareConfig
    ): ShareResult = ShareResult.Failed("ShareManager is not implemented on Android")

    actual fun isShareAvailable(): Boolean = false
}

@Composable
actual fun rememberShareManager(): ShareManager {
    return remember { ShareManager() }
}
