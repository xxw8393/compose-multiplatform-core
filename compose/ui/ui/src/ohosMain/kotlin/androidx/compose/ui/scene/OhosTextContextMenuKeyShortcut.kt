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
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * Whether [event] is Shift+F10 or Menu — handled at [ComposeSceneMediator] via synthetic
 * right-click so foundation commonMain layout does not need ContextMenuArea wrapper changes.
 */
internal fun isOhosTextContextMenuKeyEvent(
    event: KeyEvent,
    shiftHeld: Boolean = false,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val effectiveShift = event.isShiftPressed || shiftHeld
    if (effectiveShift && event.key == Key.F10) return true
    if (event.key == Key.Menu) return true
    return false
}
