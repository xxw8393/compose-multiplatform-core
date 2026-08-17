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

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Runnable

/** Reconciles a focused text field after rotation, fold, or foreground geometry changes. */
internal object OhosImeGeometryReconciler {
    private val settleExecutor = DelayExecutor(120.milliseconds)
    private var generation = 0
    private val bringFocusedIntoViewActions = OwnedCallbackRegistry<() -> Unit>()

    fun bindBringFocusedIntoView(owner: Any, action: () -> Unit) {
        bringFocusedIntoViewActions.bind(owner, action)
        generation++
    }

    fun unbindBringFocusedIntoView(owner: Any) {
        bringFocusedIntoViewActions.unbind(owner)
        // Invalidate every callback queued by the disposed scene.
        generation++
    }

    fun onDisplayGeometryChanged(reason: String) {
        if (bringFocusedIntoViewActions.current == null) return
        val expectedGeneration = ++generation
        settleExecutor.execute(
            Runnable {
                if (expectedGeneration != generation) return@Runnable
                if (!InputMethodManager.hasActiveSession()) return@Runnable
                log(TAG, "reconcile reason=$reason")
                InputMethodManager.showCurrentKeyboard()
                bringFocusedIntoViewActions.current?.invoke()
            }
        )
    }

    private const val TAG = "OhosImeGeometryReconciler"
}
