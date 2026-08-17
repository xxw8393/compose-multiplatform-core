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

/** Pure status router kept separate so token, dedupe, and physical-keyboard policy are testable. */
internal class OhosImeVisibilityRouter(
    private val currentListenedToken: () -> Long,
    private val physicalKeyboardConnected: () -> Boolean,
    private val listenerProvider: () -> KeyboardVisibilityListener?,
) {
    private var lastProcessedHideToken: Long = -1

    fun onImeSessionSubscribed() {
        lastProcessedHideToken = -1
    }

    fun onImeSessionUnsubscribed(notifySessionEnd: Boolean) {
        lastProcessedHideToken = -1
        if (notifySessionEnd) {
            listenerProvider()?.keyboardImeSessionDidEnd()
        }
    }

    fun onSendKeyboardStatus(status: Int, token: Long) {
        if (token != currentListenedToken()) return
        when (status) {
            KEYBOARD_STATUS_HIDE -> {
                if (physicalKeyboardConnected()) {
                    // Panel-only HIDE must not stamp the semantic dedupe token. The same IME
                    // session may later emit a real HIDE after the physical keyboard is unplugged.
                    listenerProvider()?.keyboardSoftKeyboardPanelDidHide()
                } else {
                    if (token == lastProcessedHideToken) return
                    lastProcessedHideToken = token
                    listenerProvider()?.keyboardWillHideFromImeStatus()
                }
            }
            KEYBOARD_STATUS_SHOW -> {
                if (physicalKeyboardConnected()) {
                    listenerProvider()?.keyboardSoftKeyboardPanelDidShow()
                }
            }
        }
    }

    private companion object {
        const val KEYBOARD_STATUS_HIDE = 1
        const val KEYBOARD_STATUS_SHOW = 2
    }
}

/** Routes semantic inputMethod status separately from keyboardHeightChange geometry events. */
internal object OhosImeVisibilityCoordinator {
    private val listeners = OwnedCallbackRegistry<KeyboardVisibilityListener>()
    private val ensureListenerActions = OwnedCallbackRegistry<() -> Unit>()
    private val router =
        OhosImeVisibilityRouter(
            currentListenedToken = InputMethodManager::currentListenedToken,
            physicalKeyboardConnected = PhysicalKeyboardState::isConnected,
            listenerProvider = { listeners.current },
        )

    fun bindEnsureListenerInstalled(owner: Any, action: () -> Unit) {
        ensureListenerActions.bind(owner, action)
    }

    fun clearEnsureListenerInstalled(owner: Any) {
        ensureListenerActions.unbind(owner)
    }

    fun install(newListener: KeyboardVisibilityListener) {
        listeners.bind(newListener, newListener)
    }

    fun uninstall(oldListener: KeyboardVisibilityListener) {
        listeners.unbind(oldListener)
    }

    fun onImeSessionSubscribed(token: Long) {
        ensureListenerReady()
        log(TAG, "IME session subscribed token=$token")
        router.onImeSessionSubscribed()
    }

    fun onImeSessionUnsubscribed(token: Long, notifySessionEnd: Boolean) {
        log(TAG, "IME session unsubscribed token=$token notifySessionEnd=$notifySessionEnd")
        router.onImeSessionUnsubscribed(notifySessionEnd)
    }

    fun onSendKeyboardStatus(status: Int, token: Long) {
        ensureListenerReady()
        router.onSendKeyboardStatus(status, token)
    }

    private fun ensureListenerReady() {
        if (listeners.current == null) ensureListenerActions.current?.invoke()
    }

    private const val TAG = "ohos_ime_status"
}
