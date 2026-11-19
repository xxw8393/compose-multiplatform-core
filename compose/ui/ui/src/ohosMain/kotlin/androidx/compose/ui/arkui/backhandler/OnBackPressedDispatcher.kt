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

package androidx.compose.ui.arkui.backhandler

import androidx.annotation.MainThread
import androidx.compose.ui.arkui.messenger.MessengerOwner
import androidx.compose.ui.arkui.messenger.send
import androidx.compose.ui.util.fastForEachReversed


typealias Cancel = () -> Unit

/**
 * Provides the back-event dispatcher. The root UI component usually implements this.
 *
 * The implementor routes system back events to [onBackPressedDispatcher] and makes sure
 * the dispatcher handles back events at every level of the component tree.
 *
 * ### Implementation requirements
 * - Prefer the most recently registered callback
 * - Run the default fallback when no callback consumes the event
 *
 * @see OnBackPressedDispatcher Core of back-event dispatch
 * @author gavinbaoliu
 * @since 2025/3/3
 */
interface OnBackPressedDispatcherOwner {

    /**
     * Dispatcher for system back-button events.
     */
    val onBackPressedDispatcher: OnBackPressedDispatcher
}

/**
 * Coordinates priority and consumption when several callbacks handle a system back press.
 *
 * ### Implementation requirements
 * - Callbacks run last-registered, first-called
 * - Stop delivery when any callback returns `true`
 *
 * @see OnBackPressedDispatcherOwner Host that provides the dispatcher
 */
interface OnBackPressedDispatcher {

    /**
     * Dispatches the back event.
     *
     * @return `true` when the event was consumed, `false` when it was not
     */
    @MainThread
    fun onBackPressed(): Boolean

    /**
     * Registers a back callback and returns a function that removes it.
     *
     * Example:
     * ```
     * val cancel = dispatcher.addOnBackPressedCallback {
     *     if (shouldHandleBack) {
     *         // Handle the event
     *         true
     *     } else {
     *         false
     *     }
     * }
     * // Unregister
     * cancel()
     * ```
     *
     * @param callback Called for a back event. Return true when the event was consumed.
     * @return Function that unregisters the callback.
     */
    @MainThread
    fun addOnBackPressedCallback(callback: () -> Boolean): Cancel
}

internal class PlatformOnBackPressedDispatcher(
    messenger: MessengerOwner
) : OnBackPressedDispatcher, MessengerOwner by messenger {

    private val callbacks: MutableList<() -> Boolean> = ArrayList(INITIAL_CAPACITY)

    override fun onBackPressed(): Boolean {
        // toList() snapshots the callbacks so a callback cannot change the list during iteration
        callbacks.toList().fastForEachReversed { callback ->
            if (callback()) return true
        }
        return onBackPressedFallback()
    }

    override fun addOnBackPressedCallback(callback: () -> Boolean): Cancel {
        callbacks.add(callback)
        return { callbacks.remove(callback) }
    }

    private inline fun onBackPressedFallback(): Boolean =
        messenger.send(SEND_ON_BACK_PRESSED) == "true"

    companion object {
        private const val INITIAL_CAPACITY = 2
        private const val SEND_ON_BACK_PRESSED = "compose.ui.BackHandler:onBackPressed"
    }
}