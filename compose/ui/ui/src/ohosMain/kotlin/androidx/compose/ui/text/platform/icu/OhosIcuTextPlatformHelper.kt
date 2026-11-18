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

package androidx.compose.ui.text.platform.icu

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.text.intl.OhosPlatformLocale
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.icu.UCAL_FIRST_DAY_OF_WEEK
import platform.icu.UCAL_TRADITIONAL
import platform.icu.UDAT_DEFAULT
import platform.icu.UDAT_FULL
import platform.icu.UDAT_LONG
import platform.icu.UDAT_MEDIUM
import platform.icu.UDAT_NONE
import platform.icu.UDAT_PATTERN
import platform.icu.UDAT_NARROW_WEEKDAYS
import platform.icu.UDAT_SHORT
import platform.icu.UDAT_WEEKDAYS
import platform.icu.UDateFormatSymbolType
import platform.icu.U_ZERO_ERROR
import platform.icu.ucal_close
import platform.icu.ucal_getAttribute
import platform.icu.ucal_open
import platform.icu.ohos_udat_close
import platform.icu.ohos_udat_countSymbols
import platform.icu.ohos_udat_format
import platform.icu.ohos_udat_getSymbols
import platform.icu.ohos_udat_open
import platform.icu.ohos_udat_parse
import platform.icu.ohos_udat_toPattern
import platform.icu.uloc_forLanguageTag
import platform.icu.uloc_getCountry
import platform.icu.uloc_getLanguage
import platform.icu.uloc_getScript
import platform.icu.uloc_isRightToLeft
import platform.icu.u_strFromUTF8
import platform.icu.u_strToLower
import platform.icu.u_strToTitle
import platform.icu.u_strToUpper
import platform.icu.u_strToUTF8

/** HarmonyOS NDK ICU4c (`libicu`) bridge. */
@OptIn(ExperimentalForeignApi::class)
internal object OhosIcuTextPlatformHelper {

    private typealias DateFormatter = CPointer<out CPointed>

    private const val LOCALE_BUF = 128
    private const val U16_BUF = 512
    /** Jan 2, 2024 00:00:00 UTC — used to infer short date input pattern separators. */
    private const val SHORT_PATTERN_SAMPLE_UTC_MILLIS = 1_704_153_600_000L

    /** ICU warnings (e.g. U_USING_FALLBACK_WARNING = -128) are not failures. */
    private fun isIcuFailure(status: Int): Boolean = status > U_ZERO_ERROR

    /** U_SUCCESS: includes U_ZERO_ERROR and negative warnings. */
    private fun isIcuSuccess(status: Int): Boolean = status <= U_ZERO_ERROR

    private fun IntVar.resetIcuStatus() {
        value = U_ZERO_ERROR
    }

    fun parseLanguageTag(languageTag: String): OhosPlatformLocale = memScoped {
        val status = allocStatus()
        val canonical = allocArray<ByteVar>(LOCALE_BUF)
        val parsedLen = alloc<IntVar>()
        uloc_forLanguageTag(languageTag, canonical, LOCALE_BUF, parsedLen.ptr, status.ptr)
        if (isIcuFailure(status.value)) {
            kLog.w("OhosIcuCAPI: parseLanguageTag failed tag=$languageTag status=${status.value}")
            return@memScoped fallbackLocale(languageTag)
        }
        val canonicalId = canonical.toKString()
        val language = readLocaleField(canonicalId, ::uloc_getLanguage, status)
        val script = readLocaleField(canonicalId, ::uloc_getScript, status)
        val region = readLocaleField(canonicalId, ::uloc_getCountry, status)
        OhosPlatformLocale(
            languageTag = languageTag,
            language = language.ifEmpty { "zh" },
            script = script,
            region = region.ifEmpty { "CN" },
            isRtl = uloc_isRightToLeft(canonicalId).toInt() != 0,
        )
    }

