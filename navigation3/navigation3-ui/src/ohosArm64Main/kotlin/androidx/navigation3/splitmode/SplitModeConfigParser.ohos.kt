/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.kLog

/**
 * HarmonyOS implementation of the config parsing bridge.
 *
 * Extracts the `common.splitOptions` object from the raw `multi_device_config.json`
 * content, flattens its top-level fields, and runs them through the full
 * [SplitModeConfigValidator]. The parser and validator themselves live in this
 * source set — they are HarmonyOS-side concerns per the platform-boundary design.
 */
internal actual fun parseAndValidateSplitModeConfig(jsonContent: String): SplitModeConfig? {
    val splitOptionsJson =
        extractObjectByPath(json = jsonContent, fieldPath = listOf("common", "splitOptions"))
    if (splitOptionsJson == null) {
        kLog.w("SplitModeConfigLoader: Missing 'common.splitOptions' config object")
        return null
    }

    val fieldValues = SplitModeJsonParser.parseJsonObjectFields(splitOptionsJson) ?: emptyMap()
    val validationResult = SplitModeConfigValidator.validate(fieldValues)
    validationResult.warnings.forEach { kLog.w("SplitModeConfigLoader: Warning: $it") }
    if (validationResult.errors.isNotEmpty()) {
        validationResult.errors.forEach { kLog.e("SplitModeConfigLoader: Error: $it") }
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
