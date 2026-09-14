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

/** Status routing kept separate so token, dedupe, and physical-keyboard policy are testable. */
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
        if (token != currentListenedToken()) {
            return
        }
        when (status) {
            KEYBOARD_STATUS_HIDE -> {
                if (physicalKeyboardConnected()) {
                    // Panel-only: must NOT stamp lastProcessedHideToken. A physical-era
                    // hide would otherwise block the later semantic HIDE after unplug
                    // (same IME token kept while text stays focused).
                    log(TAG, "sendKeyboardStatus HIDE -> panel only token=$token")
                    listenerProvider()?.keyboardSoftKeyboardPanelDidHide()
                } else {
                    if (token == lastProcessedHideToken) {
                        return
                    }
                    lastProcessedHideToken = token
                    log(TAG, "sendKeyboardStatus HIDE -> semantic hide token=$token")
                    listenerProvider()?.keyboardWillHideFromImeStatus()
                }
            }
            KEYBOARD_STATUS_SHOW -> {
                if (physicalKeyboardConnected()) {
                    listenerProvider()?.keyboardSoftKeyboardPanelDidShow()
                }
                // No physical keyboard: SHOW ignored (height>0 drives show inset).
            }
            else -> {
                // Other statuses are not used for visibility.
            }
        }
    }

    private companion object {
        const val TAG = "ohos_ime_status"

        /** inputMethod.KeyboardStatus.HIDE */
        const val KEYBOARD_STATUS_HIDE = 1

        /** inputMethod.KeyboardStatus.SHOW */
        const val KEYBOARD_STATUS_SHOW = 2
    }
}

/**
 * Routes OHOS IME visibility signals to [KeyboardVisibilityListener].
 *
 * Focus policy is split by [PhysicalKeyboardState]:
 * - **No physical keyboard**: [sendKeyboardStatus] HIDE clears focus (phone legacy).
 * - **Physical keyboard connected**: HIDE/SHOW are panel-only; keep focus (toolbar / soft toggle).
 * - **detach** ([onImeSessionUnsubscribed] with session end): always may clear focus.
 *
 * [OhosImeVisibilityRouter] dedupes only semantic (non-physical) HIDEs. Panel-only HIDEs must
 * not stamp the dedupe token, or a later clear-focus HIDE after physical unplug (same listened token) is dropped.
 *
 * [keyboardHeightChange] height=0 while listened is ignored in [ComposeSceneMediator.keyboardWillHide]
 * (PATH_A) for both modes.
 */
internal object OhosImeVisibilityCoordinator {
    private const val TAG = "ohos_ime_status"

    private val listeners = OwnedCallbackRegistry<KeyboardVisibilityListener>()
    private val ensureListenerActions = OwnedCallbackRegistry<() -> Unit>()
    private val router = OhosImeVisibilityRouter(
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

    private fun ensureListenerReady() {
        if (listeners.current != null) return
        ensureListenerActions.current?.invoke()
    }

    fun install(listener: KeyboardVisibilityListener) {
        listeners.bind(listener, listener)
    }

    fun uninstall(listener: KeyboardVisibilityListener) {
        listeners.unbind(listener)
    }

    fun onImeSessionSubscribed(token: Long) {
        ensureListenerReady()
        router.onImeSessionSubscribed()
    }

    fun onImeSessionUnsubscribed(token: Long, notifySessionEnd: Boolean) {
        if (notifySessionEnd) {
            log(TAG, "IME session end token=$token")
        }
        router.onImeSessionUnsubscribed(notifySessionEnd)
    }

    fun onSendKeyboardStatus(status: Int, token: Long) {
        ensureListenerReady()
        router.onSendKeyboardStatus(status, token)
    }
}
