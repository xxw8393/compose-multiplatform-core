/*
 * Copyright 2026 Eazytec Co., Ltd.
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
package androidx.compose.ui.scene

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isAltPressed as pointerAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed as pointerCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed as pointerMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed as pointerShiftPressed

/**
 * Tracks hardware Ctrl/Shift/Alt while no pointer events are flowing (e.g. Ctrl held + mouse wheel).
 * Axis scroll payloads from ArkTS often omit modifier keys; [merge] into scroll [PointerKeyboardModifiers].
 */
internal class OhosHeldPointerKeyboardModifiers {
    private var ctrlHeld = false
    private var shiftHeld = false
    private var altHeld = false

    val isShiftHeld: Boolean
        get() = shiftHeld

    fun track(event: KeyEvent) {
        when (event.type) {
            KeyEventType.KeyDown -> {
                if (isCtrlKey(event.key) || event.isCtrlPressed) ctrlHeld = true
                if (isShiftKey(event.key) || event.isShiftPressed) shiftHeld = true
                if (isAltKey(event.key) || event.isAltPressed) altHeld = true
            }
            KeyEventType.KeyUp -> {
                if (isCtrlKey(event.key)) {
                    ctrlHeld = false
                } else if (!event.isCtrlPressed) {
                    ctrlHeld = false
                }
                if (isShiftKey(event.key)) {
                    shiftHeld = false
                } else if (!event.isShiftPressed) {
                    shiftHeld = false
                }
                if (isAltKey(event.key)) {
                    altHeld = false
                } else if (!event.isAltPressed) {
                    altHeld = false
                }
            }
            else -> {}
        }
    }

    fun merge(fromEvent: PointerKeyboardModifiers): PointerKeyboardModifiers =
        PointerKeyboardModifiers(
            isCtrlPressed = fromEvent.pointerCtrlPressed || ctrlHeld,
            isMetaPressed = fromEvent.pointerMetaPressed,
            isAltPressed = fromEvent.pointerAltPressed || altHeld,
            isShiftPressed = fromEvent.pointerShiftPressed || shiftHeld,
        )

    private fun isCtrlKey(key: Key): Boolean = key == Key.CtrlLeft || key == Key.CtrlRight

    private fun isShiftKey(key: Key): Boolean = key == Key.ShiftLeft || key == Key.ShiftRight

    private fun isAltKey(key: Key): Boolean = key == Key.AltLeft || key == Key.AltRight
}
