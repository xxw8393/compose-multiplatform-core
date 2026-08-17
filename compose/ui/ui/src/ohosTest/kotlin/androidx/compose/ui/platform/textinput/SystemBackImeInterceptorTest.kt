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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemBackImeInterceptorTest {
    @Test
    fun visibleKeyboardWithActiveSession_hidesAndConsumesBack() {
        var hideCount = 0
        val interceptor =
            SystemBackImeInterceptor(
                hasActiveSession = { true },
                hideSoftKeyboard = { hideCount++ },
            )

        interceptor.keyboardWillShow()

        assertTrue(interceptor.consumeBackIfKeyboardVisible())
        assertEquals(1, hideCount)
    }

    @Test
    fun hiddenKeyboard_doesNotConsumeBack() {
        var hideCount = 0
        val interceptor =
            SystemBackImeInterceptor(
                hasActiveSession = { true },
                hideSoftKeyboard = { hideCount++ },
            )

        assertFalse(interceptor.consumeBackIfKeyboardVisible())
        assertEquals(0, hideCount)
    }

    @Test
    fun visibleKeyboardWithoutActiveComposeSession_doesNotConsumeBack() {
        var hideCount = 0
        val interceptor =
            SystemBackImeInterceptor(
                hasActiveSession = { false },
                hideSoftKeyboard = { hideCount++ },
            )

        interceptor.keyboardWillShow()

        assertFalse(interceptor.consumeBackIfKeyboardVisible())
        assertEquals(0, hideCount)
    }

    @Test
    fun keyboardHide_allowsNextBackToReachPage() {
        var hideCount = 0
        val interceptor =
            SystemBackImeInterceptor(
                hasActiveSession = { true },
                hideSoftKeyboard = { hideCount++ },
            )

        interceptor.keyboardWillShow()
        assertTrue(interceptor.consumeBackIfKeyboardVisible())

        interceptor.keyboardWillHide()

        assertFalse(interceptor.consumeBackIfKeyboardVisible())
        assertEquals(1, hideCount)
    }

    @Test
    fun rapidRepeatedBack_beforeHideCallback_keepsPageBlocked() {
        var hideCount = 0
        val interceptor =
            SystemBackImeInterceptor(
                hasActiveSession = { true },
                hideSoftKeyboard = { hideCount++ },
            )

        interceptor.keyboardWillShow()

        assertTrue(interceptor.consumeBackIfKeyboardVisible())
        assertTrue(interceptor.consumeBackIfKeyboardVisible())
        assertEquals(2, hideCount)

        interceptor.keyboardWillHide()
        assertFalse(interceptor.consumeBackIfKeyboardVisible())
    }

    @Test
    fun sessionEndsBeforeKeyboardCallback_doesNotSwallowPageBack() {
        var hasActiveSession = true
        var hideCount = 0
        val interceptor =
            SystemBackImeInterceptor(
                hasActiveSession = { hasActiveSession },
                hideSoftKeyboard = { hideCount++ },
            )

        interceptor.keyboardWillShow()
        hasActiveSession = false

        assertFalse(interceptor.consumeBackIfKeyboardVisible())
        assertEquals(0, hideCount)
    }

    @Test
    fun transientHideShow_restoresKeyboardFirstBackPolicy() {
        var hideCount = 0
        val interceptor =
            SystemBackImeInterceptor(
                hasActiveSession = { true },
                hideSoftKeyboard = { hideCount++ },
            )

        interceptor.keyboardWillShow()
        interceptor.keyboardWillHide()
        interceptor.keyboardWillShow()

        assertTrue(interceptor.consumeBackIfKeyboardVisible())
        assertEquals(1, hideCount)
    }
}
