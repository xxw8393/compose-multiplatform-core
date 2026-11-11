/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/**
 * A minimal hand-written JSON object field parser.
 *
 * Parses a JSON object string (e.g. `{"key":"value","nested":{"a":"b"}}`) into a [LinkedHashMap]
 * preserving insertion order, where each value is the raw (untrimmed) JSON fragment for that key.
 * This is the single shared implementation used by both [SplitModeConfigLoader] and
 * [SplitModeConfigValidator] so that parsing semantics — including escape handling for string keys
 * — stay consistent across the codebase.
 */
internal object SplitModeJsonParser {

    /**
     * Parses the top-level fields of a JSON object string into a map of key to raw value.
     *
     * @return `null` when [jsonObject] is not a valid JSON object literal, otherwise a
     *   possibly-empty map preserving insertion order.
     */
    fun parseJsonObjectFields(jsonObject: String): Map<String, String>? {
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

    /**
     * Reads a JSON string literal starting at [quoteIndex] (which must point at `"`), resolving
     * backslash escape sequences so that keys containing escaped quotes are decoded correctly.
     *
     * @return the decoded string value and the index just past the closing quote, or `null` if the
     *   string is never terminated.
     */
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

    /**
     * Finds the exclusive end index of a JSON value starting at [startIndex], correctly skipping
     * over nested objects, arrays, and string literals (including escapes).
     */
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
