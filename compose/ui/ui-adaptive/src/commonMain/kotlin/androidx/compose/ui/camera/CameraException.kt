/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.camera

class CameraException(
    val code: String,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

