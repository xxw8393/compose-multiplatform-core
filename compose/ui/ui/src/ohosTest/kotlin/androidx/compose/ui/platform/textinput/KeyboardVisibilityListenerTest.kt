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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.InteropContentWrappingDelegate
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class KeyboardVisibilityListenerTest {
    @Test
    fun keyboardHeightZero_resetsFocusOffsetWithoutClearingFocus() = runTest {
        val callback = RecordingKeyboardHideCallback()
        val focusOffset = mutableStateOf(12.dp)
        val listener = createListener(callback, focusOffset)

        try {
            listener.keyboardInsetWillAnimateToZero()

            assertEquals(0.dp, focusOffset.value)
            assertEquals(0, callback.invocationCount)
        } finally {
            listener.dispose()
        }
    }

    @Test
    fun semanticHide_clearsFocusImmediately() = runTest {
        val callback = RecordingKeyboardHideCallback()
        val listener = createListener(callback)

        try {
            listener.keyboardWillHideFromImeStatus()

            assertEquals(1, callback.invocationCount)
        } finally {
            listener.dispose()
        }
    }

    @Test
    fun heightZeroThenShow_keyboardTypeSwitchDoesNotClearFocus() = runTest {
        val callback = RecordingKeyboardHideCallback()
        val focusOffset = mutableStateOf(12.dp)
        val listener = createListener(callback, focusOffset)

        try {
            listener.keyboardInsetWillAnimateToZero()
            listener.keyboardWillShow(keyboardHeight = 760f)

            assertEquals(0, callback.invocationCount)
        } finally {
            listener.dispose()
        }
    }

    @Test
    fun imeSessionEnd_clearsFocusAndFocusOffset() = runTest {
        val callback = RecordingKeyboardHideCallback()
        val focusOffset = mutableStateOf(12.dp)
        val listener = createListener(callback, focusOffset)

        try {
            listener.keyboardImeSessionDidEnd()

            assertEquals(0.dp, focusOffset.value)
            assertEquals(1, callback.invocationCount)
        } finally {
            listener.dispose()
        }
    }

    @Test
    fun physicalKeyboardPanelHide_keepsFocusButResetsFocusOffset() = runTest {
        val callback = RecordingKeyboardHideCallback()
        val focusOffset = mutableStateOf(12.dp)
        val listener = createListener(callback, focusOffset)

        try {
            listener.keyboardSoftKeyboardPanelDidHide()

            assertEquals(0.dp, focusOffset.value)
            assertEquals(0, callback.invocationCount)
        } finally {
            listener.dispose()
        }
    }

    @Test
    fun callbacksAfterDispose_areIgnoredAndDoNotMutateInsets() = runTest {
        val callback = RecordingKeyboardHideCallback()
        val focusOffset = mutableStateOf(12.dp)
        val listener = createListener(callback, focusOffset)

        listener.dispose()
        listener.dispose()
        listener.keyboardWillShow(keyboardHeight = 800f)
        listener.keyboardInsetWillAnimateToZero()
        listener.keyboardWillHideFromImeStatus()
        listener.keyboardSoftKeyboardPanelDidHide()
        listener.keyboardImeSessionDidEnd()

        assertEquals(12.dp, focusOffset.value)
        assertEquals(0, callback.invocationCount)
    }

    private fun createListener(
        callback: RecordingKeyboardHideCallback,
        focusOffset: MutableState<Dp> = mutableStateOf(0.dp),
    ) =
        KeyboardVisibilityListenerImpl(
            density = { Density(1f) },
            keyboardAvoidFocusOffsetState = focusOffset,
            sceneMediatorProvider = { error("Scene mediator must not be queried by this test") },
            focusManagerProvider = { unusedFocusManager },
            interopWrapping = callback,
            focusedRectProvider = { null },
            hasFocusedNonTextInputProvider = { false },
        )

    private class RecordingKeyboardHideCallback : InteropContentWrappingDelegate {
        var invocationCount = 0

        @Composable override fun wrapContent(content: @Composable () -> Unit) = content()

        override fun shouldSkipKeyboardShow(): Boolean = false

        override fun onKeyboardHide(focusManager: ComposeSceneFocusManager) {
            invocationCount++
        }
    }

    private companion object {
        val unusedFocusManager =
            ComposeSceneFocusManager(
                focusOwner = { error("Focus owner must not be queried by this test") },
                measureAndLayout = { error("Layout must not run in this test") },
            )
    }
}
