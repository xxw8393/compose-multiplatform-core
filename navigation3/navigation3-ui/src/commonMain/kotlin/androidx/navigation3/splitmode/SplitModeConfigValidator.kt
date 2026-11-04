/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.Color

internal object SplitModeConfigValidator {

    private val allowedFields =
        setOf(
            "enableWideWindowSplit",
            "enableSquareWindowSplit",
            "wideSplit",
            "squareSplit",
            "homePage",
            "fullScreenPages",
            "enableReducedContainerSize",
            "supportLandscapeFullscreen",
            "homeNavigationId",
            "disablePlaceholder",
            "disableDivider",
            "splitDividerColor",
            // Page-flow fields:
            "mode",
            "relatedPage",
            "transPages",
            "pagePairs",
        )

    fun validate(fieldValues: Map<String, String>): ValidationResult {
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        fieldValues.keys
            .filterNot { it in allowedFields }
            .forEach { warnings += "Unknown config field '$it' will be ignored." }

        val enableWideWindowSplit =
            parseBooleanField(
                fieldValues = fieldValues,
                fieldName = "enableWideWindowSplit",
                errors = errors,
            ) ?: false

        val enableSquareWindowSplit =
            parseBooleanField(
                fieldValues = fieldValues,
                fieldName = "enableSquareWindowSplit",
                errors = errors,
            ) ?: false

        val wideSplit =
            parseSplitPaneOptions(
                rawValue = fieldValues["wideSplit"],
                fieldName = "wideSplit",
                warnings = warnings,
            )

        val squareSplit =
            parseSplitPaneOptions(
                rawValue = fieldValues["squareSplit"],
                fieldName = "squareSplit",
                warnings = warnings,
            )

        val homePage =
            parseNullableStringField(
                fieldValues = fieldValues,
                fieldName = "homePage",
                errors = errors,
                warnings = warnings,
            )

        val fullScreenPages =
            parseStringListField(
                fieldValues = fieldValues,
                fieldName = "fullScreenPages",
                errors = errors,
                warnings = warnings,
            )

        val enableReducedContainerSize =
            parseBooleanField(
                fieldValues = fieldValues,
                fieldName = "enableReducedContainerSize",
                errors = errors,
            ) ?: false

        val supportLandscapeFullscreen =
            parseBooleanField(
                fieldValues = fieldValues,
                fieldName = "supportLandscapeFullscreen",
                errors = errors,
            ) ?: false

        val homeNavigationId = parseNullableStringField(
            fieldValues = fieldValues,
            fieldName = "homeNavigationId",
            errors = errors,
            warnings = warnings
        )

        val disablePlaceholder = parseBooleanField(
            fieldValues = fieldValues,
            fieldName = "disablePlaceholder",
            errors = errors
        ) ?: false

        val disableDivider = parseBooleanField(
            fieldValues = fieldValues,
            fieldName = "disableDivider",
            errors = errors
        ) ?: false

        val splitDividerColor = parseSplitDividerColorField(
            fieldValues = fieldValues,
            fieldName = "splitDividerColor",
            errors = errors,
            warnings = warnings
        )

        // Parse the page-flow fields with field-level silent degradation.
        val pageFlow = SplitModePageFlowFields.parse(
            fieldValues = fieldValues,
            homePage = homePage,
            warnings = warnings,
        )

        if (errors.isNotEmpty()) {
            return ValidationResult(config = null, warnings = warnings, errors = errors)
        }

        val config =
            SplitModeConfig(
                enableWideWindowSplit = enableWideWindowSplit,
                enableSquareWindowSplit = enableSquareWindowSplit,
                wideSplit = wideSplit,
                squareSplit = squareSplit,
                homePage = homePage,
                fullScreenPages = fullScreenPages,
                enableReducedContainerSize = enableReducedContainerSize,
                supportLandscapeFullscreen = supportLandscapeFullscreen,
                homeNavigationId = homeNavigationId,
                disablePlaceholder = disablePlaceholder,
                disableDivider = disableDivider,
                splitDividerColor = splitDividerColor,
                mode = pageFlow.mode,
                relatedPage = pageFlow.relatedPage,
                transPages = pageFlow.transPages,
                pagePairs = pageFlow.pagePairs,
            )


        return ValidationResult(config = config, warnings = warnings, errors = emptyList())
    }

