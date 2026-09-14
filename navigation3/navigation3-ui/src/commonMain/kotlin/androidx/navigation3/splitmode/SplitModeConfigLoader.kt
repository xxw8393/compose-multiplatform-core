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

    public fun loadFromFile(
        fileName: String = DEFAULT_CONFIG_FILE
    ): SplitModeConfig? {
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
        val splitOptionsJson = extractObjectByPath(
            json = jsonContent,
            fieldPath = listOf("common", "splitOptions")
        )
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
            val fields = parseTopLevelObjectFields(current) ?: return null
            val rawValue = fields[fieldName] ?: return null
            if (!rawValue.trim().startsWith("{")) {
                return null
            }
            current = rawValue
        }
        return current
    }

    private fun extractTopLevelFieldValues(jsonObject: String): Map<String, String> {
        return parseTopLevelObjectFields(jsonObject) ?: emptyMap()
    }

    private fun parseTopLevelObjectFields(jsonObject: String): Map<String, String>? {
        val text = jsonObject.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) {
            return null
        }
        val result = linkedMapOf<String, String>()
        var index = 1

        while (index < text.length - 1) {
            index = skipWhitespaceAndCommas(text, index)
            if (index >= text.length - 1) break
            if (text[index] == '}') break
            if (text[index] != '"') return null

            val (fieldName, keyEndExclusive) = readJsonString(text, index) ?: return null
            index = skipWhitespace(text, keyEndExclusive)
            if (index >= text.length || text[index] != ':') return null

            val valueStart = skipWhitespace(text, index + 1)
            val valueEndExclusive = findValueEndExclusive(text, valueStart)
            if (valueEndExclusive <= valueStart) return null
            result[fieldName] = text.substring(valueStart, valueEndExclusive).trim()
            index = valueEndExclusive
        }
        return result
    }

    private fun skipWhitespaceAndCommas(text: String, start: Int): Int {
        var index = start
        while (index < text.length && (text[index].isWhitespace() || text[index] == ',')) {
            index++
        }
        return index
    }

    private fun skipWhitespace(text: String, start: Int): Int {
        var index = start
        while (index < text.length && text[index].isWhitespace()) {
            index++
        }
        return index
    }

    private fun readJsonString(text: String, quoteIndex: Int): Pair<String, Int>? {
        if (quoteIndex >= text.length || text[quoteIndex] != '"') return null
        val buffer = StringBuilder()
        var index = quoteIndex + 1
        var escaping = false
        while (index < text.length) {
            val ch = text[index]
            if (escaping) {
                buffer.append(ch)
                escaping = false
            } else {
                when (ch) {
                    '\\' -> escaping = true
                    '"' -> return buffer.toString() to (index + 1)
                    else -> buffer.append(ch)
                }
            }
            index++
        }
        return null
    }

    private fun findValueEndExclusive(text: String, startIndex: Int): Int {
        var index = startIndex
        var inString = false
        var escaping = false
        var braceDepth = 0
        var bracketDepth = 0

        while (index < text.length) {
            val ch = text[index]
            when {
                escaping -> escaping = false
                ch == '\\' && inString -> escaping = true
                ch == '"' -> inString = !inString
                !inString && ch == '{' -> braceDepth++
                !inString && ch == '}' -> {
                    if (braceDepth == 0 && bracketDepth == 0) return index
                    braceDepth--
                }
                !inString && ch == '[' -> bracketDepth++
                !inString && ch == ']' -> bracketDepth--
                !inString && ch == ',' && braceDepth == 0 && bracketDepth == 0 -> return index
            }
            index++
        }
        return index
    }
}

/** Reads raw split mode config file contents on the current platform. */
internal expect fun readConfigFileContent(fileName: String): String?
