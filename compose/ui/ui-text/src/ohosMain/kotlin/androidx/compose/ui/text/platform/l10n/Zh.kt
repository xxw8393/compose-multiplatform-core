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
internal val simplifiedChineseWeekdays: WeekdaySymbols = listOf(
    "星期一" to "一",
    "星期二" to "二",
    "星期三" to "三",
    "星期四" to "四",
    "星期五" to "五",
    "星期六" to "六",
    "星期日" to "日",
)

@Suppress("UnusedReceiverParameter")
internal val traditionalChineseWeekdays: WeekdaySymbols = listOf(
    "星期一" to "一",
    "星期二" to "二",
    "星期三" to "三",
    "星期四" to "四",
    "星期五" to "五",
    "星期六" to "六",
    "星期日" to "日",
)

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.zhCN(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.ZH_HANS,
    weekdayNames = simplifiedChineseWeekdays,
    shortDatePattern = "yyyy/MM/dd",
    is24HourFormat = true,
    firstDayOfWeek = 1,
)

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.zhTW(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.ZH_HANT_TW,
    weekdayNames = traditionalChineseWeekdays,
    shortDatePattern = "yyyy/MM/dd",
    is24HourFormat = true,
    firstDayOfWeek = 7,
)

@Suppress("UnusedReceiverParameter")
internal fun OhosLocaleTables.zhHK(): OhosLocaleTable = OhosLocaleTable(
    kind = OhosLocaleKind.ZH_HANT_HK,
    weekdayNames = traditionalChineseWeekdays,
    shortDatePattern = "yyyy/MM/dd",
    is24HourFormat = true,
    firstDayOfWeek = 7,
)
