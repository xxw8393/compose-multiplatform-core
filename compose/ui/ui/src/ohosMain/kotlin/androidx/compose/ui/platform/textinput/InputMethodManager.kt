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

import androidx.compose.ui.focus.FocusOwner
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsFunction
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.jsFunction
import androidx.compose.ui.text.input.PlatformTextInputService
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.clearNapiException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Runnable
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

internal object InputMethodManager {

    private const val TAG = "InputMethodManager"
    private const val EVENT_INSERT_TEXT = "insertText"
    private const val EVENT_DELETE_LEFT = "deleteLeft"
    private const val EVENT_SET_PREVIEW_TEXT = "setPreviewText"
    private const val EVENT_FINISH_TEXT_PREVIEW = "finishTextPreview"
    private const val EVENT_SEND_FUNCTION_KEY = "sendFunctionKey"
    private const val EVENT_SEND_KEYBOARD_STATUS = "sendKeyboardStatus"
    private const val EVENT_GET_LEFT_TEXT = "getLeftTextOfCursor"
    private const val EVENT_GET_RIGHT_TEXT = "getRightTextOfCursor"
    private const val EVENT_GET_CURSOR_INDEX = "getTextIndexAtCursor"
    private const val EVENT_MOVE_CURSOR = "moveCursor"
    private const val EVENT_SELECT_BY_RANGE = "selectByRange"
    private const val EVENT_SELECT_BY_MOVEMENT = "selectByMovement"

    private class Editor(
        val owner: PlatformTextInputService,
        val config: OhosTextConfig,
        val connection: InputConnection,
    )

    /**
     * Session token to guard against out-of-order async callbacks when switching focus quickly. If
     * a previous session finishes detaching after a new session is attached, we must ignore it.
     */
    private var nextToken: Long = 1
    private var activeToken: Long = 0
    private var listenedToken: Long = 0
    private var previewListenedToken: Long = 0
    // A dialog has its own focus owner even when it shares the page's platform input service.
    private val editorsByLayer = mutableMapOf<FocusOwner, Editor>()
    // The system IME can serve only one of the live editors at a time.
    private var currentEditor: Editor? = null
    private var attachedEditor: Editor? = null
    private val connectedEditor
        get() = attachedEditor?.takeIf { it === currentEditor }

    private val inputConnection
        get() = connectedEditor?.connection

    private var pendingHideToken: Long = 0
    private val hideExecutor = DelayExecutor(80.milliseconds)
    private var hideFrameCallback: Runnable? = null

    private var onInsertTextCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onDeleteLeftCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onSetPreviewTextCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onFinishTextPreviewCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onSendFunctionKeyCallback: JsFunction<InputMethodManager, Boolean?>? = null
    private var onSendKeyboardStatusCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onGetLeftTextCallback: JsFunction<InputMethodManager, String>? = null
    private var onGetRightTextCallback: JsFunction<InputMethodManager, String>? = null
    private var onGetCursorIndexCallback: JsFunction<InputMethodManager, Int>? = null
    private var onMoveCursorCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onSelectByRangeCallback: JsFunction<InputMethodManager, Unit?>? = null
    private var onSelectByMovementCallback: JsFunction<InputMethodManager, Unit?>? = null
    private val currentEditorValue
        get() = connectedEditor?.config?.value ?: TextFieldValue()

    fun prepareInput(
        owner: PlatformTextInputService,
        config: OhosTextConfig,
        connection: InputConnection,
    ) {
        val editor = Editor(owner, config, connection)
        if (owner is TextInputService) {
            editorsByLayer[owner.focusedLayer()] = editor
        }
        currentEditor = editor
    }

    fun selectEditor(layer: FocusOwner) {
        editorsByLayer[layer]?.let { currentEditor = it }
    }

    fun endInput(config: OhosTextConfig, hideKeyboard: Boolean = true) {
        // The dialog may already be gone. Remove the session that ended, not the focused layer.
        editorsByLayer.entries.removeAll { it.value.config === config }
        val editor = currentEditor ?: return
        if (editor.config !== config) return
        currentEditor = null
        if (hideKeyboard && attachedEditor === editor) hideSoftKeyboard()
    }

