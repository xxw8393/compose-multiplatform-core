/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/**
 * Lightweight JSON helpers for parsing [transPages] string arrays and
 * [pagePairs] object arrays from the raw field-value map produced by
 * [SplitModeConfigLoader].
 *
 * These helpers avoid pulling in a full JSON parser dependency; the loader
 * already produces a `Map<String, String>` of raw values.
 */
internal object SplitModeJsonObjects {

    /**
     * Parses a JSON string array like `["a", "b"]` into a list of strings.
     * Returns null (with a warning) when the input is not a valid array.
     * Deduplicates items (preserving order) and warns on duplicates.
     */
    fun parseStringArray(
        rawValue: String,
        warnings: MutableList<String>,
        fieldName: String,
    ): List<String>? {
        val trimmed = rawValue.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            warnings += "Field '$fieldName' must be an array of strings, but was: $rawValue. Ignored."
            return null
        }
        val arrayContent = trimmed.substring(1, trimmed.length - 1).trim()
        if (arrayContent.isEmpty()) return emptyList()
        val items = mutableListOf<String>()
        var index = 0
        while (index < arrayContent.length) {
            while (index < arrayContent.length &&
                (arrayContent[index].isWhitespace() || arrayContent[index] == ',')
            ) {
                index++
            }
            if (index >= arrayContent.length) break
            if (arrayContent[index] != '"') {
                warnings += "Field '$fieldName' must contain only strings; unexpected token at: ${arrayContent.substring(index)}. Ignored."
                return null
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
                warnings += "Field '$fieldName' contains an unterminated string. Ignored."
                return null
            }
            val value = arrayContent.substring(start, end).trim()
            if (value.isNotEmpty()) {
                items += value
            } else {
                warnings += "Field '$fieldName' contains a blank item; skipped."
            }
            index = end + 1
        }
        val deduplicated = LinkedHashSet(items).toList()
        if (deduplicated.size != items.size) {
            warnings += "Field '$fieldName' contains duplicate items; duplicates were removed."
        }
        return deduplicated
    }

    /**
     * Parses a JSON object array like `[{ "from": "A", "to": "B" }]` into a list
     * of field maps. Returns null (with a warning) when the input is not a
     * valid array of objects.
     */
    fun parseObjectArray(
        rawValue: String,
        warnings: MutableList<String>,
        fieldName: String,
    ): List<Map<String, String>>? {
        val trimmed = rawValue.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            warnings += "Field '$fieldName' must be an array of objects, but was: $rawValue. Ignored."
            return null
        }
        val arrayContent = trimmed.substring(1, trimmed.length - 1).trim()
        if (arrayContent.isEmpty()) return emptyList()
        val objects = mutableListOf<Map<String, String>>()
        var index = 0
        while (index < arrayContent.length) {
            while (index < arrayContent.length &&
                (arrayContent[index].isWhitespace() || arrayContent[index] == ',')
            ) {
                index++
            }
            if (index >= arrayContent.length) break
            if (arrayContent[index] != '{') {
                warnings += "Field '$fieldName' must contain only objects; unexpected token at: ${arrayContent.substring(index)}. Ignored."
                return null
            }
            // Find the matching closing brace for this object.
            var depth = 0
            var inString = false
            var escaping = false
            var end = index
            var done = false
            while (end < arrayContent.length && !done) {
                val ch = arrayContent[end]
                if (escaping) {
                    escaping = false
                } else if (ch == '\\' && inString) {
                    escaping = true
                } else if (ch == '"') {
                    inString = !inString
                } else if (!inString && ch == '{') {
                    depth++
                } else if (!inString && ch == '}') {
                    depth--
                    if (depth == 0) {
                        done = true
                    }
                }
                if (!done) end++
            }
            if (end >= arrayContent.length || depth != 0) {
                warnings += "Field '$fieldName' contains an unterminated object. Ignored."
                return null
            }
            val objectText = arrayContent.substring(index, end + 1)
            val fields = parseObjectFields(objectText)
            if (fields == null) {
                warnings += "Field '$fieldName' contains a malformed object: $objectText. Skipped."
                index = end + 1
                continue
            }
            objects += fields
            index = end + 1
        }
        return objects
    }

    /** Parses the top-level fields of a single JSON object `{ "k": "v", ... }`. */
    private fun parseObjectFields(jsonObject: String): Map<String, String>? {
        val text = jsonObject.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        val result = linkedMapOf<String, String>()
        var index = 1
        while (index < text.length - 1) {
            while (index < text.length - 1 &&
                (text[index].isWhitespace() || text[index] == ',')
            ) {
                index++
            }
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

    /** Strips surrounding double quotes from a JSON string value. */
    internal fun unquote(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
            return trimmed.substring(1, trimmed.length - 1)
        }
        return trimmed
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

    private fun skipWhitespace(text: String, start: Int): Int {
        var index = start
        while (index < text.length && text[index].isWhitespace()) {
            index++
        }
        return index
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
