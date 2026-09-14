/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.ui

import androidx.compose.runtime.Composable
import androidx.navigation3.scene.SceneState

/** Android has no page-level DPI system capability; no-op. */
@Composable
internal actual fun <T : Any> ObserveCurrentSceneForPageDpi(sceneState: SceneState<T>) {
}
