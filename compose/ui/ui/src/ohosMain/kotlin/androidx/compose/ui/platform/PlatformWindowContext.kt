/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

package androidx.compose.ui.platform

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round

/**
 * PlatformWindowContext
 *
 * @author gavinbaoliu
 * @since 2024/5/14
 */
internal class PlatformWindowContext {
    private val _windowInfo = WindowInfoImpl()
    val windowInfo: WindowInfo get() = _windowInfo

    private var hostSize by mutableStateOf(IntSize.Zero)
    private var windowSize: IntSize? = null

    val hostBoundsInWindow: IntRect?
        get() =
            if (positionInWindow.isSpecified && hostSize.width > 0 && hostSize.height > 0) {
                IntRect(positionInWindow.round(), hostSize)
            } else {
                null
            }

    var positionInWindow by mutableStateOf(Offset.Unspecified)
        private set

    var positionOnScreen: Offset = Offset.Unspecified
        private set

    fun setWindowFocused(focused: Boolean) {
        _windowInfo.isWindowFocused = focused
    }

    fun setContainerSize(size: IntSize) {
        hostSize = size
        // Surface callbacks report the host size, not the containing window's size.
        if (windowSize == null) _windowInfo.containerSize = size
    }

    fun setWindowSize(size: IntSize): Boolean {
        if (size.width <= 0 || size.height <= 0 || windowSize == size) return false
        windowSize = size
        _windowInfo.containerSize = size
        return true
    }

    fun setCoordinateOffsets(positionInWindow: Offset, positionOnScreen: Offset): Boolean {
        if (
            this.positionInWindow == positionInWindow &&
                this.positionOnScreen == positionOnScreen
        ) {
            return false
        }
        this.positionInWindow = positionInWindow
        this.positionOnScreen = positionOnScreen
        return true
    }

    fun clearCoordinateOffsets(): Boolean {
        if (
            positionInWindow == Offset.Unspecified &&
                positionOnScreen == Offset.Unspecified
        ) {
            return false
        }
        positionInWindow = Offset.Unspecified
        positionOnScreen = Offset.Unspecified
        return true
    }
}
