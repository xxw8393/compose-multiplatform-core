/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.res

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * Android empty stub implementation of [SandboxFileWriter].
 *
 * The real Android implementation is intentionally not provided in this build.
 * [writeToCache] always returns `null`.
 */
actual class SandboxFileWriter internal constructor() {
    actual fun writeToCache(fileName: String, data: ByteArray): String? = null
}

@Composable
actual fun rememberSandboxFileWriter(): SandboxFileWriter {
    return remember { SandboxFileWriter() }
}