    private fun parseBooleanField(
        fieldValues: Map<String, String>,
        fieldName: String,
        errors: MutableList<String>,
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
        warnings: MutableList<String>,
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
        warnings: MutableList<String>,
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
            while (
                index < arrayContent.length &&
                    (arrayContent[index].isWhitespace() || arrayContent[index] == ',')
            ) {
                index++
            }
            if (index >= arrayContent.length) break
            if (arrayContent[index] != '"') {
                errors +=
                    "Field '$fieldName' must contain only strings, but found: ${arrayContent.substring(index)}"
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

    private fun parseSplitPaneOptions(
        rawValue: String?,
        fieldName: String,
        warnings: MutableList<String>,
    ): SplitPaneOptions {
        if (rawValue == null) return SplitPaneOptions()

        val fields = SplitModeJsonParser.parseJsonObjectFields(rawValue)
        if (fields == null) {
            warnings +=
                "Field '$fieldName' must be an object; default split-pane settings will be used."
            return SplitPaneOptions()
        }

        fields.keys
            .filterNot { it == "ratio" || it == "isDraggable" }
            .forEach { warnings += "Unknown config field '$fieldName.$it' will be ignored." }

        return SplitPaneOptions(
            ratio = parseRatioField(fields["ratio"], "$fieldName.ratio", warnings),
            isDraggable =
                parseOptionalBooleanField(fields["isDraggable"], "$fieldName.isDraggable", warnings),
        )
    }

    private fun parseRatioField(
        rawValue: String?,
        fieldName: String,
        warnings: MutableList<String>,
    ): Float {
        val text = parseQuotedString(rawValue)
        if (text == null) {
            if (rawValue != null) {
                warnings += "Field '$fieldName' must be a ratio string; it will fall back to 1:1."
            }
            return SplitModeConfig.SPLIT_RATIO
        }

        val match = RATIO_PATTERN.matchEntire(text)
        if (match == null) {
            warnings +=
                "Field '$fieldName' must use the format 'positive integer | positive integer'; it will fall back to 1:1."
            return SplitModeConfig.SPLIT_RATIO
        }

        val left = match.groupValues[1].toDoubleOrNull()
        val right = match.groupValues[2].toDoubleOrNull()
        if (
            left == null ||
                right == null ||
                !left.isFinite() ||
                !right.isFinite() ||
                left <= 0.0 ||
                right <= 0.0
        ) {
            warnings +=
                "Field '$fieldName' contains an unsupported ratio value; it will fall back to 1:1."
            return SplitModeConfig.SPLIT_RATIO
        }

        // Normalize first so extremely large but valid operands never overflow when added.
        val scale = maxOf(left, right)
        val rawRatio = (left / scale / (left / scale + right / scale)).toFloat()
        val clampedRatio = clampSplitRatio(rawRatio)
        if (clampedRatio != rawRatio) {
            warnings +=
                "Field '$fieldName' ratio is outside the supported range " +
                    "[${SplitModeConfig.MIN_SPLIT_RATIO}, ${SplitModeConfig.MAX_SPLIT_RATIO}] " +
                    "and was clamped."
        }
        return clampedRatio
    }

    private fun parseOptionalBooleanField(
        rawValue: String?,
        fieldName: String,
        warnings: MutableList<String>,
    ): Boolean {
        return when (rawValue) {
            null -> false
            "true" -> true
            "false" -> false
            else -> {
                warnings += "Field '$fieldName' must be a boolean; it will fall back to false."
                false
            }
        }
    }

    private fun parseQuotedString(rawValue: String?): String? {
        if (
            rawValue == null ||
                rawValue.length < 2 ||
                rawValue.first() != '"' ||
                rawValue.last() != '"'
        ) {
            return null
        }
        return rawValue.substring(1, rawValue.length - 1)
    }

    private val RATIO_PATTERN = Regex("\\s*([1-9]\\d*)\\s*\\|\\s*([1-9]\\d*)\\s*")
    private fun parseSplitDividerColorField(
        fieldValues: Map<String, String>,
        fieldName: String,
        errors: MutableList<String>,
        warnings: MutableList<String>
    ): SplitDividerColor? {
        val rawValue = fieldValues[fieldName] ?: return null
        if (rawValue == "null") return null
        if (!rawValue.trim().startsWith("{")) {
            warnings += "Field '$fieldName' must be an object with 'light' and/or 'dark' color strings, but was: $rawValue"
            return null
        }

        val nestedFields = SplitModeJsonParser.parseJsonObjectFields(rawValue)
        if (nestedFields == null) {
            warnings += "Field '$fieldName' could not be parsed as a JSON object."
            return null
        }

        val allowedColorKeys = setOf("light", "dark")
        nestedFields.keys
            .filterNot { it in allowedColorKeys }
            .forEach { warnings += "Unknown key '$it' in '$fieldName' will be ignored." }

        val lightHex = nestedFields["light"]?.let { parseColorString(it, fieldName, "light", warnings) }
        val darkHex = nestedFields["dark"]?.let { parseColorString(it, fieldName, "dark", warnings) }

        if (lightHex == null && darkHex == null) {
            warnings += "Field '$fieldName' has no valid 'light' or 'dark' color; ignoring."
            return null
        }

        return SplitDividerColor(light = lightHex, dark = darkHex)
    }

    private fun parseColorString(
        rawValue: String,
        parentFieldName: String,
        colorRole: String,
        warnings: MutableList<String>
    ): Color? {
        if (rawValue == "null") return null
        if (rawValue.length < 2 || rawValue.first() != '"' || rawValue.last() != '"') {
            warnings += "Field '$parentFieldName.$colorRole' must be a string, but was: $rawValue"
            return null
        }
        val hexStr = rawValue.substring(1, rawValue.length - 1).trim()
        if (hexStr.isEmpty()) return null

        val cleaned = hexStr.removePrefix("#").removePrefix("0x")
        val value = cleaned.toLongOrNull(16)
        if (value == null) {
            warnings += "Field '$parentFieldName.$colorRole' is not a valid hex color: $hexStr"
            return null
        }
        return when (cleaned.length) {
            8 -> Color(value)
            else -> {
                warnings += "Field '$parentFieldName.$colorRole' must be #AARRGGBB, but was: $hexStr"
                null
            }
        }
    }


    internal data class ValidationResult(
        val config: SplitModeConfig?,
        val warnings: List<String>,
        val errors: List<String>,
    )
}

internal fun clampSplitRatio(ratio: Float): Float =
    ratio.coerceIn(SplitModeConfig.MIN_SPLIT_RATIO, SplitModeConfig.MAX_SPLIT_RATIO)

internal fun snapSplitRatio(ratio: Float): Float {
    val candidates =
        listOf(
            SplitModeConfig.MIN_SPLIT_RATIO,
            SplitModeConfig.SPLIT_RATIO,
            SplitModeConfig.MAX_SPLIT_RATIO,
        )
    // Iteration order deliberately makes an exact tie prefer the center 1:1 ratio.
    return candidates.minWithOrNull(
        compareBy<Float> { kotlin.math.abs(it - ratio) }
            .thenBy { kotlin.math.abs(it - SplitModeConfig.SPLIT_RATIO) }
    ) ?: SplitModeConfig.SPLIT_RATIO
}
