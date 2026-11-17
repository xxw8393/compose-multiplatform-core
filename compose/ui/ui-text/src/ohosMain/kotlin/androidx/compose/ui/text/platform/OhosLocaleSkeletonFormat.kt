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

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.platform.l10n.OhosLocaleKind
import androidx.compose.ui.text.platform.l10n.boMonthStems
import androidx.compose.ui.text.platform.l10n.boMonthSuffix
import androidx.compose.ui.text.platform.l10n.enMonthsAbbr
import androidx.compose.ui.text.platform.l10n.enMonthsFull
import androidx.compose.ui.text.platform.l10n.localeKindFor
import androidx.compose.ui.text.platform.l10n.localeTableFor
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime

/**
 * Material3 DatePicker default skeletons (`yMMMM` / `yMMMd` / `yMMMMEEEEd`) for IR006 six locales.
 * Locale strings from [androidx.compose.ui.text.platform.l10n]; unlisted skeletons return null
 * → [OhosNapiTextPlatformProvider] falls through to ArkUI NAPI.
 *
 * Golden strings aligned with ArkUI `getSimpleDateTimeFormatBySkeleton` per locale (zh-CN compact; Hant spaced).
 */
internal object OhosLocaleSkeletonFormat {

    /** Material3 [DatePickerDefaults] skeletons covered by Kotlin formatters. */
    val composeKotlinSkeletons: Set<String> = setOf("yMMMM", "yMMMd", "yMMMMEEEEd")

    fun canFormatLocally(skeleton: String, localeTag: String): Boolean {
        if (skeleton !in composeKotlinSkeletons) return false
        return localeKindFor(localeTag) != OhosLocaleKind.UNKNOWN
    }

    fun formatLocal(utcTimeMillis: Long, skeleton: String, localeTag: String): String? {
        if (!canFormatLocally(skeleton, localeTag)) return null
        val (year, month, day) = OhosLocaleDateTables.decodeUtcDate(utcTimeMillis)
        val weekdayFull = weekdayFullName(localeTag, utcTimeMillis)
        return when (localeKindFor(localeTag)) {
            OhosLocaleKind.ZH_HANS -> formatZhHans(skeleton, year, month, day, weekdayFull)
            OhosLocaleKind.ZH_HANT_TW -> formatZhHantSpaced(skeleton, year, month, day, weekdayFull, weekdaySpaceBefore = true)
            OhosLocaleKind.ZH_HANT_HK -> formatZhHantSpaced(skeleton, year, month, day, weekdayFull, weekdaySpaceBefore = true)
            OhosLocaleKind.EN_US -> formatEn(skeleton, year, month, day, weekdayFull)
            OhosLocaleKind.UG -> formatUg(skeleton, year, month, day, weekdayFull)
            OhosLocaleKind.BO -> formatBo(skeleton, year, month, day, weekdayFull)
            OhosLocaleKind.UNKNOWN -> null
        } ?: null
    }

    private fun weekdayFullName(localeTag: String, utcTimeMillis: Long): String {
        val isoDay = Instant.fromEpochMilliseconds(utcTimeMillis)
            .toLocalDateTime(TimeZone.UTC)
            .date
            .dayOfWeek
            .isoDayNumber
        val index = isoDay - 1
        return localeTableFor(localeTag).weekdayNames[index].first
    }

    /** zh-CN ArkUI NAPI: compact `2024年1月`, `2024年1月1日星期一`. */
    private fun formatZhHans(
        skeleton: String,
        year: Int,
        month: Int,
        day: Int,
        weekdayFull: String,
    ): String = when (skeleton) {
        "yMMMM" -> "${year}年${month}月"
        "yMMMd" -> "${year}年${month}月${day}日"
        "yMMMMEEEEd" -> "${year}年${month}月${day}日$weekdayFull"
        else -> error("unreachable")
    }

    /** zh-Hant-TW/HK ArkUI NAPI: CLDR spaces, e.g. `2024 Monday, January 1, 2009`. */
    private fun formatZhHantSpaced(
        skeleton: String,
        year: Int,
        month: Int,
        day: Int,
        weekdayFull: String,
        weekdaySpaceBefore: Boolean,
    ): String = when (skeleton) {
        "yMMMM" -> "$year 年 $month 月"
        "yMMMd" -> "$year 年 $month 月 $day 日"
        "yMMMMEEEEd" -> if (weekdaySpaceBefore) {
            "$year 年 $month 月 $day 日 $weekdayFull"
        } else {
            "$year 年 $month 月 $day 日$weekdayFull"
        }
        else -> error("unreachable")
    }

    private fun formatEn(skeleton: String, year: Int, month: Int, day: Int, weekdayFull: String): String {
        val mAbbr = enMonthsAbbr[month - 1]
        val mFull = enMonthsFull[month - 1]
        return when (skeleton) {
            "yMMMM" -> "$mFull $year"
            "yMMMd" -> "$mAbbr $day, $year"
            "yMMMMEEEEd" -> "$weekdayFull, $mFull $day, $year"
            else -> error("unreachable")
        }
    }

    /** ug-CN NAPI: `{year} {m}-ئاي` / `{year}-يىلى {m}-ئاينىڭ {d}-كۈنى`. */
    private fun formatUg(skeleton: String, year: Int, month: Int, day: Int, weekdayFull: String): String {
        val ymd = "$year-يىلى $month-ئاينىڭ $day-كۈنى"
        return when (skeleton) {
            "yMMMM" -> "$year $month-ئاي"
            "yMMMd" -> ymd
            "yMMMMEEEEd" -> "$ymd $weekdayFull"
            else -> error("unreachable")
        }
    }

    private fun tibetanDigit(n: Int): String {
        val digits = charArrayOf('༠', '༡', '༢', '༣', '༤', '༥', '༦', '༧', '༨', '༩')
        return n.toString().map { digits[it.code - '0'.code] }.joinToString("")
    }

    /**
     * bo-CN NAPI (2026-09-11 device):
     * - yMMMM / yMMMMEEEEd: ordinal month stem + འི་ཚེས་ (NOT the yMMMd numeric ཟླ་༡ path)
     * - yMMMd: ལོའི་ ཟླ་{tibDigit} ཚེས་ {day}
     */
    private fun formatBo(skeleton: String, year: Int, month: Int, day: Int, weekdayFull: String): String {
        val monthTib = tibetanDigit(month)
        val monthStem = boMonthStems[month - 1]
        val ymdNumeric = "$year ལོའི་ ཟླ་$monthTib ཚེས་ $day"
        /** NAPI: སྤྱི་ལོ་2024 ཟླ་བ་དང་པོ་འི་ཚེས་1 … ([boMonthSuffix] = ་འི་ཚེས + tsheg before day). */
        val ymdOrdinalStem = "སྤྱི་ལོ་$year $monthStem$boMonthSuffix\u0F0B$day"
        return when (skeleton) {
            "yMMMM" -> "སྤྱི་ལོ་ $year $monthStem་ འི་ཚེས"
            "yMMMd" -> ymdNumeric
            "yMMMMEEEEd" -> "$ymdOrdinalStem $weekdayFull"
            else -> error("unreachable")
        }
    }
}
