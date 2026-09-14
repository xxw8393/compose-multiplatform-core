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
package androidx.compose.ui.adaptive.breakpoint

import androidx.compose.runtime.Immutable

/**
 * Width breakpoint enum based on window width in dp.
 * XS: (0, 320)  SM: [320, 600)  MD: [600, 840)  LG: [840, 1440)  XL: [1440, +∞)
 */
@Immutable
enum class WidthBreakpoint(val value: String) {
    XS("xs"), SM("sm"), MD("md"), LG("lg"), XL("xl");

    companion object {
        fun fromString(value: String): WidthBreakpoint =
            entries.find { it.value == value } ?: SM
    }
}
