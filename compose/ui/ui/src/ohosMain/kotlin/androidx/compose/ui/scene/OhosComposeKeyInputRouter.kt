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
@file:OptIn(
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
)

package androidx.compose.ui.scene

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.textinput.TextInputService

/**
 * Key routing aligned with UIKit mediator — text input preview, context-menu synthesis, then scene.
 */
@OptIn(InternalComposeApi::class)
internal class OhosComposeKeyInputRouter(
    private val textInputService: TextInputService,
    private val inputModeManager: InputModeManager,
    private val scene: () -> ComposeScene,
    private val heldModifiers: OhosHeldPointerKeyboardModifiers,
    private val pointerInputRouter: OhosComposePointerInputRouter,
) {
    var onPreviewKeyEvent: (KeyEvent) -> Boolean = { false }
    var onKeyEvent: (KeyEvent) -> Boolean = { false }

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        heldModifiers.track(event)
        // Switch before dispatch: a focused control may consume navigation or typing keys.
        if (
            event.type == KeyEventType.KeyDown &&
                (event.utf16CodePoint != 0 ||
                    event.ohosToFocusDirection() != null ||
                    when (event.key) {
                        Key.Tab,
                        Key.Enter,
                        Key.NumPadEnter,
                        Key.DirectionCenter,
                        Key.MoveHome,
                        Key.MoveEnd,
                        Key.Backspace,
                        Key.Delete,
                        Key.Escape,
                        Key.Menu,
                        Key.F10 -> true
                        else -> false
                    })
        ) {
            inputModeManager.requestInputMode(InputMode.Keyboard)
        }
        if (textInputService.onPreviewKeyEvent(event)) {
            return true
        }
        if (tryDispatchSyntheticTextContextMenuKey(event)) {
            return true
        }
        if (onPreviewKeyEvent(event)) {
            return true
        }
        if (scene().sendKeyEvent(event)) {
            return true
        }
        if (tryMoveFocusFromDirectionKey(event)) {
            return true
        }
        if (tryClearFocusOnEscapeKeyDown(event)) {
            return true
        }
        if (onKeyEvent(event)) {
            return true
        }
        return false
    }

    fun setKeyEventListener(
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
    ) {
        this.onPreviewKeyEvent = onPreviewKeyEvent ?: { false }
        this.onKeyEvent = onKeyEvent ?: { false }
    }

    /**
     * Ohos only, when Escape is pressed, clear focus.
     */
    private fun tryClearFocusOnEscapeKeyDown(event: KeyEvent): Boolean {
        if (event.key != Key.Escape || event.type != KeyEventType.KeyDown) {
            return false
        }
        val focusManager = scene().focusManager
        if (!focusManager.hasFocus) {
            return false
        }
        focusManager.clearFocus()
        return true
    }

    /**
     * 2D focus traversal for direction / page keys after the scene dispatches to the focused
     * node. If [androidx.compose.ui.focus.FocusManager.moveFocus] succeeds,
     * the key is consumed; otherwise the event falls through.
     */
    private fun tryMoveFocusFromDirectionKey(event: KeyEvent): Boolean {
        val focusDirection = event.ohosToFocusDirection() ?: return false
        val currentScene = scene()
        return currentScene.focusManager.accessFocusOwner().moveFocus(focusDirection)
    }

    /**
     * Shift+F10 / Menu → synthetic secondary click at the focused control center so existing
     * [ContextMenuArea] right-click handling opens the menu without commonMain layout changes.
     */
    private fun tryDispatchSyntheticTextContextMenuKey(event: KeyEvent): Boolean {
        if (!isOhosTextContextMenuKeyEvent(event, heldModifiers.isShiftHeld)) {
            return false
        }
        val focusManager = scene().focusManager
        if (!focusManager.hasFocus) {
            return false
        }
        val anchor = focusManager.getFocusRect(afterLayout = true)?.center ?: return false
        pointerInputRouter.dispatchSyntheticSecondaryClick(anchor)
        inputModeManager.requestInputMode(InputMode.Keyboard)
        return true
    }
}
