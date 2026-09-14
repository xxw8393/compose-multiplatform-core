/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.arkui.window.PageDpiNotifier
import androidx.navigation3.scene.SceneState
import androidx.navigation3.splitmode.TwoPaneScene
import androidx.navigation3.splitmode.pageName
import androidx.navigation3.splitmode.showsSplitPanes
import kotlinx.coroutines.awaitCancellation

/**
 * HarmonyOS page-level DPI: skip while [TwoPaneScene.showsTwoPanes], otherwise notify via CAPI.
 * Prefer [TwoPaneScene.showsTwoPanes] over `is TwoPaneScene` (bridge may keep the scene type).
 */
@Composable
internal actual fun <T : Any> ObserveCurrentSceneForPageDpi(sceneState: SceneState<T>) {
    val currentEntry = sceneState.entries.lastOrNull() ?: return
    val currentScene = sceneState.currentScene
    val isTwoPaneVisible = currentScene.showsSplitPanes
    val pageName = currentEntry.pageName()
    LaunchedEffect(pageName, isTwoPaneVisible) {
        if (isTwoPaneVisible) {
            PageDpiNotifier.beginMultiPaneSkip("two-pane scene, pageName=$pageName")
            try {
                awaitCancellation()
            } finally {
                PageDpiNotifier.endMultiPaneSkip()
            }
        } else {
            PageDpiNotifier.notifyPageChangedWhenWindowReady(pageName)
        }
    }
}
