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

package androidx.compose.ui.platform.textinput

import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsFunction
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.jsFunction
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.window.clearNapiException
import androidx.compose.ui.text.input.TextFieldValue
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Runnable

internal object InputMethodManager {

    private const val TAG = "InputMethodManager"
    private const val EVENT_INSERT_TEXT = "insertText"
    private const val EVENT_DELETE_LEFT = "deleteLeft"
    private const val EVENT_SEND_FUNCTION_KEY = "sendFunctionKey"
    private const val EVENT_SEND_KEYBOARD_STATUS = "sendKeyboardStatus"
    private const val EVENT_GET_LEFT_TEXT = "getLeftTextOfCursor"

    /**
     * Session token to guard against out-of-order async callbacks when switching focus quickly.
     * If a previous session finishes detaching after a new session is attached, we must ignore it.
     */
    private var nextToken: Long = 1
    private var activeToken: Long = 0
    private var listenedToken: Long = 0
    private var activeTextConfig: OhosTextConfig? = null
    private var inputConnection: InputConnection? = null
    private var pendingHideToken: Long = 0
    private val hideExecutor = DelayExecutor(80.milliseconds)
    private var hideFrameCallback: Runnable? = null

    private var onInsertTextCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onDeleteLeftCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onSendFunctionKeyCallback: JsFunction<InputMethodManager, Boolean?>? = null
    private var onSendKeyboardStatusCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onGetLeftTextCallback: JsFunction<InputMethodManager, String>? = null
    private var currentEditorValue: TextFieldValue = TextFieldValue()

    /**
     * @return token representing this show request; pass it to [hideSoftKeyboard] to avoid
     *         detaching a newer session.
     */
    fun showSoftKeyboard(textConfig: OhosTextConfig?, inputConnection: InputConnection): Long {
        val token = nextToken++
        val previousToken = activeToken
        activeToken = token
        activeTextConfig = textConfig
        currentEditorValue = textConfig?.value ?: TextFieldValue()

        log(TAG, "showSoftKeyboard token=$token previousToken=$previousToken")

        // controller.attach()
        val controller = getController()
        val attachFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("attach"))
        val jsTextConfig = runCatching { textConfig?.asJSValue() }.getOrNull()

