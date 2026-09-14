/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal enum class SplitPane {
    Left,
    Right,
}

internal object SplitModePaneNavigationTracker {
    private const val SOURCE_EXPIRY_MS: Long = 2_000L

    private var lastInteractionPane: SplitPane? = null
    private var lastInteractionAtMs: Long = 0L

    @OptIn(ExperimentalTime::class)
    fun recordInteraction(pane: SplitPane) {
        lastInteractionPane = pane
        lastInteractionAtMs = Clock.System.now().toEpochMilliseconds()
    }

    @OptIn(ExperimentalTime::class)
    fun peekRecentInteractionPane(): SplitPane? {
        val pane = lastInteractionPane ?: return null
        val ageMs = Clock.System.now().toEpochMilliseconds() - lastInteractionAtMs
        return if (ageMs in 0..SOURCE_EXPIRY_MS) pane else null
    }

    fun resetForTests() {
        lastInteractionPane = null
        lastInteractionAtMs = 0L
    }
}

internal fun Modifier.trackSplitPaneInteractions(pane: SplitPane): Modifier =
    pointerInput(pane) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                    SplitModePaneNavigationTracker.recordInteraction(pane)
                }
            }
        }
    }
