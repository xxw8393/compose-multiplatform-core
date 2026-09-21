/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.navigationevent.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.backhandler.PlatformBackHandlerDispatcherProviderRegistry
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventInput

@Composable
internal actual fun PlatformNavigationEventInput(dispatcher: NavigationEventDispatcher) {
    val input = remember { PlatformBackNavigationEventInput() }

    DisposableEffect(dispatcher) {
        dispatcher.addInput(input)
        val cancel =
            PlatformBackHandlerDispatcherProviderRegistry.getProvider()
                ?.addOnBackPressedCallback { input.onBackPressed() }

        onDispose {
            cancel?.invoke()
            runCatching { dispatcher.removeInput(input) }
        }
    }
}

private class PlatformBackNavigationEventInput : NavigationEventInput() {
    private var hasEnabledHandlers = false

    override fun onHasEnabledHandlersChanged(hasEnabledHandlers: Boolean) {
        this.hasEnabledHandlers = hasEnabledHandlers
    }

    fun onBackPressed(): Boolean {
        if (!hasEnabledHandlers) {
            return false
        }

        dispatchOnBackCompleted()
        return true
    }
}
