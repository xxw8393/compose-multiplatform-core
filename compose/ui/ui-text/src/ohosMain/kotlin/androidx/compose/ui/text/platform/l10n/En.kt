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

@Suppress("UnusedReceiverParameter")
internal val englishWeekdays: WeekdaySymbols = listOf(
    "Monday" to "M",
    "Tuesday" to "T",
    "Wednesday" to "W",
    "Thursday" to "T",
    "Friday" to "F",
    "Saturday" to "S",
    "Sunday" to "S",
)

/** Material3 DatePicker skeleton month names (en-US golden). */
internal val enMonthsAbbr = arrayOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)

internal val enMonthsFull = arrayOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.en(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.EN_US,
    weekdayNames = englishWeekdays,
    shortDatePattern = "yyyy/MM/dd",
    is24HourFormat = false,
    firstDayOfWeek = 7,
)

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.enUS(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.EN_US,
    weekdayNames = englishWeekdays,
    shortDatePattern = "yyyy/MM/dd",
    is24HourFormat = false,
    firstDayOfWeek = 7,
)

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.enGB(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.EN_US,
    weekdayNames = englishWeekdays,
    shortDatePattern = "dd/MM/yyyy",
    is24HourFormat = true,
    firstDayOfWeek = 1,
)
