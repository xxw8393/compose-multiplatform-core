/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.mediaquery

/**
 * Recursive-descent parser for HarmonyOS media query condition strings.
 *
 * Supports:
 * - Simple feature:   "(width >= 600vp)"
 * - AND:              "(width >= 600vp) and (orientation: landscape)"
 * - OR (keyword):     "(device-type: tablet) or (device-type: tv)"
 * - OR (comma):       "(device-type: tablet), (device-type: tv)"
 * - NOT:              "not (dark-mode: true)"
 * - Nested:           "((width >= 600) and (height >= 800)) or (device-type: tablet)"
 * - Range query:      "600vp <= width < 840vp"
 *
 * Conditions with a "screen" type prefix (e.g. "screen and (...)") or the "only"
 * keyword are not parsed by this class — [parse] returns null and the caller falls
 * back to passing the raw string directly to the native API.
 *
 * Comma (,) is treated as OR for HarmonyOS compatibility.
 */
object MediaQueryParser {
    /**
     * Parses [condition] into a [MediaCondition] AST.
     * Returns null on any parse failure (silent failure — never throws).
     */
    fun parse(condition: String): MediaCondition? {
        return try {
            parseInternal(condition.trim())
        } catch (e: Exception) {
            null
        }
    }

    private fun parseInternal(text: String): MediaCondition? {
        if (text.isEmpty()) return null

        val trimmed = text.trim()
        // Strip matching outer parentheses, e.g. "((a) and (b))" → "(a) and (b)"
        val inner = if (trimmed.startsWith("(") && trimmed.endsWith(")") && hasMatchingOuterParens(trimmed)) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else {
            trimmed
        }

        if (inner.startsWith("not ")) {
            val subCondition = inner.substring(4).trim()
            val parsed = parseInternal(subCondition) ?: return null
            return MediaCondition.Not(parsed)
        }

        // Comma is OR (HarmonyOS style), evaluated before the "or" keyword.
        val commaIndex = findTopLevelOperator(inner, ",")
        if (commaIndex != -1) {
            val left = inner.substring(0, commaIndex).trim()
            val right = inner.substring(commaIndex + 1).trim()
            val leftCond = parseInternal(left) ?: return null
            val rightCond = parseInternal(right) ?: return null
            return MediaCondition.Or(leftCond, rightCond)
        }

        val orIndex = findTopLevelOperator(inner, " or ")
        if (orIndex != -1) {
            val left = inner.substring(0, orIndex).trim()
            val right = inner.substring(orIndex + 4).trim()
            val leftCond = parseInternal(left) ?: return null
            val rightCond = parseInternal(right) ?: return null
            return MediaCondition.Or(leftCond, rightCond)
        }

        val andIndex = findTopLevelOperator(inner, " and ")
        if (andIndex != -1) {
            val left = inner.substring(0, andIndex).trim()
            val right = inner.substring(andIndex + 5).trim()
            val leftCond = parseInternal(left) ?: return null
            val rightCond = parseInternal(right) ?: return null
            return MediaCondition.And(leftCond, rightCond)
        }

        // Try range query before single feature (range has two operators).
        val rangeCondition = parseRangeQuery(inner)
        if (rangeCondition != null) return rangeCondition

        return parseFeature(inner)
    }

    /**
     * Returns the index of [operator] at parenthesis depth 0, or -1 if not found.
     */
    private fun findTopLevelOperator(text: String, operator: String): Int {
        var depth = 0
        var i = 0
        while (i <= text.length - operator.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> depth--
            }
            if (depth == 0 && text.substring(i).startsWith(operator)) return i
            i++
        }
        return -1
    }

    /**
     * Returns true if the first '(' and last ')' of [text] are a matching pair.
     *
     * Examples:
     * - "(a) and (b)"   → false (first '(' closes before the end)
     * - "((a) and (b))" → true
     */
    private fun hasMatchingOuterParens(text: String): Boolean {
        if (!text.startsWith("(") || !text.endsWith(")")) return false
        var depth = 0
        for (i in text.indices) {
            when (text[i]) {
                '(' -> depth++
                ')' -> depth--
            }
            if (depth == 0 && i < text.length - 1) return false
        }
        return depth == 0
    }

    /**
     * Parses a single feature condition such as "width >= 600vp" or "orientation: landscape".
     * Strips matching outer parentheses before matching.
     */
    private fun parseFeature(text: String): MediaCondition.Feature? {
        val inner = if (text.startsWith("(") && text.endsWith(")") && hasMatchingOuterParens(text)) {
            text.substring(1, text.length - 1).trim()
        } else {
            text.trim()
        }

        // Operators: >=, <=, >, <, :
        val pattern = """^([a-z-]+)\s*([><=:]+)\s*(.+)$""".toRegex()
        val match = pattern.find(inner) ?: return null

        return MediaCondition.Feature(
            name = match.groupValues[1].trim(),
            operator = match.groupValues[2].trim(),
            value = match.groupValues[3].trim()
        )
    }

    /**
     * Parses a range query of the form "minValue op feature op maxValue", e.g.:
     *   "600vp <= width < 840vp" → And(Feature(width, >=, 600vp), Feature(width, <, 840vp))
     *
     * "minValue <= feature" is rewritten as "feature >= minValue" so both sides
     * produce standard Feature nodes with the feature name on the left.
     *
     * Returns null if [text] does not match the range pattern.
     */
    private fun parseRangeQuery(text: String): MediaCondition? {
        val pattern = """^(\d+(?:\.\d+)?[a-z]*)\s*(<=|<)\s*([a-z-]+)\s*(<=|<)\s*(\d+(?:\.\d+)?[a-z]*)$""".toRegex()
        val match = pattern.find(text) ?: return null

        val minValue    = match.groupValues[1]
        val leftOp      = match.groupValues[2]  // "<=" or "<"
        val featureName = match.groupValues[3]
        val rightOp     = match.groupValues[4]  // "<=" or "<"
        val maxValue    = match.groupValues[5]

        val leftFeatureOp = if (leftOp == "<=") ">=" else ">"

        val left  = MediaCondition.Feature(featureName, leftFeatureOp, minValue)
        val right = MediaCondition.Feature(featureName, rightOp, maxValue)
        return MediaCondition.And(left, right)
    }
}
