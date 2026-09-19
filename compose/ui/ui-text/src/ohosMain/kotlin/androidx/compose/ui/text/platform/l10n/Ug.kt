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

/** Monday..Sunday; aligned with ug-CN / ug glibc & Intl weekday names. */
@Suppress("UnusedReceiverParameter")
internal val uyghurWeekdays: WeekdaySymbols = listOf(
    "دۈشەنبە" to "د",
    "سەيشەنبە" to "س",
    "چارشەنبە" to "چ",
    "پەيشەنبە" to "پ",
    "جۈمە" to "ج",
    "شەنبە" to "ش",
    "يەكشەنبە" to "ي",
)

/** HarmonyOS i18n legacy month names; skeleton LOCAL uses numeric `{m}-ئاي` template instead. */
internal val ugMonthNames = arrayOf(
    "يانۋار", "فېۋرال", "مارت", "ئاپرېل", "ماي", "ئىيۇن",
    "ئىيۇل", "ئاۋغۇست", "سېنتەبىر", "ئۆكتەبىر", "نويابىر", "دېكابىر",
)

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.ug(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.UG,
    weekdayNames = uyghurWeekdays,
    shortDatePattern = "yyyy/MM/dd",
    is24HourFormat = true,
    firstDayOfWeek = 1,
)
