/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

internal object SplitModeConfigValidator {

    private val allowedFields = setOf(
        "enableWideWindowSplit",
        "enableSquareWindowSplit",
        "homePage",
        "fullScreenPages",
        "enableReducedContainerSize",
        "supportLandscapeFullscreen"
    )

    fun validate(fieldValues: Map<String, String>): ValidationResult {
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        fieldValues.keys
            .filterNot { it in allowedFields }
            .forEach { warnings += "Unknown config field '$it' will be ignored." }

        val enableWideWindowSplit = parseBooleanField(
            fieldValues = fieldValues,
            fieldName = "enableWideWindowSplit",
            errors = errors
        ) ?: false

        val enableSquareWindowSplit = parseBooleanField(
            fieldValues = fieldValues,
            fieldName = "enableSquareWindowSplit",
            errors = errors
        ) ?: false

        val homePage = parseNullableStringField(
            fieldValues = fieldValues,
            fieldName = "homePage",
            errors = errors,
            warnings = warnings
        )

        val fullScreenPages = parseStringListField(
            fieldValues = fieldValues,
            fieldName = "fullScreenPages",
            errors = errors,
            warnings = warnings
        )

        val enableReducedContainerSize = parseBooleanField(
            fieldValues = fieldValues,
            fieldName = "enableReducedContainerSize",
            errors = errors
        ) ?: false

        val supportLandscapeFullscreen = parseBooleanField(
            fieldValues = fieldValues,
            fieldName = "supportLandscapeFullscreen",
            errors = errors
        ) ?: false

        if (errors.isNotEmpty()) {
            return ValidationResult(config = null, warnings = warnings, errors = errors)
        }

        val config = SplitModeConfig(
            enableWideWindowSplit = enableWideWindowSplit,
            enableSquareWindowSplit = enableSquareWindowSplit,
            homePage = homePage,
            fullScreenPages = fullScreenPages,
            enableReducedContainerSize = enableReducedContainerSize,
            supportLandscapeFullscreen = supportLandscapeFullscreen
        )

        return ValidationResult(config = config, warnings = warnings, errors = emptyList())
    }

    private fun parseBooleanField(
        fieldValues: Map<String, String>,
        fieldName: String,
        errors: MutableList<String>
    ): Boolean? {
        val rawValue = fieldValues[fieldName] ?: return null
        return when (rawValue) {
            "true" -> true
            "false" -> false
            else -> {
                errors += "Field '$fieldName' must be a boolean, but was: $rawValue"
                null
            }
        }
    }

    private fun parseNullableStringField(
        fieldValues: Map<String, String>,
        fieldName: String,
        errors: MutableList<String>,
        warnings: MutableList<String>
    ): String? {
        val rawValue = fieldValues[fieldName] ?: return null
        if (rawValue == "null") return null
        if (rawValue.length < 2 || rawValue.first() != '"' || rawValue.last() != '"') {
            errors += "Field '$fieldName' must be a string or null, but was: $rawValue"
            return null
        }

        val parsedValue = rawValue.substring(1, rawValue.length - 1).trim()
        if (parsedValue.isEmpty()) {
            warnings += "Field '$fieldName' is blank and will be treated as null."
            return null
        }
        return parsedValue
    }

    private fun parseStringListField(
        fieldValues: Map<String, String>,
        fieldName: String,
        errors: MutableList<String>,
        warnings: MutableList<String>
    ): List<String> {
        val rawValue = fieldValues[fieldName] ?: return emptyList()
        if (!rawValue.startsWith("[") || !rawValue.endsWith("]")) {
            errors += "Field '$fieldName' must be an array of strings, but was: $rawValue"
            return emptyList()
        }

        val arrayContent = rawValue.substring(1, rawValue.length - 1).trim()
        if (arrayContent.isEmpty()) return emptyList()

        val items = mutableListOf<String>()
        var index = 0
        while (index < arrayContent.length) {
            while (index < arrayContent.length && (arrayContent[index].isWhitespace() || arrayContent[index] == ',')) {
                index++
            }
            if (index >= arrayContent.length) break
            if (arrayContent[index] != '"') {
                errors += "Field '$fieldName' must contain only strings, but found: ${arrayContent.substring(index)}"
                return emptyList()
            }

            val start = index + 1
            var end = start
            var escaping = false
            while (end < arrayContent.length) {
                val ch = arrayContent[end]
                when {
                    escaping -> escaping = false
                    ch == '\\' -> escaping = true
                    ch == '"' -> break
                }
                end++
            }
            if (end >= arrayContent.length) {
                errors += "Field '$fieldName' contains an unterminated string value."
                return emptyList()
            }

            val value = arrayContent.substring(start, end).trim()
            if (value.isEmpty()) {
                warnings += "Field '$fieldName' contains a blank page name that will be ignored."
            } else {
                items += value
            }
            index = end + 1
        }

        val deduplicated = LinkedHashSet(items).toList()
        if (deduplicated.size != items.size) {
            warnings += "Field '$fieldName' contains duplicate page names; duplicates were removed."
        }
        return deduplicated
    }

    internal data class ValidationResult(
        val config: SplitModeConfig?,
        val warnings: List<String>,
        val errors: List<String>
    )
}
