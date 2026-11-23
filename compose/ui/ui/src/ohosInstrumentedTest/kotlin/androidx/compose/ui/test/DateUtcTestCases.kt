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

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package androidx.compose.ui.test

import androidx.compose.material3.CalendarLocale
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.internal.PlatformDateFormat
import androidx.compose.ui.text.platform.OhosLocaleDateTables
import androidx.compose.ui.text.platform.icu.OhosIcuTextPlatformHelper

/**
 * Canonical OHOS device validation for the DatePicker UTC contract (HAP libkn.so).
 * ui-text/material3 module ohosTest test.kexe cannot run standalone on device; keep
 * regression here via [ohosComputationTest] instead of duplicating kotlin.test UT.
 */
@OptIn(ExperimentalMaterial3Api::class, kotlin.experimental.ExperimentalNativeApi::class)
internal object DateUtcTestCases {
    private const val Suite = "DateUtcTests"
    private const val January2022UtcMillis = 1640995200000L
    private const val March92024UtcMillis = 1709942400000L

    fun registerAll() {
        registerKotlinTableTests()
        registerIcuTests()
        registerPlatformDateFormatTests()
    }

    private fun registerKotlinTableTests() {
        ohosComputationTest("ui_text.parse_slash_pattern_utc_midnight", Suite) {
            val millis = OhosLocaleDateTables.parseDate("2024/03/09", "yyyy/MM/dd", "zh-CN")
            assertEquals(March92024UtcMillis, millis, "Kotlin slash parse")
            assertEquals(Triple(2024, 3, 9), OhosLocaleDateTables.decodeUtcDate(millis!!), "Kotlin civil day")
        }

        ohosComputationTest("ui_text.parse_iso_and_us_patterns_keep_civil_day", Suite) {
            assertEquals(
                March92024UtcMillis,
                OhosLocaleDateTables.parseDate("2024-03-09", "yyyy-MM-dd", "en-US"),
                "Kotlin ISO parse",
            )
            assertEquals(
                March92024UtcMillis,
                OhosLocaleDateTables.parseDate("3/9/2024", "M/d/yyyy", "en-US"),
                "Kotlin US parse",
            )
        }

        ohosComputationTest("ui_text.format_parse_round_trip", Suite) {
            val formatted = OhosLocaleDateTables.formatWithPattern(
                March92024UtcMillis,
                "yyyy/MM/dd",
                "zh-CN",
            )
            assertEquals("2024/03/09", formatted, "Kotlin format")
            assertEquals(
                March92024UtcMillis,
                OhosLocaleDateTables.parseDate(formatted!!, "yyyy/MM/dd", "zh-CN"),
                "Kotlin round trip",
            )
            assertEquals(
                "2022/01/01",
                OhosLocaleDateTables.formatWithPattern(January2022UtcMillis, "yyyy/MM/dd", "zh-CN"),
                "Kotlin format January 2022",
            )
        }
    }

    private fun registerIcuTests() {
        ohosComputationTest("ui_text.icu_parse_slash_pattern_utc_midnight", Suite) {
            val millis = OhosIcuTextPlatformHelper.parseDate("2024/03/09", "yyyy/MM/dd", "zh-CN")
            assertEquals(March92024UtcMillis, millis, "ICU slash parse")
            assertEquals(
                Triple(2024, 3, 9),
                OhosLocaleDateTables.decodeUtcDate(millis!!),
                "ICU civil day",
            )
        }

        ohosComputationTest("ui_text.icu_parse_iso_pattern_utc_midnight", Suite) {
            val millis = OhosIcuTextPlatformHelper.parseDate("2024-03-09", "yyyy-MM-dd", "en-US")
            assertEquals(March92024UtcMillis, millis, "ICU ISO parse")
        }

        ohosComputationTest("ui_text.icu_format_parse_round_trip", Suite) {
            val formatted = OhosIcuTextPlatformHelper.formatDateWithPattern(
                March92024UtcMillis,
                "yyyy/MM/dd",
                "zh-CN",
            )
            assertEquals("2024/03/09", formatted, "ICU format")
            assertEquals(
                March92024UtcMillis,
                OhosIcuTextPlatformHelper.parseDate(formatted!!, "yyyy/MM/dd", "zh-CN"),
                "ICU round trip",
            )
        }
    }

    private fun registerPlatformDateFormatTests() {
        ohosComputationTest("material3.platform_date_format_slash_pattern_utc", Suite) {
            val locale = CalendarLocale(language = "zh", region = "CN")
            val format = PlatformDateFormat(locale)
            val cache = mutableMapOf<String, Any>()
            val parsed = format.parse("2024/03/09", "yyyy/MM/dd", locale, cache)
            assertEquals(2024, parsed?.year, "PlatformDateFormat year")
            assertEquals(3, parsed?.month, "PlatformDateFormat month")
            assertEquals(9, parsed?.dayOfMonth, "PlatformDateFormat day")
            assertEquals(March92024UtcMillis, parsed?.utcTimeMillis, "PlatformDateFormat millis")
            assertEquals(
                "2024/03/09",
                format.formatWithPattern(March92024UtcMillis, "yyyy/MM/dd", cache),
                "PlatformDateFormat format",
            )
        }
    }

    private fun <T> assertEquals(expected: T, actual: T, message: String) {
        if (expected != actual) {
            throw AssertionError("$message. Expected <$expected>, actual <$actual>")
        }
    }
}