    fun isRtl(localeTag: String): Boolean = uloc_isRightToLeft(localeTag).toInt() != 0

    fun toUpperCase(string: String, languageTag: String): String = memScoped {
        transformCase(string, languageTag, CaseOp.UPPER)
    }

    fun toLowerCase(string: String, languageTag: String): String = memScoped {
        transformCase(string, languageTag, CaseOp.LOWER)
    }

    fun capitalize(string: String, languageTag: String): String {
        if (string.isEmpty()) return string
        // Compose/iOS/Android: titlecase only the first Char, not whole-string Title Case.
        val first = string.first().toString()
        val rest = string.drop(1)
        return memScoped { transformCase(first, languageTag, CaseOp.TITLE) + rest }
    }

    fun decapitalize(string: String, languageTag: String): String {
        if (string.isEmpty()) return string
        val first = string.first().toString()
        val rest = string.drop(1)
        return memScoped { transformCase(first, languageTag, CaseOp.LOWER) + rest }
    }

    fun getDateFirstDayOfWeek(localeTag: String): Int = memScoped {
        val status = allocStatus()
        val cal = ucal_open(null, 0, localeTag, UCAL_TRADITIONAL, status.ptr)
        if (cal == null || isIcuFailure(status.value)) {
            kLog.w("OhosIcuCAPI: getDateFirstDayOfWeek failed locale=$localeTag status=${status.value}")
            return@memScoped 1
        }
        val icuDay = ucal_getAttribute(cal, UCAL_FIRST_DAY_OF_WEEK).toInt()
        ucal_close(cal)
        mapIcuFirstDayToCompose(icuDay)
    }

    fun getDateWeekdayNames(localeTag: String): List<Pair<String, String>> = memScoped {
        val status = allocStatus()
        val df = openDateFormatter(
            api = "getDateWeekdayNames",
            timeStyle = UDAT_DEFAULT,
            dateStyle = UDAT_DEFAULT,
            localeTag = localeTag,
            pattern = null,
            patternLength = -1,
            status = status,
        )
        if (df == null) {
            return@memScoped defaultWeekdayNames()
        }
        val full = readWeekdaySymbols(df, UDAT_WEEKDAYS, status)
        val narrow = readWeekdaySymbols(df, UDAT_NARROW_WEEKDAYS, status)
        ohos_udat_close(df)
        mapIcuWeekdaysToCompose(full, narrow) ?: defaultWeekdayNames()
    }

    fun formatDateWithPattern(utcTimeMillis: Long, pattern: String, localeTag: String): String? =
        memScoped {
            val status = allocStatus()
            val patternUChars = stringToUChars(pattern, status) ?: return@memScoped null
            val df = openDateFormatter(
                api = "formatDateWithPattern",
                timeStyle = UDAT_PATTERN,
                dateStyle = UDAT_PATTERN,
                localeTag = localeTag,
                pattern = patternUChars,
                patternLength = -1,
                status = status,
                // Same UTC zone as iOS NSDateFormatter and Android CalendarModel.
                timeZoneId = "UTC",
            ) ?: return@memScoped null
            val result = formatMillis(df, utcTimeMillis.toDouble(), status)
            ohos_udat_close(df)
            result
        }

    fun formatDateWithSkeleton(utcTimeMillis: Long, skeleton: String, localeTag: String): String? =
        memScoped {
            val styles = skeletonToDateTimeStyles(skeleton) ?: return@memScoped null
            formatDateWithStyles(utcTimeMillis, styles, localeTag)
        }