    private fun attach(editor: Editor): Long {
        val token = nextToken++
        val previousToken = activeToken
        activeToken = token
        attachedEditor = editor

        log(TAG, "showSoftKeyboard token=$token previousToken=$previousToken")

        // setPreviewText / finishTextPreview must be subscribed before attach (API 17+).
        registerPreviewTextListeners(token)

        // controller.attach()
        val controller = getController()
        val attachFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("attach"))
        val jsTextConfig = runCatching { editor.config.asJSValue() }.getOrNull()

        // Create callback bound to this token to prevent stale attach callbacks from registering
        // listeners for an old session. One-shot: must dispose StableRef (jsfn) — JS GC alone left
        // kn_root_s climbing under a11y/monkey text-field churn (§9.21).
        var attachCallback: JsFunction<InputMethodManager, Unit?>? = null
        attachCallback =
            jsFunction(this, name = "ime.attach") { error: JsObject? ->
                try {
                    if (
                        token != activeToken ||
                            currentEditor !== editor ||
                            attachedEditor !== editor
                    ) {
                        if (activeToken == token && attachedEditor === editor) attachedEditor = null
                        unregisterPreviewTextListeners(token)
                        return@jsFunction
                    }
                    if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                        log(TAG, "Failed to show softKeyboard: ${JsEnv.stringify(error.jsValue)}")
                        attachedEditor = null
                        unregisterPreviewTextListeners(token)
                        return@jsFunction
                    }
                    registerListeners(token, editor)
                } finally {
                    attachCallback?.dispose()
                    attachCallback = null
                }
            }

        // Always request soft-keyboard panel; physical keyboard presence only affects focus policy.
        var submitted = false
        try {
            val result =
                JsEnv.callFunction(
                    controller,
                    attachFunc,
                    JsEnv.getBoolean(true),
                    jsTextConfig,
                    attachCallback?.jsValue,
                )
            submitted = clearNapiException() == null && result != null
        } finally {
            if (!submitted) {
                attachCallback?.dispose()
                attachCallback = null
                if (activeToken == token) {
                    attachedEditor = null
                    unregisterPreviewTextListeners(token)
                }
            }
        }

        return token
    }

    fun showCurrentKeyboard(
        owner: PlatformTextInputService? = null,
        allowReconnect: Boolean = false,
    ): Long? {
        val editor = currentEditor ?: return null
        if (owner != null && editor.owner !== owner) return null
        if (owner is TextInputService && editorsByLayer[owner.focusedLayer()] !== editor) return null
        if (!allowReconnect && attachedEditor !== editor) return null
        if (owner != null && attachedEditor === editor) {
            val token = activeToken
            if (!allowReconnect) return token // startInputMethod already requested the keyboard.
            pendingHideToken = 0
            if (listenedToken != token) return token // attach is still in progress.

            fun reconnectIfCurrent(): Long =
                if (token == activeToken && connectedEditor === editor && pendingHideToken != token) {
                    attach(editor)
                } else token

            val controller = getController()
            val show = JsEnv.getProperty(controller, JsEnv.createStringUtf8("showTextInput"))
            lateinit var callback: JsFunction<InputMethodManager, Unit>
            callback = jsFunction(this, name = "ime.showTextInput") { error: JsObject? ->
                callback.dispose()
                if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                    reconnectIfCurrent()
                }
            }
            var submitted = false
            try {
                val result = JsEnv.callFunction(controller, show, callback.jsValue)
                submitted = clearNapiException() == null && result != null
            } finally {
                if (!submitted) callback.dispose()
            }
            if (submitted) return token
            return reconnectIfCurrent()
        }
        return attach(editor)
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

    fun hideSoftKeyboard(owner: PlatformTextInputService) {
        if (attachedEditor?.owner === owner) hideSoftKeyboard()
    }

    private fun hideSoftKeyboard(token: Long) {
        // Debounce: when switching focus quickly, stop->hide can race with the next start->show.
        // If we detach immediately, the new session may end up in "not editable / textListener
        // nullptr".
        pendingHideToken = token
        log(
            TAG,
            "hideSoftKeyboard requested token=$token activeToken=$activeToken " +
                "callbackPending=${hideFrameCallback != null}",
        )

        if (hideFrameCallback == null) {
            hideFrameCallback =
                Runnable {
                        hideFrameCallback = null
                        performHideIfStillActive()
                    }
                    .also(hideExecutor::execute)
        }
    }

    fun hasActiveSession(): Boolean = attachedEditor != null

    /**
     * Notifies the OHOS IME of text/selection changes so delete, replace, and prediction work
     * correctly.
     */
    fun notifySelectionChange(config: OhosTextConfig) {
        if (
            inputConnection == null ||
                currentEditor?.config !== config ||
                listenedToken != activeToken
        )
            return
        val value = config.value
        val controller = getController() ?: return
        val changeSelection =
            JsEnv.getProperty(controller, JsEnv.createStringUtf8("changeSelection")) ?: return
        val selectionStart = minOf(value.selection.start, value.selection.end).coerceAtLeast(0)
        val selectionEnd = maxOf(value.selection.start, value.selection.end).coerceAtLeast(0)
        JsEnv.callFunction(
            controller,
            changeSelection,
            JsEnv.createStringUtf8(value.text),
            JsEnv.createInt32(selectionStart),
            JsEnv.createInt32(selectionEnd),
        )
        val errMsg = clearNapiException()
        if (errMsg != null) {
            log(TAG, "notifySelectionChange napi exception: $errMsg")
        }
    }

    private fun textLeftOfCursor(length: Int): String {
        val text = currentEditorValue.text
        val cursor =
            minOf(currentEditorValue.selection.start, currentEditorValue.selection.end)
                .coerceIn(0, text.length)
        val start = (cursor - length.coerceAtLeast(0)).coerceAtLeast(0)
        return text.substring(start, cursor)
    }

    private fun textRightOfCursor(length: Int): String {
        val text = currentEditorValue.text
        val cursor = currentEditorValue.selection.max.coerceIn(0, text.length)
        val end = cursor + length.coerceIn(0, text.length - cursor)
        return text.substring(cursor, end)
    }

    internal fun currentListenedToken(): Long = listenedToken

    /**
     * Called when the system hides the keyboard externally — e.g. the user pressed the back key or
     * dismissed the IME panel — outside of our own [hideSoftKeyboard] path.
     *
     * In that case our session state (activeToken / attachedEditor / pendingHide) still points at
     * an already-dead session. If we don't reset it:
     * - any subsequent [hideSoftKeyboard] that slips through (e.g. the blur path fired by Compose
     *   after we clearFocus) would call `controller.detach()` on the shared singleton controller,
     *   which at that point may be bound to a different editor (a freshly attached ArkUI CAPI
     *   TextInput) and detach the new session;
     * - show path assumes we're starting fresh, so stale token bookkeeping can let an older
     *   `attach` callback leak past the `token != activeToken` guard.
     *
     * We intentionally do NOT call `controller.detach()` here — the system has already torn the
     * keyboard down.
     */
    fun invalidateExternalSession() {
        if (
            activeToken == 0L &&
                attachedEditor == null &&
                pendingHideToken == 0L &&
                previewListenedToken == 0L
        ) {
            return
        }
        log(TAG, "invalidateExternalSession")
        if (previewListenedToken != 0L) {
            unregisterPreviewTextListeners(previewListenedToken)
        }
        activeToken = 0
        pendingHideToken = 0
        attachedEditor = null
    }

    /**
     * Tear down a leftover IME attach after Compose already lost text-input focus.
     *
     * Used on [inputDevice] hotplug when unfocused: system may still hold a client and re-show the
     * soft keyboard; end the idle session here.
     */
    fun endIdleImeSession(reason: String) {
        val listened = listenedToken
        if (
            listened == 0L &&
                activeToken == 0L &&
                attachedEditor == null &&
                previewListenedToken == 0L
        ) {
            return
        }
        log(
            TAG,
            "endIdleImeSession reason=$reason listenedToken=$listened activeToken=$activeToken",
        )
        pendingHideToken = 0
        hideFrameCallback = null
        activeToken = 0
        attachedEditor = null

        if (listened != 0L) {
            unregisterListeners(listened, notifySessionEnd = true)
        }
        if (previewListenedToken != 0L) {
            unregisterPreviewTextListeners(previewListenedToken)
        }

        runCatching {
                val controller = getController()
                val hideFunc =
                    JsEnv.getProperty(controller, JsEnv.createStringUtf8("hideSoftKeyboard"))
                val detachFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("detach"))
                var hideCallback: JsFunction<InputMethodManager, Unit?>? = null
                hideCallback =
                    jsFunction(this, name = "ime.endIdle.hide") { error: JsObject? ->
                        try {
                            if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                                log(
                                    TAG,
                                    "endIdleImeSession hideSoftKeyboard: ${JsEnv.stringify(error.jsValue)}",
                                )
                            }
                        } finally {
                            hideCallback?.dispose()
                            hideCallback = null
                        }
                    }
                var detachCallback: JsFunction<InputMethodManager, Unit?>? = null
                detachCallback =
                    jsFunction(this, name = "ime.endIdle.detach") { error: JsObject? ->
                        try {
                            if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                                log(
                                    TAG,
                                    "endIdleImeSession detach: ${JsEnv.stringify(error.jsValue)}",
                                )
                            }
                        } finally {
                            detachCallback?.dispose()
                            detachCallback = null
                        }
                    }
                JsEnv.callFunction(controller, hideFunc, hideCallback?.jsValue)
                JsEnv.callFunction(controller, detachFunc, detachCallback?.jsValue)
            }
            .onFailure { log(TAG, "endIdleImeSession hide/detach failed: $it") }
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

        val editor = attachedEditor
        log(TAG, "hideSoftKeyboard detaching token=$token")

        // controller.detach()
        val controller = getController()
        val detachFunc = JsEnv.getProperty(controller, JsEnv.createStringUtf8("detach"))
        var detachCallback: JsFunction<InputMethodManager, Unit?>? = null
        detachCallback =
            jsFunction(this, name = "ime.detach") { error: JsObject? ->
                try {
                    if (error != null && !JsEnv.isUndefined(error.jsValue)) {
                        log(TAG, "Failed to hide softKeyboard: ${JsEnv.stringify(error.jsValue)}")
                        return@jsFunction
                    }
                    when {
                        token == listenedToken ->
                            unregisterListeners(
                                token,
                                notifySessionEnd = canNotifyHide(token, editor),
                            )
                        token == previewListenedToken -> unregisterPreviewTextListeners(token)
                    }
                } finally {
                    detachCallback?.dispose()
                    detachCallback = null
                }
            }
        JsEnv.callFunction(controller, detachFunc, detachCallback?.jsValue)

        attachedEditor = null
    }

    private fun getController(): napi_value? {
        val global = JsEnv.getGlobal()

        // const inputMethod = global.requireNapi('inputMethod')
        val requireNapiFunc = JsEnv.getProperty(global, JsEnv.createStringUtf8("requireNapi"))
        val inputMethod =
            JsEnv.callFunction(global, requireNapiFunc, JsEnv.createStringUtf8("inputMethod"))

        // const controller = inputMethod.getController
        val getControllerFunc =
            JsEnv.getProperty(inputMethod, JsEnv.createStringUtf8("getController"))
        val controller = JsEnv.callFunction(inputMethod, getControllerFunc)

        return controller
    }

    private fun bindTextQueryListeners(controller: napi_value?, token: Long) {
        onGetLeftTextCallback =
            jsFunction<InputMethodManager, Int, String>(this) { length ->
                    if (token != activeToken || token != listenedToken) return@jsFunction ""
                    textLeftOfCursor(length ?: 0)
                }
                .apply { bindListener(controller, EVENT_GET_LEFT_TEXT, jsValue) }
        onGetRightTextCallback =
            jsFunction<InputMethodManager, Int, String>(this) { length ->
                    if (token != activeToken || token != listenedToken) return@jsFunction ""
                    textRightOfCursor(length ?: 0)
                }
                .apply { bindListener(controller, EVENT_GET_RIGHT_TEXT, jsValue) }
        onGetCursorIndexCallback =
            jsFunction<InputMethodManager, Int>(this) {
                    if (token != activeToken || token != listenedToken) return@jsFunction 0
                    currentEditorValue.selection.end.coerceIn(0, currentEditorValue.text.length)
                }
                .apply { bindListener(controller, EVENT_GET_CURSOR_INDEX, jsValue) }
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
        // Try to unregister with callback first to satisfy system checks; then fallback to
        // off(event)
        // because some runtimes have reference identity issues.
        JsEnv.callFunction(controller, offFunc, JsEnv.createStringUtf8(event), callback)
        JsEnv.callFunction(controller, offFunc, JsEnv.createStringUtf8(event))
        val errMsg = clearNapiException()
        if (errMsg != null) {
            log(TAG, "unbindListener($event) napi exception: $errMsg")
        }
    }

    // The new editor may already be focused while its IME attach is still queued.
    private fun canNotifyHide(token: Long, editor: Editor?): Boolean =
        token == activeToken && (currentEditor == null || currentEditor === editor)

    private fun registerListeners(token: Long, editor: Editor) {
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
        onInsertTextCallback =
            jsFunction<InputMethodManager, String, Unit?>(this) { text: String? ->
                    if (token != activeToken || token != listenedToken) return@jsFunction
                    text?.let { inputConnection?.insertText(it) }
                    null
                }
                .apply { bindListener(controller, EVENT_INSERT_TEXT, jsValue) }

        // controller.on('deleteLeft', callback)
        onDeleteLeftCallback =
            jsFunction<InputMethodManager, Int, Unit?>(this) { length: Int? ->
                    if (token != activeToken || token != listenedToken) return@jsFunction
                    inputConnection?.deleteBackward(length ?: 1)
                    null
                }
                .apply { bindListener(controller, EVENT_DELETE_LEFT, jsValue) }

        // controller.on('sendFunctionKey', callback)
        onSendFunctionKeyCallback =
            jsFunction(this) { functionKey: JsObject? ->
                    val enterKeyType =
                        JsEnv.getValueInt32(functionKey?.get("enterKeyType"))
                            ?: return@jsFunction false
                    if (token != activeToken || token != listenedToken) return@jsFunction false
                    inputConnection?.performEditorAction(enterKeyType)
                }
                .apply { bindListener(controller, EVENT_SEND_FUNCTION_KEY, jsValue) }

        // controller.on('sendKeyboardStatus', callback) — semantic IME hide (inset + focus).
        onSendKeyboardStatusCallback =
            jsFunction<InputMethodManager, Int, Unit?>(this) { status: Int? ->
                    if (token != listenedToken || !canNotifyHide(token, editor)) return@jsFunction
                    OhosImeVisibilityCoordinator.onSendKeyboardStatus(status ?: -1, token)
                    null
                }
                .apply { bindListener(controller, EVENT_SEND_KEYBOARD_STATUS, jsValue) }

        onMoveCursorCallback =
            jsFunction<InputMethodManager, Int, Unit?>(this) { direction ->
                    if (token != activeToken || token != listenedToken) return@jsFunction
                    direction?.let { inputConnection?.moveCursor(it) }
                    null
                }
                .apply { bindListener(controller, EVENT_MOVE_CURSOR, jsValue) }

        onSelectByRangeCallback =
            jsFunction<InputMethodManager, JsObject, Unit?>(this) { range ->
                    if (token != activeToken || token != listenedToken) return@jsFunction
                    val start = JsEnv.getValueInt32(range?.get("start")) ?: return@jsFunction
                    val end = JsEnv.getValueInt32(range?.get("end")) ?: return@jsFunction
                    val length = currentEditorValue.text.length
                    inputConnection?.selectRange(start.coerceIn(0, length), end.coerceIn(0, length))
                    null
                }
                .apply { bindListener(controller, EVENT_SELECT_BY_RANGE, jsValue) }

        onSelectByMovementCallback =
            jsFunction<InputMethodManager, JsObject, Unit?>(this) { movement ->
                    if (token != activeToken || token != listenedToken) return@jsFunction
                    val direction =
                        JsEnv.getValueInt32(movement?.get("direction")) ?: return@jsFunction
                    inputConnection?.moveCursor(direction, extendSelection = true)
                    null
                }
                .apply { bindListener(controller, EVENT_SELECT_BY_MOVEMENT, jsValue) }

        bindTextQueryListeners(controller, token)
        notifySelectionChange(editor.config)
    }

    private fun registerPreviewTextListeners(token: Long) {
        if (previewListenedToken != 0L && previewListenedToken != token) {
            unregisterPreviewTextListeners(previewListenedToken)
        }
        previewListenedToken = token
        val controller = getController()

        onSetPreviewTextCallback =
            jsFunction<InputMethodManager, String, JsObject, Unit?>(this) {
                    text: String?,
                    range: JsObject? ->
                    if (token != activeToken) return@jsFunction
                    val rangeStart = JsEnv.getValueInt32(range?.get("start")) ?: 0
                    val rangeEnd = JsEnv.getValueInt32(range?.get("end")) ?: rangeStart
                    text?.let { inputConnection?.setPreviewText(it, rangeStart, rangeEnd) }
                    null
                }
                .apply { bindListener(controller, EVENT_SET_PREVIEW_TEXT, jsValue) }

        onFinishTextPreviewCallback =
            jsFunction<InputMethodManager, Unit?>(this) {
                    if (token != activeToken) return@jsFunction
                    inputConnection?.finishTextPreview()
                    null
                }
                .apply { bindListener(controller, EVENT_FINISH_TEXT_PREVIEW, jsValue) }
    }

    private fun unregisterPreviewTextListeners(token: Long) {
        if (previewListenedToken != token) return
        previewListenedToken = 0L
        val controller = getController()
        onSetPreviewTextCallback?.apply {
            unbindListener(controller, EVENT_SET_PREVIEW_TEXT, jsValue)
            dispose()
            onSetPreviewTextCallback = null
        }
        onFinishTextPreviewCallback?.apply {
            unbindListener(controller, EVENT_FINISH_TEXT_PREVIEW, jsValue)
            dispose()
            onFinishTextPreviewCallback = null
        }
    }

    private fun unregisterListeners(token: Long, notifySessionEnd: Boolean) {
        if (token != listenedToken) {
            return
        }
        listenedToken = 0L
        unregisterPreviewTextListeners(token)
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
        onGetRightTextCallback?.apply {
            unbindListener(controller, EVENT_GET_RIGHT_TEXT, jsValue)
            dispose()
            onGetRightTextCallback = null
        }
        onGetCursorIndexCallback?.apply {
            unbindListener(controller, EVENT_GET_CURSOR_INDEX, jsValue)
            dispose()
            onGetCursorIndexCallback = null
        }
        onMoveCursorCallback?.apply {
            unbindListener(controller, EVENT_MOVE_CURSOR, jsValue)
            dispose()
            onMoveCursorCallback = null
        }
        onSelectByRangeCallback?.apply {
            unbindListener(controller, EVENT_SELECT_BY_RANGE, jsValue)
            dispose()
            onSelectByRangeCallback = null
        }
        onSelectByMovementCallback?.apply {
            unbindListener(controller, EVENT_SELECT_BY_MOVEMENT, jsValue)
            dispose()
            onSelectByMovementCallback = null
        }
    }
}
