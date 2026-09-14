/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.ui

import androidx.compose.runtime.Composable
import androidx.navigation3.scene.SceneState

/**
 * HarmonyOS: notify page DPI on entry/layout change; skip when
 * [androidx.navigation3.splitmode.TwoPaneScene.showsTwoPanes]. Other platforms: no-op.
 */
@Composable
internal expect fun <T : Any> ObserveCurrentSceneForPageDpi(sceneState: SceneState<T>)
