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

package androidx.compose.ui.platform.textinput

import kotlin.test.Test
import kotlin.test.assertEquals

class OhosImeVisibilityRouterTest {
    private var listenedToken = 7L
    private var physicalKeyboardConnected = false
    private val listener = RecordingListener()
    private val router =
        OhosImeVisibilityRouter(
            currentListenedToken = { listenedToken },
            physicalKeyboardConnected = { physicalKeyboardConnected },
            listenerProvider = { listener },
        )

    @Test
    fun staleToken_isIgnored() {
        router.onSendKeyboardStatus(KEYBOARD_STATUS_HIDE, token = 6L)

        assertEquals(0, listener.semanticHideCount)
        assertEquals(0, listener.panelHideCount)
    }

    @Test
    fun semanticHide_isImmediateAndDeduplicatedPerSession() {
        router.onImeSessionSubscribed()
        router.onSendKeyboardStatus(KEYBOARD_STATUS_HIDE, listenedToken)
        router.onSendKeyboardStatus(KEYBOARD_STATUS_HIDE, listenedToken)

        assertEquals(1, listener.semanticHideCount)
    }

    @Test
    fun newSession_resetsSemanticHideDedupe() {
        router.onSendKeyboardStatus(KEYBOARD_STATUS_HIDE, listenedToken)
        router.onImeSessionSubscribed()
        router.onSendKeyboardStatus(KEYBOARD_STATUS_HIDE, listenedToken)

        assertEquals(2, listener.semanticHideCount)
    }

    @Test
    fun physicalKeyboardHide_isPanelOnlyAndDoesNotPoisonSemanticDedupe() {
        physicalKeyboardConnected = true
        router.onSendKeyboardStatus(KEYBOARD_STATUS_HIDE, listenedToken)
        physicalKeyboardConnected = false
        router.onSendKeyboardStatus(KEYBOARD_STATUS_HIDE, listenedToken)

        assertEquals(1, listener.panelHideCount)
        assertEquals(1, listener.semanticHideCount)
    }

    @Test
    fun physicalKeyboardShow_isPanelOnly() {
        physicalKeyboardConnected = true
        router.onSendKeyboardStatus(KEYBOARD_STATUS_SHOW, listenedToken)

        assertEquals(1, listener.panelShowCount)
    }

    @Test
    fun unsubscribeOnlyNotifiesForRealSessionEnd() {
        router.onImeSessionUnsubscribed(notifySessionEnd = false)
        assertEquals(0, listener.sessionEndCount)

        router.onImeSessionUnsubscribed(notifySessionEnd = true)
        assertEquals(1, listener.sessionEndCount)
    }

    private class RecordingListener : KeyboardVisibilityListener {
        var semanticHideCount = 0
        var panelHideCount = 0
        var panelShowCount = 0
        var sessionEndCount = 0

        override fun keyboardWillShow(keyboardHeight: Float) = Unit

        override fun keyboardWillHideFromImeStatus() {
            semanticHideCount++
        }

        override fun keyboardSoftKeyboardPanelDidHide() {
            panelHideCount++
        }

        override fun keyboardSoftKeyboardPanelDidShow() {
            panelShowCount++
        }

        override fun keyboardImeSessionDidEnd() {
            sessionEndCount++
        }

        override fun keyboardInsetWillAnimateToZero() = Unit

        override fun dispose() = Unit
    }

    private companion object {
        const val KEYBOARD_STATUS_HIDE = 1
        const val KEYBOARD_STATUS_SHOW = 2
    }
}
