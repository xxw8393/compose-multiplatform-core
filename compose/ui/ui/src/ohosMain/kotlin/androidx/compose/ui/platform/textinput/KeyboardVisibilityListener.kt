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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.InteropContentWrappingDelegate
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.scene.hasFocusedNonTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal interface KeyboardVisibilityListener {
    fun keyboardWillShow(keyboardHeight: Float)

    /**
     * No physical keyboard: [sendKeyboardStatus] HIDE → clear text focus (phone legacy).
     */
    fun keyboardWillHideFromImeStatus()

    /**
     * Physical keyboard: [sendKeyboardStatus] HIDE while IME still attached (≈ hideTextInput).
     * Panel hidden only; session and focus stay active.
     */
    fun keyboardSoftKeyboardPanelDidHide()

    /** Physical keyboard: [sendKeyboardStatus] SHOW while IME still attached. */
    fun keyboardSoftKeyboardPanelDidShow()

    /** IME detached ([detach] / unregisterListeners with session end). May clear focus. */
    fun keyboardImeSessionDidEnd()

    /** Reset keyboard inset only (no focus clear), e.g. keyboardHeightChange height=0. */
    fun keyboardInsetWillAnimateToZero()

    fun dispose()
}

internal class KeyboardVisibilityListenerImpl(
    private val density: () -> Density,
    private val keyboardAvoidFocusOffsetState: MutableState<Dp>,
    private val sceneMediatorProvider: () -> ComposeSceneMediator,
    private val focusManagerProvider: () -> ComposeSceneFocusManager,
    private val interopWrapping: InteropContentWrappingDelegate,
    private val focusedRectProvider: () -> Rect? = {
        focusManagerProvider().getFocusRect(afterLayout = true)
    },
    private val hasFocusedNonTextInputProvider: () -> Boolean = {
        focusManagerProvider().hasFocusedNonTextInput(sceneMediatorProvider().currentSemanticsOwner())
    },
) : KeyboardVisibilityListener {

    private var isDisposed = false

    override fun keyboardWillShow(keyboardHeight: Float) {
        if (isDisposed) return
        log(TAG, "keyboardWillShow - keyboardHeight: $keyboardHeight")

        val focusedRect = focusedRectProvider()
        if (focusedRect != null) {
            val mediator = sceneMediatorProvider()
            val viewHeight = mediator.getViewHeight()
            keyboardAvoidFocusOffsetState.value = with(density()) {
                calcFocusedLiftingY(mediator, focusedRect, keyboardHeight).toDp()
            }
            // Pathological off-screen after rotation/fold — re-enter geometry reconcile.
            val offScreen = focusedRect.bottom <= 0f ||
                focusedRect.top >= viewHeight ||
                focusedRect.top < 0f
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
        // height=0 is ignored while IME is still listened; reset avoidance here.
        resetKeyboardInset()
    }

    override fun keyboardSoftKeyboardPanelDidShow() {
    }

    override fun keyboardImeSessionDidEnd() {
        if (isDisposed) return
        log(TAG, "keyboardImeSessionDidEnd")
        clearFocusOnImeHide()
    }

    private fun clearFocusOnImeHide() {
        val focusManager = focusManagerProvider()
        resetKeyboardInset()
        if (hasFocusedNonTextInputProvider()) {
            InputMethodManager.invalidateExternalSession()
            return
        }
        interopWrapping.onKeyboardHide(focusManager)
    }

    override fun keyboardInsetWillAnimateToZero() {
        if (isDisposed) return
        resetKeyboardInset()
    }

    private fun resetKeyboardInset() {
        keyboardAvoidFocusOffsetState.value = 0.dp
    }

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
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
    }
}
