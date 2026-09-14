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

/**
 * Reconciles soft-keyboard + focused-field visibility after display geometry changes
 * (rotation, fold display mode, window foreground).
 *
 * System often dismisses or resizes the IME while Compose keeps text focus; [ContentInViewNode]
 * also ignores viewport growth (landscape → portrait). After a short settle we:
 * 1. re-attach the soft keyboard if a session is still active
 * 2. request [androidx.compose.ui.relocation.bringIntoView] on the active focus target
 */
internal object OhosImeGeometryReconciler {
    private const val TAG = "OhosImeGeometryReconciler"

    private val settleExecutor = DelayExecutor(120.milliseconds)
    private var generation: Int = 0

    /** Injected by [androidx.compose.ui.scene.ComposeSceneMediator]; runs on Compose frame clock. */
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
        val gen = ++generation
        settleExecutor.execute(Runnable {
            if (gen != generation) return@Runnable
            reconcileNow(reason)
        })
    }

    private fun reconcileNow(reason: String) {
        if (!InputMethodManager.hasActiveSession()) return
        log(TAG, "reconcile reason=$reason")
        InputMethodManager.showCurrentKeyboard()
        bringFocusedIntoViewActions.current?.invoke()
    }
}
