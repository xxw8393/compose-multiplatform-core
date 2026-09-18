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

import androidx.compose.ui.text.platform.l10n.localeTableFor
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.format
import kotlinx.datetime.format.FormatStringsInDatetimeFormats
import kotlinx.datetime.format.byUnicodePattern
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * Embedded locale tables for Kotlin degradation paths (IR006 acceptance languages).
 * Static strings live under [androidx.compose.ui.text.platform.l10n] (Compose l10n pattern).
 *
 * Weekday lists are always Monday..Sunday; [firstDayOfWeek] selects the calendar column start.
 */
object OhosLocaleDateTables {

    fun firstDayOfWeek(localeTag: String): Int = localeTableFor(localeTag).firstDayOfWeek

    fun weekdayNames(localeTag: String): List<Pair<String, String>> =
        localeTableFor(localeTag).weekdayNames

    fun shortDatePattern(localeTag: String): String = localeTableFor(localeTag).shortDatePattern

    fun is24HourFormat(localeTag: String): Boolean = localeTableFor(localeTag).is24HourFormat

    @OptIn(FormatStringsInDatetimeFormats::class)
    fun formatWithPattern(
        utcTimeMillis: Long,
        pattern: String,
        @Suppress("UNUSED_PARAMETER") localeTag: String,
    ): String? {
        if (pattern.isEmpty()) return null
        return try {
            val localDate = Instant.fromEpochMilliseconds(utcTimeMillis)
                .toLocalDateTime(TimeZone.UTC)
                .date
            localDate.format(
                LocalDate.Format {
                    byUnicodePattern(normalizedPattern(pattern))
                },
            )
        } catch (_: Throwable) {
            null
        }
    }

    /** Kotlin-local Material3 skeletons; null → caller should use NAPI. */
    fun formatWithSkeletonLocal(utcTimeMillis: Long, skeleton: String, localeTag: String): String? =
        OhosLocaleSkeletonFormat.formatLocal(utcTimeMillis, skeleton, localeTag)

    fun canFormatSkeletonLocally(skeleton: String, localeTag: String): Boolean =
        OhosLocaleSkeletonFormat.canFormatLocally(skeleton, localeTag)

    /** @deprecated Legacy pattern mapping; prefer [formatWithSkeletonLocal] + NAPI passthrough. */
    fun formatWithSkeleton(utcTimeMillis: Long, skeleton: String, localeTag: String): String {
        formatWithSkeletonLocal(utcTimeMillis, skeleton, localeTag)?.let { return it }
        val pattern = skeletonToPattern(skeleton, localeTag)
        return formatWithPattern(utcTimeMillis, pattern, localeTag)
            ?: formatWithPattern(utcTimeMillis, shortDatePattern(localeTag), localeTag)
            ?: ""
    }

    internal fun decodeUtcDate(utcTimeMillis: Long): Triple<Int, Int, Int> =
        epochMillisecondsToUtcDate(utcTimeMillis)

    @OptIn(FormatStringsInDatetimeFormats::class)
    fun parseDate(
        dateStr: String,
        pattern: String,
        @Suppress("UNUSED_PARAMETER") localeTag: String,
    ): Long? {
        val trimmed = dateStr.trim()
        if (trimmed.isEmpty() || pattern.isEmpty()) return null
        return try {
            val normalized = normalizedPattern(pattern)
            val localDate = LocalDate.parse(
                input = trimmed,
                format = LocalDate.Format {
                    byUnicodePattern(normalized)
                },
            )
            val useSystemTimeZone = normalized.contains('/') || trimmed.contains('/')
            val zone = if (useSystemTimeZone) TimeZone.currentSystemDefault() else TimeZone.UTC
            localDate.atTime(LocalTime(0, 0)).toInstant(zone).toEpochMilliseconds()
        } catch (_: Throwable) {
            null
        }
    }

    private fun normalizedPattern(pattern: String): String =
        pattern.replace('Y', 'y').replace('D', 'd')

    private fun skeletonToPattern(skeleton: String, localeTag: String): String {
        if (skeleton.contains('y', ignoreCase = true) &&
            skeleton.contains('M') &&
            skeleton.contains('d', ignoreCase = true)
        ) {
            return shortDatePattern(localeTag)
        }
        return when {
            skeleton.contains('y', ignoreCase = true) && skeleton.contains('M') -> "yyyy-MM"
            skeleton.contains('M') && skeleton.contains('d', ignoreCase = true) -> "MM-dd"
            else ->
                skeleton
                    .replace('y', 'y')
                    .replace('M', 'M')
                    .replace('d', 'd')
                    .ifEmpty { shortDatePattern(localeTag) }
        }
    }

    private fun epochMillisecondsToUtcDate(utcTimeMillis: Long): Triple<Int, Int, Int> {
        var days = (utcTimeMillis / 86_400_000L).toInt()
        if (utcTimeMillis < 0 && utcTimeMillis % 86_400_000L != 0L) days--
        var year = 1970
        if (days >= 0) {
            while (days >= 365 + if (isLeapYear(year)) 1 else 0) {
                days -= 365 + if (isLeapYear(year)) 1 else 0
                year++
            }
        } else {
            while (days < 0) {
                year--
                days += 365 + if (isLeapYear(year)) 1 else 0
            }
        }
        var month = 1
        while (month <= 12) {
            val dim = daysInMonth(year, month)
            if (days < dim) break
            days -= dim
            month++
        }
        return Triple(year, month, days + 1)
    }

    private fun isLeapYear(year: Int): Boolean =
        (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        2 -> if (isLeapYear(year)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
}
