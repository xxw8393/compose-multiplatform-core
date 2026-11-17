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
 * Provides a component interface that returns an instance of an event distributor, typically implemented by a root interface component.
 *
 * The class implementing this interface should be responsible for routing system return events to its[onBackPressedDispatcher]，
 * And ensure that the distributor handles return events correctly at all levels of the component tree.
 *
 * ### implementation requirements
 * - Most recently registered callbacks should be processed first
 * - Perform default fallback logic when there are no callback consumption events
 *
 * @see OnBackPressedDispatcher Return to the core implementation of the event distribution mechanism
 * @author gavinbaoliu
 * @since 2025/3/3
 */
interface OnBackPressedDispatcherOwner {

    /**
     * Dispenser for handling system return button events.
     */
    val onBackPressedDispatcher: OnBackPressedDispatcher
}

/**
 * A distribution controller that handles system return button events, coordinating priorities and consumption relationships among multiple callbacks.
 *
 * ### implementation requirements
 * - Callback execution sequence should be registration first callback
 * - When either callback returns`true`Event delivery should be terminated when
 *
 * @see OnBackPressedDispatcherOwner Provides the hosting interface for the dispatcher instance
 */
interface OnBackPressedDispatcher {

    /**
     * Trigger the return event distribution process.
     *
     * @return `true` indicate that that event has been consumed,`false` Indicates that the event is not consumed
     */
    @MainThread
    fun onBackPressed(): Boolean

    /**
     * Registers a callback that returns an event and returns a function to unregister.
     *
     * Examples:
     * ```
     * val cancel = dispatcher.addOnBackPressedCallback {
     *     if (shouldHandleBack) {
     *         // processing logic
     *         true
     *     } else {
     *         false
     *     }
     * }
     * // unenroll
     * cancel()
     * ```
     *
     * @param callback Callback triggered when the return event occurs, returns true to indicate that the event has been consumed
     * @return Function to unregister.
     */
    @MainThread
    fun addOnBackPressedCallback(callback: () -> Boolean): Cancel
}

internal class PlatformOnBackPressedDispatcher(
    messenger: MessengerOwner
) : OnBackPressedDispatcher, MessengerOwner by messenger {

    private val callbacks: MutableList<() -> Boolean> = ArrayList(INITIAL_CAPACITY)

    override fun onBackPressed(): Boolean {
        // toList() Creates an immutable snapshot of the callback list, preventing the original list from being modified by the callback function itself during iteration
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