/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.res.internal.OhosAssetReader

/** Reads the split mode config file from OHOS packaged assets. */
internal actual fun readConfigFileContent(fileName: String): String? {
    val bytes = runCatching { OhosAssetReader.readFromAnyRegistered(fileName) }.getOrNull()
    if (bytes == null) {
        kLog.w(
            "SplitModeConfigLoader: Optional config file '$fileName' not found on OHOS, " +
                "continuing with default split mode config."
        )
        return null
    }
    return bytes.decodeToString()
}

internal actual fun loadSplitModeConfigFromPlatform(): SplitModeConfig? =
    SplitModeConfigLoader.loadFromFile()
