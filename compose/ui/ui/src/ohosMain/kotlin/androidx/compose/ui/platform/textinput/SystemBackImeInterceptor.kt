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

/**
 * Gives a visible software keyboard first refusal on a system Back event.
 *
 * Page toolbar buttons do not enter this path; they keep invoking their business navigation
 * callbacks directly. This distinction lets a system edge-back dismiss the IME first without
 * delaying explicit page navigation.
 */
internal class SystemBackImeInterceptor(
    private val hasActiveSession: () -> Boolean,
    private val hideSoftKeyboard: () -> Unit,
) {
    private var isSoftwareKeyboardVisible = false

    fun keyboardWillShow() {
        isSoftwareKeyboardVisible = true
    }

    fun keyboardWillHide() {
        isSoftwareKeyboardVisible = false
    }

    fun consumeBackIfKeyboardVisible(): Boolean {
        if (!isSoftwareKeyboardVisible || !hasActiveSession()) return false
        hideSoftKeyboard()
        return true
    }
}
