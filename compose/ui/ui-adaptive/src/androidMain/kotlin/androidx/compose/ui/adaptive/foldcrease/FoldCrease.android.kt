/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.foldcrease

import androidx.compose.runtime.Composable

/**
 * Get fold crease area information (Android implementation)
 *
 * Android implementation returns a default FoldCreaseArea with FOLD_STATUS_UNKNOWN.
 * For actual fold detection on Android, use WindowInfoTracker and FoldingFeature APIs.
 *
 * @return FoldCreaseArea with FOLD_STATUS_UNKNOWN state
 */
@Composable
actual fun rememberFoldCreaseArea(): FoldCreaseArea {
    return FoldCreaseArea.Zero
}
