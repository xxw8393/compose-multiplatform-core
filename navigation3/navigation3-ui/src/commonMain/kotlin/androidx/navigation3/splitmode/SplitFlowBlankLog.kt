/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.kLog

/**
 * Change-gated debug logger for split mode page flow.
 *
 * Prints only when a slot's content actually changes (not on every recomposition)
 * via [change]. Failure paths use [always] to print every time. Prefix
 * `SplitFlowBlank:` so it can be grepped via hilog.
 */
internal object SplitFlowBlankLog {
    private const val TAG = "SplitFlowBlank"

    private val lastBySlot = mutableMapOf<String, String>()

    /** Logs only when [slot]'s [detail] differs from the previous call. */
    fun change(slot: String, detail: String) {
        if (lastBySlot[slot] != detail) {
            lastBySlot[slot] = detail
            kLog.e("$TAG: $slot $detail")
        }
    }

    /** Always logs (failure path). */
    fun always(detail: String) {
        kLog.e("$TAG: $detail")
    }

    /** Resets the change-gate state for tests. */
    fun resetForTests() {
        lastBySlot.clear()
    }
}
