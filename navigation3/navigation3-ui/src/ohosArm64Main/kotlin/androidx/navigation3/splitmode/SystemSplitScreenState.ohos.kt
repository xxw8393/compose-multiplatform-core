/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.WindowStatusType
import androidx.compose.ui.window.getWindowStatus
import kotlinx.coroutines.delay

private const val ENTER_SPLIT_CONFIRMATION_MS = 280L
private const val EXIT_SPLIT_CONFIRMATION_MS = 300L

/** Returns whether system split screen must force single-pane rendering. */
@Composable
internal fun rememberSystemSplitForce(enableInSplitScreen: Boolean): Boolean {
    val windowStatus = getWindowStatus()
    var confirmedInSystemSplitScreen by remember {
        mutableStateOf(windowStatus.isSystemSplitScreen())
    }

    LaunchedEffect(windowStatus) {
        val target = windowStatus.isSystemSplitScreen()
        if (target == confirmedInSystemSplitScreen) return@LaunchedEffect

        delay(if (target) ENTER_SPLIT_CONFIRMATION_MS else EXIT_SPLIT_CONFIRMATION_MS)
        confirmedInSystemSplitScreen = target
    }

    // Enter the safe single-pane path immediately; only the exit waits for confirmation.
    return !enableInSplitScreen &&
        (windowStatus.isSystemSplitScreen() || confirmedInSystemSplitScreen)
}

private fun WindowStatusType.isSystemSplitScreen(): Boolean =
    this == WindowStatusType.SPLIT_SCREEN || this == WindowStatusType.UNDEFINED