    fun parseDate(dateStr: String, pattern: String, localeTag: String): Long? = memScoped {
        val status = allocStatus()
        val patternUChars = stringToUChars(pattern, status) ?: return@memScoped null
        val textUChars = stringToUChars(dateStr, status) ?: return@memScoped null
        val df = openDateFormatter(
            api = "parseDate",
            timeStyle = UDAT_PATTERN,
            dateStyle = UDAT_PATTERN,
            localeTag = localeTag,
            pattern = patternUChars,
            patternLength = -1,
            status = status,
            timeZoneId = "UTC",
        ) ?: return@memScoped null
        val pos = alloc<IntVar>()
        pos.value = 0
        val millis = ohos_udat_parse(df, textUChars, -1, pos.ptr, status.ptr)
        ohos_udat_close(df)
        if (isIcuFailure(status.value)) {
            kLog.w("OhosIcuCAPI: parseDate failed locale=$localeTag status=${status.value}")
            null
        } else {
            millis.toLong()
        }
    }

    fun getDateShortDatePattern(localeTag: String): String? {
        val sample = memScoped {
            formatDateWithStyles(
                SHORT_PATTERN_SAMPLE_UTC_MILLIS,
                DateTimeStyles(timeStyle = UDAT_NONE, dateStyle = UDAT_SHORT),
                localeTag,
            )
        }
        if (sample != null) {
            val pattern =
                when {
                    sample.contains('/') -> "yyyy/MM/dd"
                    sample.contains('-') -> "yyyy-MM-dd"
                    sample.contains('.') -> "yyyy.MM.dd"
                    else -> null
                }
            if (pattern != null) return pattern
        }
        val region = localeTag.split('-', '_').lastOrNull()?.uppercase() ?: "CN"
        return when (region) {
            "US", "PH", "FM", "GU", "VI" -> "MM/dd/yyyy"
            "CN", "JP", "KR", "TW" -> "yyyy/MM/dd"
            "DE", "FR", "IN", "GB", "BR" -> "dd/MM/yyyy"
            else -> "yyyy-MM-dd"
        }
    }

    fun isDate24HourFormat(localeTag: String): Boolean = memScoped {
        val status = allocStatus()
        val df = openDateFormatter(
            api = "isDate24HourFormat",
            timeStyle = UDAT_SHORT,
            dateStyle = UDAT_NONE,
            localeTag = localeTag,
            pattern = null,
            patternLength = -1,
            status = status,
        )
        if (df == null) {
            return@memScoped true
        }
        val pattern = readPattern(df, status)
        ohos_udat_close(df)
        if (pattern == null) {
            return@memScoped true
        }
        pattern.contains('H') || pattern.contains('k')
    }

    private enum class CaseOp { UPPER, LOWER, TITLE }

    private fun MemScope.transformCase(string: String, languageTag: String, op: CaseOp): String {
        val status = allocStatus()
        val src = stringToUChars(string, status) ?: return string
        val needed = when (op) {
            CaseOp.UPPER -> u_strToUpper(null, 0, src, -1, languageTag, status.ptr)
            CaseOp.LOWER -> u_strToLower(null, 0, src, -1, languageTag, status.ptr)
            CaseOp.TITLE -> u_strToTitle(null, 0, src, -1, null, languageTag, status.ptr)
        }
        if (needed <= 0) return string
        val out = allocArray<UShortVar>(needed + 1)
        status.resetIcuStatus()
        val written = when (op) {
            CaseOp.UPPER -> u_strToUpper(out, needed + 1, src, -1, languageTag, status.ptr)
            CaseOp.LOWER -> u_strToLower(out, needed + 1, src, -1, languageTag, status.ptr)
            CaseOp.TITLE -> u_strToTitle(out, needed + 1, src, -1, null, languageTag, status.ptr)
        }
        if (!isIcuSuccess(status.value) || written <= 0) return string
        return uCharsToString(out, written, status) ?: string
    }

    private fun MemScope.allocStatus(): IntVar = alloc<IntVar>().apply { value = U_ZERO_ERROR }

