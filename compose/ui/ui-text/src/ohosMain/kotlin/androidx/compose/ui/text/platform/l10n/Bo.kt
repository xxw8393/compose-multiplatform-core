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

/** Monday..Sunday; narrow abbreviations aligned with Intl on HarmonyOS (bo-CN parity). */
@Suppress("UnusedReceiverParameter")
internal val tibetanWeekdays: WeekdaySymbols = listOf(
    "གཟའ་ཟླ་བ་" to "ཟླ",
    "གཟའ་མིག་དམར་" to "མི",
    "གཟའ་ལྷག་པ་" to "ཧླ",
    "གཟའ་ཕུར་བུ་" to "ཕུ",
    "གཟའ་པ་སངས་" to "ས",
    "གཟའ་སྤེན་པ་" to "སྤེ",
    "གཟའ་ཉི་མ་" to "ཉི",
)

/** Tibetan ordinal month stems for yMMMM / yMMMMEEEEd (HarmonyOS i18n device golden). */
internal val boMonthStems = arrayOf(
    "ཟླ་བ་དང་པོ",
    "ཟླ་བ་གཉིས་པ",
    "ཟླ་བ་གསུམ་པ",
    "ཟླ་བ་བཞི་པ",
    "ཟླ་བ་ལྔ་པ",
    "ཟླ་བ་དྲུག་པ",
    "ཟླ་བ་བདུན་པ",
    "ཟླ་བ་བརྒྱད་པ",
    "ཟླ་བ་དགུ་པ",
    "ཟླ་བ་བཅུ་པ",
    "ཟླ་བ་བཅུ་གཅིག་པ",
    "ཟླ་བ་བཅུ་གཉིས་པ",
)

/** Suffix ་འི་ཚེས (leading tsheg before འི, NAPI golden parity). */
internal const val boMonthSuffix = "\u0F0B\u0F60\u0F72\u0F0B\u0F5A\u0F7A\u0F66"

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.bo(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.BO,
    weekdayNames = tibetanWeekdays,
    shortDatePattern = "yyyy/MM/dd",
    is24HourFormat = true,
    firstDayOfWeek = 1,
)
