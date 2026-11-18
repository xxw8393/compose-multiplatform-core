/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.folderstack

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.adaptive.foldcrease.FoldState
import androidx.compose.ui.adaptive.foldcrease.isHalfFolded
import androidx.compose.ui.arkui.window.WindowOrientation
import androidx.compose.ui.arkui.window.WindowOrientationManager

@Composable
actual fun AutoHalfFoldOrientationEffect(autoHalfFold: Boolean, foldState: FoldState) {
    if (!autoHalfFold) return

    val savedOriginalOrientation = remember { mutableStateOf<WindowOrientation?>(null) }
    val isInAutoRotation = remember { mutableStateOf(false) }

    val currentIsInAutoRotation = rememberUpdatedState(isInAutoRotation.value)
    val currentSavedOriginalOrientation = rememberUpdatedState(savedOriginalOrientation.value)

    DisposableEffect(foldState) {
        val isNowHalfFolded = foldState.isHalfFolded()
        if (isNowHalfFolded && !currentIsInAutoRotation.value) {
            val original = WindowOrientationManager.getPreferredOrientation()
            savedOriginalOrientation.value = original
            WindowOrientationManager.setPreferredOrientation(WindowOrientation.AUTO_ROTATION)
            isInAutoRotation.value = true
        } else if (!isNowHalfFolded && currentIsInAutoRotation.value) {
            currentSavedOriginalOrientation.value?.let { original ->
                WindowOrientationManager.setPreferredOrientation(original)
            }
            isInAutoRotation.value = false
            savedOriginalOrientation.value = null
        }
        onDispose { }
    }

    DisposableEffect(autoHalfFold) {
        onDispose {
            if (currentIsInAutoRotation.value) {
                currentSavedOriginalOrientation.value?.let { original ->
                    WindowOrientationManager.setPreferredOrientation(original)
                }
                isInAutoRotation.value = false
                savedOriginalOrientation.value = null
            }
        }
    }
}