    private fun MemScope.openDateFormatter(
        api: String,
        timeStyle: Int,
        dateStyle: Int,
        localeTag: String,
        pattern: CPointer<UShortVar>?,
        patternLength: Int,
        status: IntVar,
        timeZoneId: String? = null,
    ): DateFormatter? {
        val timeZone = timeZoneId?.let { stringToUChars(it, status) ?: return null }
        val df = ohos_udat_open(
            timeStyle,
            dateStyle,
            localeTag,
            timeZone,
            -1,
            pattern,
            patternLength,
            status.ptr,
        )
        if (df == null || isIcuFailure(status.value)) {
            kLog.w(
                "OhosIcuCAPI: $api udat_open failed locale=$localeTag status=${status.value} df=$df",
            )
            return null
        }
        return df
    }

    private fun MemScope.stringToUChars(text: String, status: IntVar): CPointer<UShortVar>? {
        val destLen = alloc<IntVar>()
        u_strFromUTF8(null, 0, destLen.ptr, text, -1, status.ptr)
        val u16Length = destLen.value
        if (u16Length <= 0) return null
        val buf = allocArray<UShortVar>(u16Length + 1)
        status.resetIcuStatus()
        u_strFromUTF8(buf, u16Length + 1, destLen.ptr, text, -1, status.ptr)
        return if (isIcuSuccess(status.value)) buf else null
    }

    private fun MemScope.uCharsToString(uChars: CPointer<UShortVar>, length: Int, status: IntVar): String? {
        if (length <= 0) return ""
        val utf8Len = alloc<IntVar>()
        u_strToUTF8(null, 0, utf8Len.ptr, uChars, length, status.ptr)
        val byteLength = utf8Len.value
        if (byteLength <= 0) return null
        val buf = allocArray<ByteVar>(byteLength + 1)
        status.resetIcuStatus()
        u_strToUTF8(buf, byteLength + 1, utf8Len.ptr, uChars, length, status.ptr)
        return if (isIcuSuccess(status.value)) buf.toKString() else null
    }

    private fun MemScope.readLocaleField(
        localeId: String,
        reader: (String?, CPointer<ByteVar>?, Int, CPointer<IntVar>?) -> Int,
        status: IntVar,
    ): String {
        val buf = allocArray<ByteVar>(LOCALE_BUF)
        status.value = U_ZERO_ERROR
        reader(localeId, buf, LOCALE_BUF, status.ptr)
        return if (isIcuSuccess(status.value)) buf.toKString() else ""
    }

    private fun MemScope.readWeekdaySymbols(
        df: DateFormatter,
        type: UDateFormatSymbolType,
        status: IntVar,
    ): List<String> {
        val count = ohos_udat_countSymbols(df, type)
        if (count <= 0) return emptyList()
        return List(count) { index ->
            val buf = allocArray<UShortVar>(U16_BUF)
            status.resetIcuStatus()
            val len = ohos_udat_getSymbols(df, type, index, buf, U16_BUF, status.ptr)
            if (!isIcuSuccess(status.value) || len <= 0) "" else uCharsToString(buf, len, status) ?: ""
        }
    }

    private fun MemScope.formatMillis(df: DateFormatter, millis: Double, status: IntVar): String? {
        val needed = ohos_udat_format(df, millis, null, 0, null, status.ptr)
        if (needed <= 0) return null
        status.resetIcuStatus()
        val buf = allocArray<UShortVar>(needed + 1)
        val written = ohos_udat_format(df, millis, buf, needed + 1, null, status.ptr)
        return if (isIcuSuccess(status.value) && written > 0) uCharsToString(buf, written, status) else null
    }

    private fun MemScope.readPattern(df: DateFormatter, status: IntVar): String? {
        val needed = ohos_udat_toPattern(df, 0, null, 0, status.ptr)
        if (needed <= 0) return null
        val capacity = needed + 1
        status.resetIcuStatus()
        val buf = allocArray<UShortVar>(capacity)
        val len = ohos_udat_toPattern(df, 0, buf, capacity, status.ptr)
        return if (isIcuSuccess(status.value) && len > 0) uCharsToString(buf, len, status) else null
    }

