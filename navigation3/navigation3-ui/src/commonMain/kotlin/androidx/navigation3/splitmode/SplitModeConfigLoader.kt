/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.kLog

/** Loads split mode configuration from a platform-specific asset file. */
public object SplitModeConfigLoader {
    private const val TAG = "SplitModeConfigLoader"
    private const val DEFAULT_CONFIG_FILE = "cmp_assets/multi_device_config.json"

    public fun loadFromFile(fileName: String = DEFAULT_CONFIG_FILE): SplitModeConfig? {
        return try {
            val jsonContent = readConfigFileContent(fileName)
            if (jsonContent != null) {
                parseJsonConfig(jsonContent)
            } else {
                null
            }
        } catch (e: Exception) {
            kLog.e("$TAG: Failed to load config: ${e.message}")
            null
        }
    }

    private fun parseJsonConfig(jsonContent: String): SplitModeConfig? {
        val splitOptionsJson =
            extractObjectByPath(json = jsonContent, fieldPath = listOf("common", "splitOptions"))
        if (splitOptionsJson == null) {
            kLog.w("$TAG: Missing 'common.splitOptions' config object")
            return null
        }

        val fieldValues = extractTopLevelFieldValues(splitOptionsJson)
        val validationResult = SplitModeConfigValidator.validate(fieldValues)
        validationResult.warnings.forEach { kLog.w("$TAG: Warning: $it") }
        if (validationResult.errors.isNotEmpty()) {
            validationResult.errors.forEach { kLog.e("$TAG: Error: $it") }
            return null
        }

        return validationResult.config
    }

    private fun extractObjectByPath(json: String, fieldPath: List<String>): String? {
        var current = json.trim()
        for (fieldName in fieldPath) {
            val fields = SplitModeJsonParser.parseJsonObjectFields(current) ?: return null
            val rawValue = fields[fieldName] ?: return null
            if (!rawValue.trim().startsWith("{")) {
                return null
            }
            current = rawValue
        }
        return current
    }

    private fun extractTopLevelFieldValues(jsonObject: String): Map<String, String> {
        return SplitModeJsonParser.parseJsonObjectFields(jsonObject) ?: emptyMap()
    }
}

/** Reads raw split mode config file contents on the current platform. */
internal expect fun readConfigFileContent(fileName: String): String?
