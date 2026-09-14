/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
actual fun CameraPreview(
    @Suppress("UNUSED_PARAMETER") controller: CameraController,
    modifier: Modifier,
    content: (@Composable () -> Unit)?,
) {
    // Android does not deliver camera capability in this phase; keep a compile placeholder.
    Box(modifier = modifier) {
        content?.invoke()
    }
}
