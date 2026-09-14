/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.window

import androidx.compose.runtime.Composable

enum class WindowStatusType(val value: Int) {
    UNDEFINED(0),
    FULL_SCREEN(1),
    MAXIMIZE(2),
    MINIMIZE(3),
    FLOATING(4),
    SPLIT_SCREEN(5);

    companion object {
        fun fromValue(value: Int): WindowStatusType {
            return entries.find { it.value == value } ?: UNDEFINED
        }
    }
}

@Composable
internal expect fun getWindowStatus(): WindowStatusType
