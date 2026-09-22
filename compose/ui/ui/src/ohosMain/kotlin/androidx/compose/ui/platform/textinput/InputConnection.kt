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

package androidx.compose.ui.platform.textinput

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import platform.IMEKit.InputMethod.IME_DIRECTION_DOWN
import platform.IMEKit.InputMethod.IME_DIRECTION_LEFT
import platform.IMEKit.InputMethod.IME_DIRECTION_RIGHT
import platform.IMEKit.InputMethod.IME_DIRECTION_UP

internal interface InputConnection {

    fun insertText(text: String)

    fun deleteBackward(length: Int = 1)

    fun setPreviewText(text: String, rangeStart: Int, rangeEnd: Int)

    fun finishTextPreview()

    fun sendKeyEvent(event: KeyEvent)

    fun selectRange(start: Int, end: Int)

    fun performEditorAction(editorAction: Int): Boolean
}

@OptIn(InternalComposeUiApi::class)
internal fun InputConnection.moveCursor(direction: Int, extendSelection: Boolean = false) {
    val key =
        when (direction) {
            IME_DIRECTION_UP.toInt() -> Key.DirectionUp
            IME_DIRECTION_DOWN.toInt() -> Key.DirectionDown
            IME_DIRECTION_LEFT.toInt() -> Key.DirectionLeft
            IME_DIRECTION_RIGHT.toInt() -> Key.DirectionRight
            else -> return
        }
    // Reuse TextField's layout/grapheme navigation without inheriting held hardware modifiers.
    sendKeyEvent(
        KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = extendSelection, nativeEvent = this)
    )
    sendKeyEvent(
        KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = extendSelection, nativeEvent = this)
    )
}
