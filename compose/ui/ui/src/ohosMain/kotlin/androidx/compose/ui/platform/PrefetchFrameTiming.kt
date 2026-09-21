/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.InternalComposeUiApi

@InternalComposeUiApi
data class PrefetchFrameTiming(
    val frameSequence: Long,
    val localDeadlineNs: Long,
    val budgetSource: PrefetchBudgetSource,
)

@InternalComposeUiApi
enum class PrefetchBudgetSource { ArkUiIdleTimeLeft, TrustedVsyncDeadline }

@InternalComposeUiApi
fun interface PrefetchFrameCallback {
    fun doPrefetchFrame(timing: PrefetchFrameTiming)
}
