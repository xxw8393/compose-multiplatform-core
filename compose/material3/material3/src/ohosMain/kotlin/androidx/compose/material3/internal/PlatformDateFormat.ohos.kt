@file:OptIn(ExperimentalTime::class)

package androidx.compose.material3.internal

import androidx.compose.material3.CalendarLocale
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
import kotlin.time.ExperimentalTime
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.format.FormatStringsInDatetimeFormats
import kotlinx.datetime.format.byUnicodePattern
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * OHOS implementation of [PlatformDateFormat] aligned with iOS.
 * Uses system date APIs via [OhosTextPlatformProviderRegistry] (LocaleProvider.ets + i18n/Intl).
 */
internal actual class PlatformDateFormat actual constructor(private val locale: CalendarLocale) {

    private fun localeId(): String = locale.toLanguageTag()

    private fun provider() = OhosTextPlatformProviderRegistry.getTextPlatformProvider()

    private val defaultWeekdayNames: List<Pair<String, String>> = listOf(
        "Monday" to "M",
        "Tuesday" to "T",
        "Wednesday" to "W",
        "Thursday" to "T",
        "Friday" to "F",
        "Saturday" to "S",
        "Sunday" to "S"
    )

    actual val firstDayOfWeek: Int
        get() = provider()?.getDateFirstDayOfWeek(localeId()) ?: 1

    actual val weekdayNames: List<Pair<String, String>>
        get() = provider()?.getDateWeekdayNames(localeId()) ?: defaultWeekdayNames

    actual fun formatWithPattern(
        utcTimeMillis: Long,
        pattern: String,
        cache: MutableMap<String, Any>
    ): String {
        // Include millis in the key: cached value is the formatted string for a specific instant.
        val key = "P:$pattern:${localeId()}:$utcTimeMillis"
        val cached = cache[key]
        if (cached is String) return cached
        val result = provider()?.formatDateWithPattern(utcTimeMillis, pattern, localeId())
        if (result != null) {
            cache[key] = result
            return result
        }
        return fallbackFormatWithPattern(utcTimeMillis, pattern, cache)
    }

    actual fun formatWithSkeleton(
        utcTimeMillis: Long,
        skeleton: String,
        cache: MutableMap<String, Any>
    ): String {
        // Include millis in the key: cached value is the formatted string for a specific instant.
        val key = "S:$skeleton${localeId()}:$utcTimeMillis"
        val cached = cache[key]
        if (cached is String) return cached
        val result = provider()?.formatDateWithSkeleton(utcTimeMillis, skeleton, localeId())
        if (result != null) {
            cache[key] = result
            return result
        }
        val pattern = skeletonToPattern(skeleton)
        return formatWithPattern(utcTimeMillis, pattern, cache)
    }

    @OptIn(FormatStringsInDatetimeFormats::class)
    actual fun parse(
        date: String,
        pattern: String,
        locale: CalendarLocale,
        cache: MutableMap<String, Any>
    ): CalendarDate? {
        val utcMillis = provider()?.parseDate(date, pattern, localeId())
        if (utcMillis != null) {
            val dateTime = Instant.fromEpochMilliseconds(utcMillis).toLocalDateTime(TimeZone.UTC)
            return CalendarDate(
                year = dateTime.year,
                month = dateTime.month.number,
                dayOfMonth = dateTime.day,
                utcTimeMillis = utcMillis
            )
        }
        return fallbackParse(date, pattern)
    }

    actual fun getDateInputFormat(): DateInputFormat {
        val pattern = provider()?.getDateShortDatePattern(localeId()) ?: "yyyy-MM-dd"
        return datePatternAsInputFormat(pattern)
    }

    actual fun is24HourFormat(): Boolean =
        provider()?.isDate24HourFormat(localeId()) ?: true

    private fun fallbackFormatWithPattern(
        utcTimeMillis: Long,
        pattern: String,
        cache: MutableMap<String, Any>
    ): String {
        val (year, month, day) = epochMillisecondsToUtcDate(utcTimeMillis)
        return formatPatternWithDate(pattern, year, month, day)
    }

    @OptIn(FormatStringsInDatetimeFormats::class)
    private fun fallbackParse(date: String, pattern: String): CalendarDate? {
        return try {
            val localDate = LocalDate.parse(
                input = date,
                format = LocalDate.Format { byUnicodePattern(pattern) }
            )
            val instant = localDate.atTime(LocalTime(0, 0)).toInstant(TimeZone.UTC)
            val dateTime = instant.toLocalDateTime(TimeZone.UTC)
            CalendarDate(
                year = dateTime.year,
                month = dateTime.month.number,
                dayOfMonth = dateTime.day,
                utcTimeMillis = instant.toEpochMilliseconds()
            )
        } catch (e: Throwable) {
            null
        }
    }

    private fun skeletonToPattern(skeleton: String): String = when {
        skeleton.contains("y", true) && skeleton.contains("M", true) && skeleton.contains("d", true) -> "yyyy-MM-dd"
        skeleton.contains("y", true) && skeleton.contains("M", true) -> "yyyy-MM"
        skeleton.contains("M", true) && skeleton.contains("d", true) -> "MM-dd"
        else -> skeleton.replace("y", "yyyy").replace("M", "MM").replace("d", "dd").ifEmpty { "yyyy-MM-dd" }
    }

    private fun formatPatternWithDate(pattern: String, year: Int, month: Int, day: Int): String {
        var out = pattern
        out = out.replace("yyyy", year.toString().padStart(4, '0'))
        out = out.replace("yy", (year % 100).toString().padStart(2, '0'))
        out = out.replace("MM", month.toString().padStart(2, '0'))
        out = out.replace(Regex("(?<![M])M(?![M])"), month.toString())
        out = out.replace("dd", day.toString().padStart(2, '0'))
        out = out.replace(Regex("(?<![d])d(?![d])"), day.toString())
        return out
    }

    private fun epochMillisecondsToUtcDate(utcTimeMillis: Long): Triple<Int, Int, Int> {
        var days = (utcTimeMillis / 86400000L).toInt()
        if (utcTimeMillis < 0 && utcTimeMillis % 86400000L != 0L) days--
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