    private fun mapIcuFirstDayToCompose(icuDay: Int): Int = when (icuDay) {
        1 -> 7
        else -> icuDay - 1
    }

    private fun mapIcuWeekdaysToCompose(
        full: List<String>,
        narrow: List<String>,
    ): List<Pair<String, String>>? {
        if (full.size >= 8 && narrow.size >= 8) {
            val sunToSat = (1..7).map { i -> full[i] to narrow[i] }
            return sunToSat.drop(1) + sunToSat.first()
        }
        if (full.size == 7 && narrow.size == 7) {
            return full.zip(narrow)
        }
        return null
    }

    private data class DateTimeStyles(val timeStyle: Int, val dateStyle: Int)

    private fun skeletonToDateTimeStyles(skeleton: String): DateTimeStyles? {
        val hasYear = skeleton.contains('y', ignoreCase = true)
        val hasMonth = skeleton.contains('M')
        val hasDay = skeleton.contains('d', ignoreCase = true)
        val hasWeekday = skeleton.contains('E')
        val hasTime = skeleton.any { it in "Hhjmksa" }

        return when (skeleton) {
            "yMMMM" -> DateTimeStyles(UDAT_NONE, UDAT_LONG)
            "yMMMd" -> DateTimeStyles(UDAT_NONE, UDAT_MEDIUM)
            "yMMMMEEEEd" -> DateTimeStyles(UDAT_NONE, UDAT_FULL)
            "yMd" -> DateTimeStyles(UDAT_NONE, UDAT_SHORT)
            "yM" -> DateTimeStyles(UDAT_NONE, UDAT_SHORT)
            "Md" -> DateTimeStyles(UDAT_NONE, UDAT_SHORT)
            else -> when {
                hasTime && !hasYear && !hasMonth && !hasDay ->
                    DateTimeStyles(UDAT_SHORT, UDAT_NONE)
                hasTime ->
                    DateTimeStyles(UDAT_SHORT, UDAT_SHORT)
                hasWeekday ->
                    DateTimeStyles(UDAT_NONE, UDAT_FULL)
                hasYear && hasMonth && hasDay ->
                    DateTimeStyles(UDAT_NONE, UDAT_MEDIUM)
                hasYear && hasMonth ->
                    DateTimeStyles(UDAT_NONE, UDAT_LONG)
                hasMonth && hasDay ->
                    DateTimeStyles(UDAT_NONE, UDAT_MEDIUM)
                else -> null
            }
        }
    }

    private fun MemScope.formatDateWithStyles(
        utcTimeMillis: Long,
        styles: DateTimeStyles,
        localeTag: String,
    ): String? {
        val status = allocStatus()
        val df = openDateFormatter(
            api = "formatDateWithStyles",
            timeStyle = styles.timeStyle,
            dateStyle = styles.dateStyle,
            localeTag = localeTag,
            pattern = null,
            patternLength = -1,
            status = status,
        ) ?: return null
        val result = formatMillis(df, utcTimeMillis.toDouble(), status)
        ohos_udat_close(df)
        return result
    }

    private fun fallbackLocale(languageTag: String): OhosPlatformLocale {
        val parts = languageTag.split('-', '_')
        val language = parts.getOrNull(0) ?: "zh"
        var script = ""
        var region = "CN"
        if (parts.size > 1) {
            val p1 = parts[1]
            if (p1.length == 4) {
                script = p1
                region = parts.getOrNull(2) ?: region
            } else {
                region = p1
            }
        }
        return OhosPlatformLocale(languageTag, language, script, region, isRtl(languageTag))
    }

    private fun defaultWeekdayNames(): List<Pair<String, String>> = listOf(
        "Monday" to "M", "Tuesday" to "T", "Wednesday" to "W", "Thursday" to "T",
        "Friday" to "F", "Saturday" to "S", "Sunday" to "S",
    )
}
