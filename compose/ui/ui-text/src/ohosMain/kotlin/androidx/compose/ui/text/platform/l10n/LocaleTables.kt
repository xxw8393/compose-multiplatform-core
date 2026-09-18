/*
 * Copyright 2026 Eazytec Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.text.platform.l10n

/**
 * Returns the locale table for [localeTag]; falls back to language/region rules when no exact tag match.
 * Tag resolution follows [androidx.compose.material.l10n.translationFor] (underscore + BCP 47 hyphen).
 */
internal fun localeTableFor(localeTag: String): OhosLocaleTable {
    localeTableForExactTag(normalizeTag(localeTag))?.let { return it }
    return localeTableForParsed(localeTag)
}

private fun normalizeTag(localeTag: String): String =
    localeTag.replace('_', '-')

private fun localeTableForExactTag(localeTag: String): OhosLocaleTable? = when (localeTag) {
    "en", "en-US" -> OhosLocaleTables.enUS()
    "en-GB", "en-AU", "en-NZ", "en-IE", "en-ZA" -> OhosLocaleTables.enGB()
    "zh", "zh-CN", "zh-Hans", "zh-Hans-CN" -> OhosLocaleTables.zhCN()
    "zh-TW", "zh-Hant-TW" -> OhosLocaleTables.zhTW()
    "zh-HK", "zh-MO", "zh-Hant-HK" -> OhosLocaleTables.zhHK()
    "ug", "ug-CN" -> OhosLocaleTables.ug()
    "bo", "bo-CN" -> OhosLocaleTables.bo()
    else -> null
}

/** Regions where the calendar week starts on Sunday (ISO [firstDayOfWeek] = 7). */
private val sundayFirstRegions = setOf(
    "US", "IN", "JP", "KR", "TW", "TH", "SG", "PH", "EG", "SA", "AE", "IL",
)

private fun localeTableForParsed(localeTag: String): OhosLocaleTable {
    val normalized = normalizeTag(localeTag)
    val language = normalized.substringBefore('-').lowercase()
    val script = normalized.split('-').getOrNull(1)?.lowercase()?.takeIf { it.length == 4 }
    val region = normalized.substringAfterLast('-', "").uppercase()

    val base = when {
        language == "en" -> englishTableFor(region)
        language == "ug" -> OhosLocaleTables.ug()
        language == "bo" -> OhosLocaleTables.bo()
        language == "zh" && script == "hant" -> when (region) {
            "HK", "MO" -> OhosLocaleTables.zhHK()
            "TW" -> OhosLocaleTables.zhTW()
            else -> OhosLocaleTables.zhTW()
        }
        language == "zh" && region in setOf("TW", "HK", "MO") -> when (region) {
            "TW" -> OhosLocaleTables.zhTW()
            else -> OhosLocaleTables.zhHK()
        }
        language == "zh" -> OhosLocaleTables.zhCN()
        else -> OhosLocaleTables.en()
    }

    val firstDay = firstDayOfWeekFor(language, script, region, base.firstDayOfWeek)
    return if (firstDay == base.firstDayOfWeek) base else base.copy(firstDayOfWeek = firstDay)
}

private fun englishTableFor(region: String): OhosLocaleTable = when (region) {
    "GB", "AU", "NZ", "IE", "ZA" -> OhosLocaleTables.enGB()
    "US", "CA", "PH" -> OhosLocaleTables.enUS()
    else -> if (region in sundayFirstRegions) {
        OhosLocaleTables.enUS()
    } else if (region.isNotEmpty()) {
        OhosLocaleTables.enGB()
    } else {
        OhosLocaleTables.en()
    }
}

/**
 * ISO-8601 first day: 1 = Monday, 7 = Sunday.
 * zh-CN / ug-CN / bo-CN follow CLDR & glibc (Monday); zh-TW/HK keep Sunday-first UI.
 */
private fun firstDayOfWeekFor(
    language: String,
    script: String?,
    region: String,
    tableDefault: Int,
): Int = when (language) {
    "zh" -> if (script == "hant" || region in setOf("TW", "HK", "MO")) 7 else 1
    "ug", "bo" -> 1
    "en" -> if (region.isEmpty() || region in sundayFirstRegions) 7 else 1
    else -> if (region in sundayFirstRegions) 7 else tableDefault
}

internal fun localeKindFor(localeTag: String): OhosLocaleKind =
    localeTableFor(localeTag).kind
