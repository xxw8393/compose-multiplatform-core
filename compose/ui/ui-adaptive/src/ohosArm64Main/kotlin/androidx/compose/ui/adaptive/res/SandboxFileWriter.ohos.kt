/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.res

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.platform.Context
import androidx.compose.ui.platform.LocalContext
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite

/**
 * HarmonyOS actual implementation of [SandboxFileWriter].
 * Uses POSIX C I/O (fopen/fwrite/fclose) to write directly to sandbox cache directory.
 * Does not use Messenger — cacheDir is read via NAPI property access.
 */
actual class SandboxFileWriter internal constructor(
    private val context: Context
) {
    @OptIn(ExperimentalForeignApi::class)
    actual fun writeToCache(fileName: String, data: ByteArray): String? {
        // Step 1: Read cacheDir via NAPI property (no ArkTS module loading, no Messenger)
        val cacheDir = JsEnv.getValueStringUtf8(
            JsEnv.getNamedProperty(context.rawValue, "cacheDir")
        ) ?: return null
        val filePath = "$cacheDir/$fileName"
        // Step 2: POSIX C fwrite (no data size limit)
        val file = fopen(filePath, "wb") ?: return null
        val written = data.usePinned { pinned ->
            fwrite(pinned.addressOf(0), 1u, data.size.toULong(), file)
        }
        fclose(file)
        return if (written.toLong() == data.size.toLong()) "file://$filePath" else null
    }
}

@Composable
actual fun rememberSandboxFileWriter(): SandboxFileWriter {
    val context = LocalContext.current
    return remember(context) { SandboxFileWriter(context) }
}
