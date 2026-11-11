/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.kLog

/**
 * Loads split mode configuration from a platform-specific asset file.
 *
 * The public declaration stays in commonMain; the parsing and validation of the raw
 * JSON content is delegated to [parseAndValidateSplitModeConfig], whose real
 * implementation lives in the HarmonyOS source set. On other platforms
 * [readConfigFileContent] returns null, so loading yields null without invoking
 * the parser.
 */
public object SplitModeConfigLoader {
    private const val TAG = "SplitModeConfigLoader"
    private const val DEFAULT_CONFIG_FILE = "cmp_assets/multi_device_config.json"

    public fun loadFromFile(fileName: String = DEFAULT_CONFIG_FILE): SplitModeConfig? {
        return try {
            val jsonContent = readConfigFileContent(fileName)
            if (jsonContent != null) {
                parseAndValidateSplitModeConfig(jsonContent)
            } else {
                null
            }
        } catch (e: Exception) {
            kLog.e("$TAG: Failed to load config: ${e.message}")
            null
        }
    }
}

/** Reads raw split mode config file contents on the current platform. */
internal expect fun readConfigFileContent(fileName: String): String?
