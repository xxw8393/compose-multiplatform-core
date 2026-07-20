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

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)
package androidx.compose.ui.platform.textinput

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.InteropContentWrappingDelegate
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal interface KeyboardVisibilityListener {
    fun keyboardWillShow(keyboardHeight: Float)
    fun keyboardWillHide()
}

internal class KeyboardVisibilityListenerImpl(
    private val density: () -> Density,
    private val keyboardOverlapHeightState: MutableState<Dp>,
    private val keyboardAvoidFocusOffsetState: MutableState<Dp>,
    private val sceneMediatorProvider: () -> ComposeSceneMediator,
    private val focusManagerProvider: () -> ComposeSceneFocusManager,
    private val interopWrapping: InteropContentWrappingDelegate,
    // Scope used to drive the keyboard inset animation. Must carry a Compose frame
    // clock; see ComposeSceneMediator's coroutineContext.
    private val coroutineScope: CoroutineScope,
) : KeyboardVisibilityListener {

    // The in-flight keyboard inset animation; cancelled before a new one starts.
    private var keyboardOverlapAnimJob: Job? = null

    // Pending "keyboard hidden -> invalidate external session + clear focus" job. When switching
    // between a secure and a normal keyboard, HarmonyOS emits HIDE then SHOW with a device-dependent
    // gap (measured ~100ms on Mate 60 Pro, ~200ms on Nova) that exceeds the 50ms
    // KeyboardStatusThrottle coalescing window, so the HIDE leaks through as a standalone event.
    // We defer the focus-clearing: if a keyboardWillShow arrives within the window (the keyboard was
    // not really closed, only its type switched), the job is cancelled so focus is kept. A genuine
    // external close (back key / IME dismiss) is not followed by a SHOW, so the job runs and clears
    // focus, which lets the next tap on the field re-summon the keyboard (re-summon relies on the
    // tap becoming a fresh focus-gain -> a full startInput restart; a show-only re-tap does not
    // re-open the IME on OHOS). Only this single action is deferred; keyboard show / inset stay
    // immediate.
    private var pendingHideJob: Job? = null

    override fun keyboardWillShow(keyboardHeight: Float) {
        log(TAG, "keyboardWillShow - keyboardHeight: $keyboardHeight")

        // The keyboard (re)appeared: cancel any pending hide handling, since the previous HIDE was
        // only a transient keyboard-type switch and must not clear focus.
        pendingHideJob?.cancel()
        pendingHideJob = null

        // Animate the inset towards the target instead of snapping to the final value in one step,
        // following the keyboard's slide-up so the avoidance height tracks the keyboard and no gap
        // exposing the background appears while it is still moving.
        animateKeyboardOverlapHeightTo(keyboardHeight)
        val mediator = sceneMediatorProvider()
        val focusedRect = focusManagerProvider().getFocusRect(afterLayout = true)

        if (focusedRect != null) {
            keyboardAvoidFocusOffsetState.value = with(density()) {
                calcFocusedLiftingY(mediator, focusedRect, keyboardHeight).toDp()
            }
        }
    }

    override fun keyboardWillHide() {
        log(TAG, "keyboardWillHide")

        // Drive the inset back (H -> 0). On fusion this animates in sync with the keyboard
        // sliding down, avoiding the same transient background exposure in reverse; on
        // self-render it snaps to 0 as before.
        animateKeyboardOverlapHeightTo(0f)
        keyboardAvoidFocusOffsetState.value = 0.dp

        // Defer the focus-clearing / session invalidation; a later keyboardWillShow cancels it
        // (see the pendingHideJob doc above).
        pendingHideJob?.cancel()
        pendingHideJob = coroutineScope.launch {
            delay(KEYBOARD_HIDE_FOCUS_CLEAR_DELAY_MS)
            interopWrapping.onKeyboardHide(focusManagerProvider())
            pendingHideJob = null
        }
    }

    /**
     * Drives [keyboardOverlapHeightState] from its current value to [targetHeightPx] (in px).
     *
     * On fusion / unified rendering (see [InteropContentWrappingDelegate.shouldAnimateKeyboardInset])
     * it animates over [KEYBOARD_ANIM_DURATION_MS], advancing along with the keyboard's
     * slide-up/slide-down so each frame's avoidance height stays close to the keyboard's
     * current height and no gap exposing the background appears.
     *
     * On self-render (skia) it falls back to the original behavior: snap to the final value
     * in a single step, leaving that render mode unaffected.
     */
    private fun animateKeyboardOverlapHeightTo(targetHeightPx: Float) {
        keyboardOverlapAnimJob?.cancel()
        if (!interopWrapping.shouldAnimateKeyboardInset()) {
            // Self-render path: one-step update, identical to the pre-animation behavior.
            keyboardOverlapHeightState.value = with(density()) { targetHeightPx.toDp() }
            return
        }
        val startPx = with(density()) { keyboardOverlapHeightState.value.toPx() }
        val durationNs = KEYBOARD_ANIM_DURATION_MS * 1_000_000L
        keyboardOverlapAnimJob = coroutineScope.launch {
            var startNs = -1L
            var running = true
            while (running && isActive) {
                withFrameNanos { now ->
                    if (startNs < 0L) startNs = now
                    val fraction = ((now - startNs).toFloat() / durationNs).coerceIn(0f, 1f)
                    // smoothstep easing (ease-in-out); replace with the system keyboard
                    // animation curve here if it becomes available.
                    val eased = fraction * fraction * (3f - 2f * fraction)
                    val px = startPx + (targetHeightPx - startPx) * eased
                    keyboardOverlapHeightState.value = with(density()) { px.toDp() }
                    if (fraction >= 1f) running = false
                }
            }
        }
    }

    private fun calcFocusedLiftingY(
        composeSceneMediator: ComposeSceneMediator,
        focusedRect: Rect,
        keyboardHeight: Float
    ): Int {
        val viewHeight = composeSceneMediator.getViewHeight()
        val bottomBarHeight = 0
        val hiddenPartOfFocusedElement: Float = keyboardHeight - bottomBarHeight - viewHeight + focusedRect.bottom
        return if (hiddenPartOfFocusedElement > 0) {
            // If focused element is partially hidden by the keyboard, we need to lift it upper
            val focusedTopY = focusedRect.top
            val isFocusedElementRemainsVisible = hiddenPartOfFocusedElement < focusedTopY
            if (isFocusedElementRemainsVisible) {
                // We need to lift focused element to be fully visible
                hiddenPartOfFocusedElement.toInt()
            } else {
                // In this case focused element height is bigger than remain part of the screen after showing the keyboard.
                // Top edge of focused element should be visible. Same logic on Android.
                maxOf(focusedTopY, 0f).toInt()
            }
        } else {
            // Focused element is not hidden by the keyboard.
            0
        }
    }

    companion object {
        const val TAG = "KeyboardVisibilityListener"

        // Keyboard inset animation duration (ms), close to the system soft-keyboard
        // slide-up/slide-down duration.
        private const val KEYBOARD_ANIM_DURATION_MS = 250

        // Delay window for "keyboard hidden -> clear focus". Must exceed the system HIDE->SHOW gap
        // emitted when switching keyboard type (measured ~100ms on Mate 60 Pro, ~200ms on Nova);
        // 300ms leaves headroom. Only the focus-clear is delayed, never the keyboard show / inset;
        // if the window is too short and the SHOW arrives after it, behavior degrades to the prior
        // "switch loses focus" — never worse than before.
        private const val KEYBOARD_HIDE_FOCUS_CLEAR_DELAY_MS = 300L
    }
}
