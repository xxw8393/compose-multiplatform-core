/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.window

import androidx.compose.runtime.Composable

@Composable
actual fun rememberWindowAvoidArea(type: AvoidAreaType): AvoidArea {
    return AvoidArea.Zero
}
