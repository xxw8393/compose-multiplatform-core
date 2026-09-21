/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.res

import androidx.compose.runtime.Composable

/**
 * Cross-platform sandbox file writer.
 *
 * Writes byte data to the platform sandbox cache directory and returns a file:// URI.
 * Provides foundational support for file/image/video sharing.
 *
 * Obtain an instance via [rememberSandboxFileWriter] in a Composable context.
 */
expect class SandboxFileWriter {
    /**
     * Write byte data to the platform sandbox cache directory.
     *
     * - HarmonyOS: Writes to context.cacheDir (POSIX C I/O, no Messenger involved)
     * - Android: Writes to context.cacheDir (java.io.File)
     * - iOS: Writes to NSTemporaryDirectory
     *
     * @param fileName File name, e.g. "image.png"
     * @param data File byte content
     * @return file:// URI on success, null on failure
     */
    fun writeToCache(fileName: String, data: ByteArray): String?
}

/**
 * Obtain a [SandboxFileWriter] instance in a Composable context.
 *
 * Internally handles platform context acquisition — developers need not worry about platform differences.
 */
@Composable
expect fun rememberSandboxFileWriter(): SandboxFileWriter
