/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.debugInspectorInfo

actual fun Modifier.safeDrawingPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "safeDrawingPadding" }) {
        WindowInsets.safeDrawing
    }

actual fun Modifier.safeGesturesPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "safeGesturesPadding" }) {
        WindowInsets.safeGestures
    }

actual fun Modifier.safeContentPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "safeContentPadding" }) {
        WindowInsets.safeContent
    }

actual fun Modifier.systemBarsPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "systemBarsPadding" }) {
        WindowInsets.systemBars
    }

actual fun Modifier.displayCutoutPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "displayCutoutPadding" }) {
        WindowInsets.displayCutout
    }

actual fun Modifier.statusBarsPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "statusBarsPadding" }) {
        WindowInsets.statusBars
    }

actual fun Modifier.imePadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "imePadding" }) {
        WindowInsets.ime
    }

actual fun Modifier.navigationBarsPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "navigationBarsPadding" }) {
        WindowInsets.navigationBars
    }

actual fun Modifier.captionBarPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "captionBarPadding" }) {
        WindowInsets.captionBar
    }

actual fun Modifier.waterfallPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "waterfallPadding" }) {
        WindowInsets.waterfall
    }

actual fun Modifier.systemGesturesPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "systemGesturesPadding" }) {
        WindowInsets.systemGestures
    }

actual fun Modifier.mandatorySystemGesturesPadding(): Modifier =
    windowInsetsPadding(debugInspectorInfo { name = "mandatorySystemGesturesPadding" }) {
        WindowInsets.mandatorySystemGestures
    }

@Suppress("NOTHING_TO_INLINE")
@Stable
private inline fun Modifier.windowInsetsPadding(
    noinline inspectorInfo: InspectorInfo.() -> Unit,
    crossinline insetsCalculation: @Composable () -> WindowInsets
): Modifier = composed(inspectorInfo) {
    val insets = insetsCalculation()
    this.windowInsetsPadding(insets)
}