        // Create callback bound to this token to prevent stale attach callbacks from registering
        // listeners for an old session.
        val attachCallback = jsFunction(this) { error: JsObject? ->
            if (token != activeToken) {
                return@jsFunction
            }
            if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                log(TAG, "Failed to show softKeyboard: ${JsEnv.stringify(error.jsValue)}")
                return@jsFunction
            }
            registerListeners(token)
        }

        // Always request soft-keyboard panel; physical keyboard presence only affects focus policy.
        JsEnv.callFunction(
            controller, attachFunc, JsEnv.getBoolean(true),
            jsTextConfig, attachCallback.jsValue
        )

        InputMethodManager.inputConnection = inputConnection
        return token
    }

    fun showCurrentKeyboard(): Long? {
        val activeInputConnection = inputConnection ?: run {
            log(TAG, "showCurrentKeyboard skipped (no connection)")
            return null
        }
        log(TAG, "showCurrentKeyboard activeToken=$activeToken")
        return showSoftKeyboard(activeTextConfig, activeInputConnection)
    }

    /**
     * Fold / rotation / display-mode change may dismiss or reshape the soft panel while Compose
     * still holds focus. Delegates to [OhosImeGeometryReconciler] (reshow + bringIntoView).
     */
    fun reshowIfSessionActiveAfterDisplayChange() {
        OhosImeGeometryReconciler.onDisplayGeometryChanged("foldDisplayMode")
    }

    fun hideSoftKeyboard() {
        // Invalidate current token so any pending attach callbacks are ignored.
        val token = activeToken
        log(TAG, "hideSoftKeyboard current token=$token")
        hideSoftKeyboard(token)
    }

    fun hideSoftKeyboard(token: Long) {
        // Debounce: when switching focus quickly, stop->hide can race with the next start->show.
        // If we detach immediately, the new session may end up in "not editable / textListener nullptr".
        pendingHideToken = token
        log(
            TAG,
            "hideSoftKeyboard requested token=$token activeToken=$activeToken " +
                "callbackPending=${hideFrameCallback != null}",
        )

        if (hideFrameCallback == null) {
            hideFrameCallback = Runnable {
                hideFrameCallback = null
                performHideIfStillActive()
            }.also(hideExecutor::execute)
        }
    }

    fun hasActiveSession(): Boolean = inputConnection != null

    fun updateEditorSnapshot(value: TextFieldValue) {
        currentEditorValue = value
        activeTextConfig?.value = value
    }

    /**
     * Notifies the OHOS IME of text/selection changes so delete, replace, and prediction work correctly.
     */
    fun notifySelectionChange(value: TextFieldValue) {
        if (activeToken == 0L || listenedToken != activeToken) return
        val controller = getController() ?: return
        val changeSelection = JsEnv.getProperty(controller, JsEnv.createStringUtf8("changeSelection"))
            ?: return
        val selectionStart = minOf(value.selection.start, value.selection.end).coerceAtLeast(0)
        val selectionEnd = maxOf(value.selection.start, value.selection.end).coerceAtLeast(0)
        JsEnv.callFunction(
            controller,
            changeSelection,
            JsEnv.createStringUtf8(value.text),
            JsEnv.createInt32(selectionStart),
            JsEnv.createInt32(selectionEnd),
        )
    }

    private fun textLeftOfCursor(length: Int): String {
        val text = currentEditorValue.text
        val cursor = minOf(currentEditorValue.selection.start, currentEditorValue.selection.end)
            .coerceIn(0, text.length)
        val start = (cursor - length.coerceAtLeast(0)).coerceAtLeast(0)
        return text.substring(start, cursor)
    }

    internal fun currentListenedToken(): Long = listenedToken

    /**
     * Called when the system hides the keyboard externally — e.g. the user pressed the
     * back key or dismissed the IME panel — outside of our own [hideSoftKeyboard] path.
     *
     * In that case our session state (activeToken / inputConnection / pendingHide) still
     * points at an already-dead session. If we don't reset it:
     *   - any subsequent [hideSoftKeyboard] that slips through (e.g. the blur path fired
     *     by Compose after we clearFocus) would call `controller.detach()` on the shared
     *     singleton controller, which at that point may be bound to a different editor
     *     (a freshly attached ArkUI CAPI TextInput) and detach the new session;
     *   - show path assumes we're starting fresh, so stale token bookkeeping can let
     *     an older `attach` callback leak past the `token != activeToken` guard.
     *
     * We intentionally do NOT call `controller.detach()` here — the system has already
     * torn the keyboard down.
     */
    fun invalidateExternalSession() {
        if (activeToken == 0L && inputConnection == null && pendingHideToken == 0L) {
            return
        }
        log(TAG, "invalidateExternalSession")
        activeToken = 0
        pendingHideToken = 0
        inputConnection = null
    }

    /**
     * Tear down a leftover IME attach after Compose already lost text-input focus.
     *
     * Used on [inputDevice] hotplug when unfocused: system may still hold a client and
     * re-show the soft keyboard; end the idle session here.
     */
    fun endIdleImeSession(reason: String) {
        val listened = listenedToken
        if (listened == 0L && activeToken == 0L && inputConnection == null) {
            return
        }
        log(
            TAG,
            "endIdleImeSession reason=$reason listenedToken=$listened activeToken=$activeToken",
        )
        pendingHideToken = 0
        hideFrameCallback = null
        activeToken = 0
        inputConnection = null
        activeTextConfig = null

        if (listened != 0L) {
            unregisterListeners(listened, notifySessionEnd = true)
        }

        runCatching {
            val controller = getController()
            val hideFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("hideSoftKeyboard"))
            val detachFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("detach"))
            val hideCallback = jsFunction(this) { error: JsObject? ->
                if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                    log(TAG, "endIdleImeSession hideSoftKeyboard: ${JsEnv.stringify(error.jsValue)}")
                }
            }
            val detachCallback = jsFunction(this) { error: JsObject? ->
                if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                    log(TAG, "endIdleImeSession detach: ${JsEnv.stringify(error.jsValue)}")
                }
            }
            JsEnv.callFunction(controller, hideFunc, hideCallback.jsValue)
            JsEnv.callFunction(controller, detachFunc, detachCallback.jsValue)
        }.onFailure {
            log(TAG, "endIdleImeSession hide/detach failed: $it")
        }
    }

    private fun performHideIfStillActive() {
        val token = pendingHideToken
        pendingHideToken = 0
        // Only detach if this hide still corresponds to the active session.
        if (token == 0L) return
        if (token != activeToken) {
            log(TAG, "hideSoftKeyboard dropped token=$token activeToken=$activeToken")
            return
        }

        log(TAG, "hideSoftKeyboard detaching token=$token")

        // controller.detach()
        val controller = getController()
        val detachFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("detach"))
        val detachCallback = jsFunction(this) { error: JsObject? ->
            if (token == listenedToken) {
                // Only unregister if this token is still the listened one.
                if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                    log(TAG, "Failed to hide softKeyboard: ${JsEnv.stringify(error.jsValue)}")
                    return@jsFunction
                }
                unregisterListeners(token, notifySessionEnd = true)
            }
        }
        JsEnv.callFunction(controller, detachFunc, detachCallback.jsValue)

        activeTextConfig = null
        inputConnection = null
    }

    private fun getController(): napi_value? {
        val global = JsEnv.getGlobal()

        // const inputMethod = global.requireNapi('inputMethod')
        val requireNapiFunc = JsEnv.getProperty(global, JsEnv.createStringUtf8("requireNapi"))
        val inputMethod = JsEnv.callFunction(global, requireNapiFunc, JsEnv.createStringUtf8("inputMethod"))

        // const controller = inputMethod.getController
        val getControllerFunc = JsEnv.getProperty(inputMethod, JsEnv.createStringUtf8("getController"))
        val controller = JsEnv.callFunction(inputMethod, getControllerFunc)

        return controller
    }

    private fun bindGetLeftTextListener(controller: napi_value?) {
        onGetLeftTextCallback = jsFunction<InputMethodManager, Int, String>(this) { length ->
            textLeftOfCursor(length ?: 0)
        }.apply { bindListener(controller, EVENT_GET_LEFT_TEXT, jsValue) }
    }

    private fun bindListener(controller: napi_value?, event: String, callback: napi_value?) {
        // controller.on(event, callback)
        val onFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("on"))
        JsEnv.callFunction(controller, onFunc, JsEnv.createStringUtf8(event), callback)
        val errMsg = clearNapiException()
        if (errMsg != null) {
            log(TAG, "bindListener($event) napi exception: $errMsg")
        }
    }

    private fun unbindListener(controller: napi_value?, event: String, callback: napi_value?) {
        // controller.off(event, callback)
        val offFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("off"))
        // Try to unregister with callback first to satisfy system checks; then fallback to off(event)
        // because some runtimes have reference identity issues.
        JsEnv.callFunction(controller, offFunc, JsEnv.createStringUtf8(event), callback)
        JsEnv.callFunction(controller, offFunc, JsEnv.createStringUtf8(event))
        val errMsg = clearNapiException()
        if (errMsg != null) {
            log(TAG, "unbindListener($event) napi exception: $errMsg")
        }
    }

    private fun registerListeners(token: Long) {
        if (token != activeToken) {
            return
        }
        // Always re-register for the active token.
        if (listenedToken != 0L && listenedToken != token) {
            // Best-effort cleanup of previous token's listeners (not a user session end).
            unregisterListeners(listenedToken, notifySessionEnd = false)
        }
        listenedToken = token

        OhosImeVisibilityCoordinator.onImeSessionSubscribed(token)
        val controller = getController()

        // controller.on('insertText', callback)
        onInsertTextCallback = jsFunction<InputMethodManager, String, Unit?>(this) { text: String? ->
            if (token != listenedToken) return@jsFunction
            text?.let { inputConnection?.insertText(it) }
            null
        }.apply {
            bindListener(controller, EVENT_INSERT_TEXT, jsValue)
        }

        // controller.on('deleteLeft', callback)
        onDeleteLeftCallback = jsFunction<InputMethodManager, Int, Unit?>(this) { _: Int? ->
            if (token != listenedToken) return@jsFunction
            inputConnection?.deleteBackward()
            null
        }.apply {
            bindListener(controller, EVENT_DELETE_LEFT, jsValue)
        }

        // controller.on('sendFunctionKey', callback)
        onSendFunctionKeyCallback = jsFunction(this) { functionKey: JsObject? ->
            val enterKeyType = JsEnv.getValueInt32(functionKey?.get("enterKeyType"))
                ?: return@jsFunction false
            if (token != listenedToken) return@jsFunction false
            inputConnection?.performEditorAction(enterKeyType)
        }.apply {
            bindListener(controller, EVENT_SEND_FUNCTION_KEY, jsValue)
        }

        // controller.on('sendKeyboardStatus', callback) — semantic IME hide (inset + focus).
        onSendKeyboardStatusCallback = jsFunction<InputMethodManager, Int, Unit?>(this) { status: Int? ->
            if (token != listenedToken) return@jsFunction
            OhosImeVisibilityCoordinator.onSendKeyboardStatus(status ?: -1, token)
            null
        }.apply {
            bindListener(controller, EVENT_SEND_KEYBOARD_STATUS, jsValue)
        }

        bindGetLeftTextListener(controller)
        notifySelectionChange(currentEditorValue)
    }

    private fun unregisterListeners(token: Long, notifySessionEnd: Boolean) {
        if (token != listenedToken) {
            return
        }
        listenedToken = 0L
        OhosImeVisibilityCoordinator.onImeSessionUnsubscribed(token, notifySessionEnd)
        val controller = getController()
        onInsertTextCallback?.apply {
            unbindListener(controller, EVENT_INSERT_TEXT, jsValue)
            dispose()
            onInsertTextCallback = null
        }
        onDeleteLeftCallback?.apply {
            unbindListener(controller, EVENT_DELETE_LEFT, jsValue)
            dispose()
            onDeleteLeftCallback = null
        }
        onSendFunctionKeyCallback?.apply {
            unbindListener(controller, EVENT_SEND_FUNCTION_KEY, jsValue)
            dispose()
            onSendFunctionKeyCallback = null
        }
        onSendKeyboardStatusCallback?.apply {
            unbindListener(controller, EVENT_SEND_KEYBOARD_STATUS, jsValue)
            dispose()
            onSendKeyboardStatusCallback = null
        }
        onGetLeftTextCallback?.apply {
            unbindListener(controller, EVENT_GET_LEFT_TEXT, jsValue)
            dispose()
            onGetLeftTextCallback = null
        }
    }
}
