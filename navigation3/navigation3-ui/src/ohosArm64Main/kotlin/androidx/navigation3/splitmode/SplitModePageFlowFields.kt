/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/**
 * Parses the page-flow fields ([SplitModeConfig.mode], [SplitModeConfig.relatedPage],
 * [SplitModeConfig.transPages], [SplitModeConfig.pagePairs]) from the raw JSON field
 * map produced by [SplitModeConfigLoader].
 *
 * Field-level silent degradation: an illegal value only disables that single field
 * and emits a warning, never failing the whole [SplitModeConfig].
 */
internal object SplitModePageFlowFields {

    /**
     * Parses all four page-flow fields and returns a [ParsedPageFlowFields] that the
     * validator merges into a [SplitModeConfig].
     */
    fun parse(
        fieldValues: Map<String, String>,
        homePage: String?,
        warnings: MutableList<String>,
    ): ParsedPageFlowFields {
        val mode = parseModeField(fieldValues, warnings)
        val relatedPage = parseRelatedPageField(fieldValues, homePage, warnings)
        val transPages = parseTransPagesField(fieldValues, warnings)
        val pagePairs = parsePagePairsField(fieldValues, warnings)
        return ParsedPageFlowFields(
            mode = mode,
            relatedPage = relatedPage,
            transPages = transPages,
            pagePairs = pagePairs,
        )
    }

    /** Parses `mode`: `"0"` -> shopping, `"1"` -> navigation; anything else -> navigation + warning. */
    internal fun parseModeField(
        fieldValues: Map<String, String>,
        warnings: MutableList<String>,
    ): Int {
        val rawValue = fieldValues["mode"] ?: return SplitModePageFlow.MODE_NAVIGATION
        val cleaned = rawValue.trim().trim('"')
        return when (cleaned) {
            "0" -> SplitModePageFlow.MODE_SHOPPING
            "1" -> SplitModePageFlow.MODE_NAVIGATION
            else -> {
                warnings += "Field 'mode' must be 0 or 1, but was: $rawValue. Falling back to navigation (1)."
                SplitModePageFlow.MODE_NAVIGATION
            }
        }
    }

    /**
     * Parses `relatedPage`: must be a string without params (`?` / `(` / `=`) and
     * [homePage] must be present. Returns null when invalid.
     */
    internal fun parseRelatedPageField(
        fieldValues: Map<String, String>,
        homePage: String?,
        warnings: MutableList<String>,
    ): String? {
        val rawValue = fieldValues["relatedPage"] ?: return null
        if (rawValue == "null") return null
        if (rawValue.length < 2 || rawValue.first() != '"' || rawValue.last() != '"') {
            warnings += "Field 'relatedPage' must be a string or null, but was: $rawValue. Ignored."
            return null
        }
        val parsedValue = rawValue.substring(1, rawValue.length - 1).trim()
        if (parsedValue.isEmpty()) {
            warnings += "Field 'relatedPage' is blank and will be treated as null."
            return null
        }
        if (parsedValue.any { it == '?' || it == '(' || it == '=' }) {
            warnings += "Field 'relatedPage' must not contain parameters (?, (, =), but was: $parsedValue. Ignored."
            return null
        }
        if (homePage.isNullOrBlank()) {
            warnings += "Field 'relatedPage' requires 'homePage' to be configured. Ignored."
            return null
        }
        return parsedValue
    }

    /**
     * Parses `transPages`: must be a string array. Non-array or malformed items
     * yield an empty list (or skip bad items).
     */
    internal fun parseTransPagesField(
        fieldValues: Map<String, String>,
        warnings: MutableList<String>,
    ): List<String> {
        val rawValue = fieldValues["transPages"] ?: return emptyList()
        val items = SplitModeJsonObjects.parseStringArray(rawValue, warnings, "transPages") ?: return emptyList()
        return items
    }

    /**
     * Parses `pagePairs`: must be an object array where each item has `from` and `to`.
     * Items missing either field or duplicates are skipped.
     */
    internal fun parsePagePairsField(
        fieldValues: Map<String, String>,
        warnings: MutableList<String>,
    ): List<SplitModePagePair> {
        val rawValue = fieldValues["pagePairs"] ?: return emptyList()
        val objects = SplitModeJsonObjects.parseObjectArray(rawValue, warnings, "pagePairs") ?: return emptyList()
        val pairs = mutableListOf<SplitModePagePair>()
        val seen = HashSet<Pair<String, String>>()
        for (obj in objects) {
            val from = obj["from"]?.let { SplitModeJsonObjects.unquote(it) }?.trim().orEmpty()
            val to = obj["to"]?.let { SplitModeJsonObjects.unquote(it) }?.trim().orEmpty()
            if (from.isEmpty() || to.isEmpty()) {
                warnings += "Field 'pagePairs' contains an item missing 'from' or 'to'; skipped."
                continue
            }
            val key = normalizeSplitPageName(from) to normalizeSplitPageName(to)
            if (!seen.add(key)) {
                warnings += "Field 'pagePairs' contains a duplicate pair ($from -> $to); skipped."
                continue
            }
            pairs += SplitModePagePair(from = from, to = to)
        }
        return pairs
    }
}

/**
 * Holder for the four parsed page-flow fields, before they are merged into
 * a [SplitModeConfig].
 */
internal data class ParsedPageFlowFields(
    val mode: Int,
    val relatedPage: String?,
    val transPages: List<String>,
    val pagePairs: List<SplitModePagePair>,
)
