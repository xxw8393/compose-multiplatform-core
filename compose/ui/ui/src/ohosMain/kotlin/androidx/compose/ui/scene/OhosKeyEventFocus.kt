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

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * Maps hardware direction / page keys to [FocusDirection] for OHOS keyboard focus traversal.
 *
 * Tab / Shift+Tab remain on the existing [androidx.compose.ui.node.RootNodeOwner] path via
 * [ComposeScene.sendKeyEvent]. Enter / Escape are intentionally excluded here.
 */
internal fun KeyEvent.ohosToFocusDirection(): FocusDirection? {
    if (type != KeyEventType.KeyDown) return null
    return when (key) {
        Key.DirectionRight -> FocusDirection.Right
        Key.DirectionLeft -> FocusDirection.Left
        Key.DirectionUp, Key.PageUp -> FocusDirection.Up
        Key.DirectionDown, Key.PageDown -> FocusDirection.Down
        else -> null
    }
}
