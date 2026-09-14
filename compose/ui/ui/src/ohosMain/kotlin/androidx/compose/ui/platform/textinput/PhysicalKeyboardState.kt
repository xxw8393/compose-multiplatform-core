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

import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Runnable

/**
 * Global physical keyboard presence, synced from ArkTS [inputDevice] via Messenger.
 *
 * Used for:
 * - IME **focus policy** ([sendKeyboardStatus] HIDE clear-focus vs panel-only)
 * - Unfocused hotplug: end stale IME session on any [inputDevice] change
 *
 * Does not force hide/show soft keyboard on alphabetic-keyboard connect/disconnect.
 */
internal object PhysicalKeyboardState {
    private const val TAG = "PhysicalKeyboardState"

    @Volatile
    private var connected: Boolean = false

    /** Injected by [androidx.compose.ui.scene.ComposeSceneMediator]; null = treat as unfocused. */
    private val textInputFocusedChecks = OwnedCallbackRegistry<() -> Boolean>()

    private val endIdleDebounce = DelayExecutor(120.milliseconds)
    private var endIdleScheduled: Boolean = false

    fun isConnected(): Boolean = connected

    fun bindTextInputFocusedCheck(owner: Any, check: () -> Boolean) {
        textInputFocusedChecks.bind(owner, check)
    }

    fun unbindTextInputFocusedCheck(owner: Any) {
        textInputFocusedChecks.unbind(owner)
    }

    fun setConnected(value: Boolean) {
        if (connected == value) return
        connected = value
        log(TAG, "physicalKeyboard connected=$value")
    }

    /**
     * Called on every ArkTS [inputDevice] `change` (keyboard, mouse, …).
     * Ends a leftover IME attach when Compose has no text-input focus.
     */
    fun onInputDeviceChanged() {
        if (endIdleScheduled) {
            return
        }
        endIdleScheduled = true
        endIdleDebounce.execute(Runnable {
            endIdleScheduled = false
            maybeEndIdleImeSession()
        })
    }

    private fun maybeEndIdleImeSession() {
        if (isTextInputFocused()) {
            return
        }
        InputMethodManager.endIdleImeSession("input_device_change")
    }

    private fun isTextInputFocused(): Boolean =
        runCatching { textInputFocusedChecks.current?.invoke() == true }.getOrDefault(false)
}
