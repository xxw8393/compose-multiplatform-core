/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:JvmName("WindowInsets_notMobileKt")
@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.ui.LocalSplitPaneContentOffset
import androidx.compose.ui.LocalSplitPaneContentSize
import androidx.compose.ui.LocalSplitPaneRootInsets
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.safeContent
import androidx.compose.ui.platform.safeDrawing
import androidx.compose.ui.platform.safeGestures
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.jvm.JvmName

// TODO: https://youtrack.jetbrains.com/issue/CMP-9379

//region ohos
actual val WindowInsets.Companion.captionBar: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().captionBar.toWindowInsets()

actual val WindowInsets.Companion.displayCutout: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().displayCutout.toWindowInsets()

actual val WindowInsets.Companion.ime: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().ime.toWindowInsets()

actual val WindowInsets.Companion.mandatorySystemGestures: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().mandatorySystemGestures.toWindowInsets()

actual val WindowInsets.Companion.navigationBars: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().navigationBars.toWindowInsets()

actual val WindowInsets.Companion.statusBars: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().statusBars.toWindowInsets()

actual val WindowInsets.Companion.systemBars: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().systemBars.toWindowInsets()

actual val WindowInsets.Companion.systemGestures: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().systemGestures.toWindowInsets()

actual val WindowInsets.Companion.tappableElement: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().tappableElement.toWindowInsets()

actual val WindowInsets.Companion.cutoutPath: Path?
    @Composable
    get() = currentPlatformWindowInsets().cutoutPath

actual val WindowInsets.Companion.waterfall: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().waterfall.toWindowInsets()

actual val WindowInsets.Companion.safeDrawing: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().safeDrawing.toWindowInsets()

actual val WindowInsets.Companion.safeGestures: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().safeGestures.toWindowInsets()

actual val WindowInsets.Companion.safeContent: WindowInsets
    @Composable
    get() = currentPlatformWindowInsets().safeContent.toWindowInsets()

@Composable
private fun currentPlatformWindowInsets() =
    LocalPlatformWindowInsets.current.forContentBounds(
        offset = LocalSplitPaneContentOffset.current,
        size = LocalSplitPaneContentSize.current,
        isSplitPaneRoot = LocalSplitPaneRootInsets.current,
    )
//endregion

internal fun PlatformInsets.toWindowInsets(): WindowInsets = object : WindowInsets {
    override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int = left
    override fun getTop(density: Density): Int = top
    override fun getRight(density: Density, layoutDirection: LayoutDirection): Int = right
    override fun getBottom(density: Density): Int = bottom

    override fun toString(): String {
        return "PlatformInsets.toWindowInsets(getLeft=$left, getTop=$top, getRight=$right, getBottom=$bottom)"
    }
}
