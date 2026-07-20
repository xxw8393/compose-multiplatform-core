/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

// region Ohos Code
package androidx.compose.foundation.lazy

import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalPlatformScreenReader

//import androidx.compose.ui.platform.LocalPlatformScreenReader

/**
 * A minimum number of preloaded elements to allow the iOS accessibility engine to traverse the
 * lazy list elements without delay for semantic tree reloads after scrolling.
 */
private const val SCREEN_READER_BEYOND_BOUNDS_ITEM_COUNT = 3

@OptIn(InternalComposeUiApi::class)
@Composable
internal actual fun defaultLazyListBeyondBoundsItemCount(): Int {
    return if (LocalPlatformScreenReader.current.isActive) {
        SCREEN_READER_BEYOND_BOUNDS_ITEM_COUNT
    } else {
        0
    }
}
//endregion