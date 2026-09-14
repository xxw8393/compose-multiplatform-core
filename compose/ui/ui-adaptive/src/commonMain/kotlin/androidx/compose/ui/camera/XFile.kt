/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

import androidx.compose.runtime.Immutable

@Immutable
data class XFile(
    val path: String,
    val name: String = path.substringAfterLast('/').substringAfterLast('\\'),
    val mimeType: String? = null,
)
