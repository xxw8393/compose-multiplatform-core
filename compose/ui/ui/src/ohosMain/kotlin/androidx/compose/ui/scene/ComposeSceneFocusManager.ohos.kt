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

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.accessibility.isFocusedSemanticsNodeEditableText
import androidx.compose.ui.semantics.SemanticsOwner

/**
 * `true` when the scene has focus on a non-text-input element (e.g. Button after Tab).
 * Used to avoid clearing focus when IME sends HIDE after moving focus away from a TextField.
 *
 * When [semanticsOwner] is null (fusion before accessibility tree is registered), falls back to
 * [FocusOwner.activeFocusTargetNode] and [PlatformTextInputModifierNode] on the focus chain.
 */
@InternalComposeUiApi
internal fun ComposeSceneFocusManager.hasFocusedNonTextInput(semanticsOwner: SemanticsOwner?): Boolean {
    if (!hasFocus) return false
    return !hasFocusedTextInput(semanticsOwner)
}

/** `true` when focus is on an editable text field / platform text input. */
@InternalComposeUiApi
internal fun ComposeSceneFocusManager.hasFocusedTextInput(semanticsOwner: SemanticsOwner?): Boolean {
    if (!hasFocus) return false
    return when {
        semanticsOwner != null -> semanticsOwner.isFocusedSemanticsNodeEditableText()
        else -> accessFocusOwner().isActiveFocusOnTextInput()
    }
}
