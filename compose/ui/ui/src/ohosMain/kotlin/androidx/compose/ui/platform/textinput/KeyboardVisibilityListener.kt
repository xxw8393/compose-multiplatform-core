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
import androidx.compose.ui.scene.hasFocusedNonTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal interface KeyboardVisibilityListener {
    fun keyboardWillShow(keyboardHeight: Float)

    /** A real IME dismissal reported by inputMethod.sendKeyboardStatus(HIDE). */
    fun keyboardWillHideFromImeStatus()

    /** Soft panel hidden while a physical keyboard keeps the input session active. */
    fun keyboardSoftKeyboardPanelDidHide()

    /** Soft panel shown while a physical keyboard keeps the input session active. */
    fun keyboardSoftKeyboardPanelDidShow()

    /** The IME attach/listener session has ended. */
    fun keyboardImeSessionDidEnd()

    /** Reset only keyboard geometry; never infer focus loss from height=0. */
    fun keyboardInsetWillAnimateToZero()

    fun dispose()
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
    private val focusedRectProvider: () -> Rect? = {
        focusManagerProvider().getFocusRect(afterLayout = true)
    },
    private val hasFocusedNonTextInputProvider: () -> Boolean = {
        focusManagerProvider()
            .hasFocusedNonTextInput(sceneMediatorProvider().currentSemanticsOwner())
    },
) : KeyboardVisibilityListener {

    // Keep every asynchronous keyboard task under a listener-owned job. The caller's scope can
    // outlive the Compose scene, so using it directly would allow delayed work to touch a disposed
    // RootNodeOwner.
    private val lifecycleJob = Job(coroutineScope.coroutineContext[Job])
    private val lifecycleScope = CoroutineScope(coroutineScope.coroutineContext + lifecycleJob)
    private var isDisposed = false

    // The in-flight keyboard inset animation; cancelled before a new one starts.
    private var keyboardOverlapAnimJob: Job? = null

    override fun keyboardWillShow(keyboardHeight: Float) {
        if (isDisposed) return
        log(TAG, "keyboardWillShow - keyboardHeight: $keyboardHeight")

        // Animate the inset towards the target instead of snapping to the final value in one step,
        // following the keyboard's slide-up so the avoidance height tracks the keyboard and no gap
        // exposing the background appears while it is still moving.
        animateKeyboardOverlapHeightTo(keyboardHeight)
        val focusedRect = focusedRectProvider()

        if (focusedRect != null) {
            val mediator = sceneMediatorProvider()
            keyboardAvoidFocusOffsetState.value =
                with(density()) {
                    calcFocusedLiftingY(mediator, focusedRect, keyboardHeight).toDp()
                }
            val viewHeight = mediator.getViewHeight()
            val offScreen =
                focusedRect.bottom <= 0f || focusedRect.top >= viewHeight || focusedRect.top < 0f
            if (offScreen) {
                OhosImeGeometryReconciler.onDisplayGeometryChanged("keyboardWillShow.offScreen")
            }
        }
    }

    override fun keyboardWillHideFromImeStatus() {
        if (isDisposed) return
        log(TAG, "keyboardWillHideFromImeStatus")
        clearFocusOnImeHide()
    }

    override fun keyboardSoftKeyboardPanelDidHide() {
        if (isDisposed) return
        resetKeyboardInset()
    }

    override fun keyboardSoftKeyboardPanelDidShow() = Unit

    override fun keyboardImeSessionDidEnd() {
        if (isDisposed) return
        log(TAG, "keyboardImeSessionDidEnd")
        clearFocusOnImeHide()
    }

    override fun keyboardInsetWillAnimateToZero() {
        if (isDisposed) return
        resetKeyboardInset()
    }

    private fun clearFocusOnImeHide() {
        val focusManager = focusManagerProvider()
        resetKeyboardInset()

        // A stale IME HIDE can arrive after focus moved from a TextField to a Button. Preserve
        // that new non-text focus while still invalidating the no-longer-valid external session.
        if (hasFocusedNonTextInputProvider()) {
            InputMethodManager.invalidateExternalSession()
            return
        }
        interopWrapping.onKeyboardHide(focusManager)
    }

    private fun resetKeyboardInset() {
        // Drive the inset back (H -> 0). This is geometry-only and intentionally does not clear
        // focus: secure/normal keyboard switches also emit transient height=0.
        animateKeyboardOverlapHeightTo(0f)
        keyboardAvoidFocusOffsetState.value = 0.dp
    }

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true

        keyboardOverlapAnimJob?.cancel()
        keyboardOverlapAnimJob = null
        lifecycleJob.cancel()
    }

    /**
     * Drives [keyboardOverlapHeightState] from its current value to [targetHeightPx] (in px).
     *
     * On fusion / unified rendering (see
     * [InteropContentWrappingDelegate.shouldAnimateKeyboardInset]) it animates over
     * [KEYBOARD_ANIM_DURATION_MS], advancing along with the keyboard's slide-up/slide-down so each
     * frame's avoidance height stays close to the keyboard's current height and no gap exposing the
     * background appears.
     *
     * On self-render (skia) it falls back to the original behavior: snap to the final value in a
     * single step, leaving that render mode unaffected.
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
        keyboardOverlapAnimJob =
            lifecycleScope.launch {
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
        keyboardHeight: Float,
    ): Int {
        val viewHeight = composeSceneMediator.getViewHeight()
        val bottomBarHeight = 0
        val hiddenPartOfFocusedElement: Float =
            keyboardHeight - bottomBarHeight - viewHeight + focusedRect.bottom
        return if (hiddenPartOfFocusedElement > 0) {
            // If focused element is partially hidden by the keyboard, we need to lift it upper
            val focusedTopY = focusedRect.top
            val isFocusedElementRemainsVisible = hiddenPartOfFocusedElement < focusedTopY
            if (isFocusedElementRemainsVisible) {
                // We need to lift focused element to be fully visible
                hiddenPartOfFocusedElement.toInt()
            } else {
                // In this case focused element height is bigger than remain part of the screen
                // after showing the keyboard.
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
    }
}
