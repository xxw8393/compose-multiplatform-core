/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsFunction
import androidx.compose.ui.napi.asBoolean
import androidx.compose.ui.napi.asInt
import androidx.compose.ui.napi.asJsObject
import androidx.compose.ui.napi.jsFunction
import androidx.compose.ui.platform.Context
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toCValues
import kotlinx.cinterop.value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_call_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_coerce_to_string
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_and_clear_last_exception
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_named_property
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_is_exception_pending
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ok
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_typeof
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valueVar
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valuetype

/**
 * Set whether the layout of the application's main window or sub-window is immersive layout
 * (HarmonyOS implementation)
 *
 * @param context Current ArkUI context
 * @param isLayoutFullScreen Whether the window layout is immersive layout Supported devices:
 *   Phones, MatePad Pro, Emulators.
 */
@OptIn(InternalComposeApi::class)
fun setWindowLayoutFullScreen(context: Context, isLayoutFullScreen: Boolean) {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["setWindowLayoutFullScreen"]
    memScoped {
        val result = alloc<napi_valueVar>()
        val status =
            napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                1UL,
                arrayOf(JsEnv.getBoolean(isLayoutFullScreen)).toCValues(),
                result.ptr,
            )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.e("Window: setWindowLayoutFullScreen - NAPI call failed: $errMsg")
            return@memScoped
        }

        var onSuccess: JsFunction<Unit, Unit>? = null
        var onFailure: JsFunction<Unit, Unit>? = null
        fun disposeCallbacks() {
            onSuccess?.dispose()
            onFailure?.dispose()
        }
        try {
            onSuccess =
                jsFunction<Unit, Unit> {
                    try {
                        // Read the current state after completion, including every active Compose
                        // host.
                        WindowChromeChangeNotifier.notifyChanged()
                    } finally {
                        disposeCallbacks()
                    }
                }
            onFailure =
                JsFunction<Unit, Unit> { callbackContext ->
                    try {
                        val reason =
                            windowLayoutFailureReason(callbackContext.arguments.getOrNull(0))
                        kLog.w(
                            "Window: setWindowLayoutFullScreen - asynchronous request failed: $reason"
                        )
                    } finally {
                        disposeCallbacks()
                    }
                }
            val promise = result.value.asJsObject()
            val callbackStatus =
                napi_call_function(
                    JsEnv.env(),
                    promise.jsValue,
                    promise["then"],
                    2UL,
                    arrayOf(onSuccess?.jsValue, onFailure?.jsValue).toCValues(),
                    result.ptr,
                )
            if (callbackStatus != napi_ok) {
                val errMsg = clearNapiException()
                disposeCallbacks()
                kLog.e("Window: setWindowLayoutFullScreen - callback registration failed: $errMsg")
            }
        } catch (e: Throwable) {
            clearNapiException()
            disposeCallbacks()
            kLog.e("Window: setWindowLayoutFullScreen - callback registration failed: ${e.message}")
        }
    }
}

private fun windowLayoutFailureReason(reason: napi_value?): String {
    if (reason == null) return "unknown"
    return memScoped {
        fun valueType(value: napi_value?): napi_valuetype {
            val type = alloc<napi_valuetype.Var>()
            check(napi_typeof(JsEnv.env(), value, type.ptr) == napi_ok)
            return type.value
        }

        fun text(value: napi_value?): String? =
            when (valueType(value)) {
                napi_valuetype.napi_string -> JsEnv.getValueStringUtf8(value)
                napi_valuetype.napi_number -> {
                    val result = alloc<napi_valueVar>()
                    check(napi_coerce_to_string(JsEnv.env(), value, result.ptr) == napi_ok)
                    JsEnv.getValueStringUtf8(result.value)
                }
                else -> null
            }

        fun property(name: String): napi_value? {
            val result = alloc<napi_valueVar>()
            check(napi_get_named_property(JsEnv.env(), reason, name, result.ptr) == napi_ok)
            return result.value
        }

        try {
            when (valueType(reason)) {
                napi_valuetype.napi_object -> {
                    val code = text(property("code")) ?: "unknown"
                    val message = text(property("message")) ?: "unknown"
                    "code=$code, message=$message"
                }
                napi_valuetype.napi_string,
                napi_valuetype.napi_number -> text(reason) ?: "unknown"
                else -> "unknown"
            }
        } catch (_: Throwable) {
            "unavailable (error while reading rejection reason)"
        } finally {
            // Property getters may throw JS exceptions; logging must not leave one pending.
            val exception = alloc<napi_valueVar>()
            napi_get_and_clear_last_exception(JsEnv.env(), exception.ptr)
        }
    }
}

/**
 * Composable convenience wrapper for [setWindowLayoutFullScreen]. Uses [LocalContext] to obtain the
 * current ArkUI context.
 *
 * @param isLayoutFullScreen Whether the window layout is immersive layout
 */
@OptIn(InternalComposeApi::class)
@Composable
fun setWindowLayoutFullScreen(isLayoutFullScreen: Boolean) {
    setWindowLayoutFullScreen(LocalContext.current, isLayoutFullScreen)
}

/**
 * Query whether the current window is in immersive layout state (HarmonyOS implementation)
 *
 * @param context Current ArkUI context
 * @return true if the current window is in immersive layout state Supported devices: Phones,
 *   MatePad Pro, Emulators.
 */
@OptIn(InternalComposeApi::class)
fun isImmersiveLayout(context: Context): Boolean {
    return isImmersiveLayoutInternal(context)
}

/**
 * Composable convenience wrapper for [isImmersiveLayout].
 *
 * The returned value is backed by [LocalWindowDecorManager], so changes notified from the ArkUI
 * window layer can trigger recomposition.
 */
@OptIn(InternalComposeApi::class)
@Composable
fun isImmersiveLayout(): Boolean {
    return LocalWindowDecorManager.current.isImmersiveLayout
}

/**
 * Get the current application window mode (HarmonyOS implementation)
 *
 * @param context Current ArkUI context
 * @return Current window mode Supported devices: Phones, MatePad Pro, MateBook Pro 2in1 and
 *   Emulators.
 */
@OptIn(InternalComposeApi::class)
fun getWindowStatus(context: Context): WindowStatusType {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["getWindowStatus"]
    return memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(JsEnv.env(), win.jsValue, func, 0UL, null, result.ptr)
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.e("Window: getWindowStatus - NAPI call failed: $errMsg")
            WindowStatusType.UNDEFINED
        } else {
            JsEnv.getValueInt32(result.value)?.let { WindowStatusType.fromValue(it) }
                ?: WindowStatusType.UNDEFINED
        }
    }
}

/** Composable convenience wrapper for [getWindowStatus]. */
@OptIn(InternalComposeApi::class)
@Composable
fun getWindowStatus(): WindowStatusType {
    return LocalWindowDecorManager.current.windowStatus
}

/**
 * Set window system bar properties (HarmonyOS implementation)
 *
 * @param context Current ArkUI context
 * @param properties System bar properties Supported devices: Phones, MatePad Pro and Emulators.
 */
@OptIn(InternalComposeApi::class)
fun setWindowSystemBarProperties(context: Context, properties: SystemBarProperties) {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["setWindowSystemBarProperties"]
    val propertiesObj = JsEnv.createObject()
    properties.statusBarColor?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("statusBarColor"),
            JsEnv.createStringUtf8(it),
        )
    }
    properties.isStatusBarLightIcon?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("isStatusBarLightIcon"),
            JsEnv.getBoolean(it),
        )
    }
    properties.statusBarContentColor?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("statusBarContentColor"),
            JsEnv.createStringUtf8(it),
        )
    }
    properties.navigationBarColor?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("navigationBarColor"),
            JsEnv.createStringUtf8(it),
        )
    }
    properties.isNavigationBarLightIcon?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("isNavigationBarLightIcon"),
            JsEnv.getBoolean(it),
        )
    }
    properties.navigationBarContentColor?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("navigationBarContentColor"),
            JsEnv.createStringUtf8(it),
        )
    }
    properties.enableStatusBarAnimation?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("enableStatusBarAnimation"),
            JsEnv.getBoolean(it),
        )
    }
    properties.enableNavigationBarAnimation?.let {
        JsEnv.setProperty(
            propertiesObj,
            JsEnv.createStringUtf8("enableNavigationBarAnimation"),
            JsEnv.getBoolean(it),
        )
    }
    memScoped {
        val result = alloc<napi_valueVar>()
        val status =
            napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                1UL,
                arrayOf(propertiesObj).toCValues(),
                result.ptr,
            )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.e("Window: setWindowSystemBarProperties - NAPI call failed: $errMsg")
        }
    }
}

/** Composable convenience wrapper for [setWindowSystemBarProperties]. */
@OptIn(InternalComposeApi::class)
@Composable
fun setWindowSystemBarProperties(properties: SystemBarProperties) {
    setWindowSystemBarProperties(LocalContext.current, properties)
}

/**
 * Set the show/hide state of a specific system bar (HarmonyOS implementation)
 *
 * @param context Current ArkUI context
 * @param type System bar type
 * @param enabled Whether to enable Supported devices: Phones, MatePad Pro and Emulators.
 */
@OptIn(InternalComposeApi::class)
fun setSpecificSystemBarEnabled(context: Context, type: SystemBarType, enabled: Boolean) {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["setSpecificSystemBarEnabled"]
    memScoped {
        val result = alloc<napi_valueVar>()
        val status =
            napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                2UL,
                arrayOf(JsEnv.createStringUtf8(type.value), JsEnv.getBoolean(enabled)).toCValues(),
                result.ptr,
            )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.e("Window: setSpecificSystemBarEnabled - NAPI call failed, type=$type: $errMsg")
        }
    }
}

/** Composable convenience wrapper for [setSpecificSystemBarEnabled]. */
@OptIn(InternalComposeApi::class)
@Composable
fun setSpecificSystemBarEnabled(type: SystemBarType, enabled: Boolean) {
    setSpecificSystemBarEnabled(LocalContext.current, type, enabled)
}

@OptIn(InternalComposeApi::class)
fun getWindowDecorVisible(context: Context): Boolean {
    return getWindowDecorVisibleInternal(context)
}

@OptIn(InternalComposeApi::class)
@Composable
fun getWindowDecorVisible(): Boolean {
    return getWindowDecorVisible(LocalContext.current)
}

@OptIn(InternalComposeApi::class)
fun setWindowDecorVisible(context: Context, visible: Boolean) {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["setWindowDecorVisible"]
    var succeeded = false
    memScoped {
        val result = alloc<napi_valueVar>()
        val status =
            napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                1UL,
                arrayOf(JsEnv.getBoolean(visible)).toCValues(),
                result.ptr,
            )
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            kLog.w("Window: setWindowDecorVisible - not supported on this device: $errMsg")
        } else {
            succeeded = true
        }
    }
    if (succeeded) WindowChromeChangeNotifier.notifyChanged()
}

@OptIn(InternalComposeApi::class)
@Composable
fun setWindowDecorVisible(visible: Boolean) {
    setWindowDecorVisible(LocalContext.current, visible)
}

@OptIn(InternalComposeApi::class)
fun getWindowDecorHeight(context: Context): Int {
    return queryWindowDecorHeightOrNull(context) ?: 0
}

/** Unlike the public compatibility API, null does not overwrite a previous valid inset. */
@OptIn(InternalComposeApi::class)
internal fun queryWindowDecorHeightOrNull(context: Context): Int? {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["getWindowDecorHeight"]
    return memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(JsEnv.env(), win.jsValue, func, 0UL, null, result.ptr)
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            kLog.w(
                "Window: getWindowDecorHeight - not supported on this device: status=$status err=$errMsg"
            )
            null
        } else {
            JsEnv.getValueInt32(result.value)
        }
    }
}

@OptIn(InternalComposeApi::class)
@Composable
fun getWindowDecorHeight(): Int {
    return getWindowDecorHeight(LocalContext.current)
}

@OptIn(InternalComposeApi::class)
fun setWindowTitleButtonVisible(
    context: Context,
    isMaximizeButtonVisible: Boolean,
    isMinimizeButtonVisible: Boolean,
    isCloseButtonVisible: Boolean,
): Boolean {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["setWindowTitleButtonVisible"]
    var succeeded = false
    val visible = memScoped {
        val maximizeValue = JsEnv.getBoolean(isMaximizeButtonVisible)
        val minimizeValue = JsEnv.getBoolean(isMinimizeButtonVisible)
        val closeValue = JsEnv.getBoolean(isCloseButtonVisible)
        val args = arrayOf(maximizeValue, minimizeValue, closeValue)
        val result = alloc<napi_valueVar>()
        val status =
            napi_call_function(JsEnv.env(), win.jsValue, func, 3UL, args.toCValues(), result.ptr)
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            kLog.w("Window: setWindowTitleButtonVisible - not supported on this device: $errMsg")
            false
        } else {
            succeeded = true
            JsEnv.getValueBool(result.value) ?: false
        }
    }
    if (succeeded) WindowChromeChangeNotifier.notifyChanged()
    return visible
}

@OptIn(InternalComposeApi::class)
@Composable
fun setWindowTitleButtonVisible(
    isMaximizeButtonVisible: Boolean,
    isMinimizeButtonVisible: Boolean,
    isCloseButtonVisible: Boolean,
): Boolean {
    return setWindowTitleButtonVisible(
        LocalContext.current,
        isMaximizeButtonVisible,
        isMinimizeButtonVisible,
        isCloseButtonVisible,
    )
}

@OptIn(InternalComposeApi::class)
fun getTitleButtonRect(context: Context): TitleButtonRect {
    return queryTitleButtonRectOrNull(context) ?: TitleButtonRect.Zero
}

/** A missing result differs from a valid empty title-button rectangle. */
@OptIn(InternalComposeApi::class)
internal fun queryTitleButtonRectOrNull(context: Context): TitleButtonRect? {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    val func = win["getTitleButtonRect"]
    return memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(JsEnv.env(), win.jsValue, func, 0UL, null, result.ptr)
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            kLog.w("Window: getTitleButtonRect - not supported on this device: $errMsg")
            null
        } else {
            try {
                val rectObj = result.value.asJsObject()
                TitleButtonRect(
                    left = rectObj["left"].asInt() ?: return@memScoped null,
                    top = rectObj["top"].asInt() ?: return@memScoped null,
                    width = rectObj["width"].asInt() ?: return@memScoped null,
                    height = rectObj["height"].asInt() ?: return@memScoped null,
                )
            } catch (e: Exception) {
                kLog.e("Window: getTitleButtonRect - exception parsing result: ${e.message}")
                null
            }
        }
    }
}

@OptIn(InternalComposeApi::class)
@Composable
fun getTitleButtonRect(): TitleButtonRect {
    return getTitleButtonRect(LocalContext.current)
}

/**
 * Get window decoration (Decor) visibility status.
 *
 * This interface is only effective in free window mode on 2-in-1 devices or tablets; calling on
 * phone devices will throw error code 801. Uses [napi_get_and_clear_last_exception] to catch and
 * clear JS-side exceptions to avoid crashes, returns false in case of exceptions.
 *
 * @param context Current ArkUI context
 * @return Returns true when title bar is visible, false on unsupported devices or call failure
 */
@InternalComposeApi
fun getWindowDecorVisibleInternal(context: Context): Boolean {
    return queryWindowDecorVisibleOrNull(context) ?: false
}

@InternalComposeApi
internal fun queryWindowDecorVisibleOrNull(context: Context): Boolean? {
    return try {
        val win =
            context.rawValue
                .asJsObject()["windowStage"]
                .asJsObject()
                .call("getMainWindowSync")
                .asJsObject()
        val func = win["getWindowDecorVisible"]
        memScoped {
            val result = alloc<napi_valueVar>()
            val status = napi_call_function(JsEnv.env(), win.jsValue, func, 0UL, null, result.ptr)
            val errMsg = clearNapiException()
            if (status != napi_ok || errMsg != null) {
                WindowDecorApiSupport.logQueryFailure("status=$status err=$errMsg")
                null
            } else {
                JsEnv.getValueBool(result.value)
            }
        }
    } catch (e: Throwable) {
        WindowDecorApiSupport.logQueryFailure("exception=${e.message}")
        null
    }
}

/**
 * Query whether the current window is in immersive layout state (HarmonyOS implementation)
 *
 * Two independent signals are OR-ed:
 * - [window.getWindowProperties].isLayoutFullScreen mirrors [setWindowLayoutFullScreen] and flips
 *   immediately when the layout toggles at runtime.
 * - getImmersiveModeEnabledState (API 18 immersive mode) is a related but distinct feature whose
 *   value may lag behind runtime layout changes; on unsupported devices it throws 801.
 *
 * Uses [napi_get_and_clear_last_exception] to catch and clear JS-side exceptions to avoid crashes,
 * returns false in case both queries fail.
 *
 * @return true indicates the current window is in immersive layout state, false indicates not in
 *   immersive layout state
 */
@InternalComposeApi
fun isImmersiveLayoutInternal(context: Context): Boolean {
    return queryImmersiveLayoutOrNull(context) ?: false
}

private object WindowImmersiveQueryLog {
    private val warnedPhases = mutableSetOf<String>()

    fun failure(phase: String, detail: String) {
        val message = "Window: immersive layout $detail"
        // The primary API is unsupported on some devices; avoid warning on every resize.
        if (warnedPhases.add(phase)) kLog.w(message) else kLog.d(message)
    }
}

@InternalComposeApi
internal fun queryImmersiveLayoutOrNull(context: Context): Boolean? {
    val win =
        context.rawValue
            .asJsObject()["windowStage"]
            .asJsObject()
            .call("getMainWindowSync")
            .asJsObject()
    // isLayoutFullScreen is the authoritative mirror of setWindowLayoutFullScreen and flips
    // immediately when the layout toggles at runtime; getImmersiveModeEnabledState (API 18
    // immersive mode) is a related but distinct feature whose state may lag behind runtime
    // layout changes. OR both signals so a layout switch is reflected even when only one of
    // them has settled, instead of letting either query gate the other as a fallback.
    val layoutFullScreen: Boolean? =
        try {
            win.call("getWindowProperties").asJsObject()["isLayoutFullScreen"].asBoolean()
        } catch (e: Throwable) {
            WindowImmersiveQueryLog.failure(
                "layoutFullScreen",
                "isLayoutFullScreen failed: ${e.message}",
            )
            null
        }
    // A failed isLayoutFullScreen query can leave a pending NAPI exception (JS TypeError when
    // getWindowProperties is not callable). The NAPI wrappers check status codes without
    // throwing, so the catch above does not clear it; without an explicit clear here the
    // follow-up napi_get_property / napi_call_function would both fail with
    // napi_pending_exception and the immersive-mode query could never succeed. No-op when
    // nothing is pending, keeping the two queries independent.
    clearNapiException()
    val func = win["getImmersiveModeEnabledState"]
    val immersiveModeEnabled: Boolean? = memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(JsEnv.env(), win.jsValue, func, 0UL, null, result.ptr)
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            WindowImmersiveQueryLog.failure(
                "primary",
                "getImmersiveModeEnabledState failed: status=$status err=$errMsg",
            )
            null
        } else {
            JsEnv.getValueBool(result.value)
        }
    }
    if (layoutFullScreen == null && immersiveModeEnabled == null) {
        return null
    }
    return mergeImmersiveLayoutSignals(layoutFullScreen, immersiveModeEnabled)
}

/**
 * Merges the two independent immersive signals. A [null] signal means its query failed and it must
 * not influence the merged result; the merge is [null] only when both queries failed.
 */
internal fun mergeImmersiveLayoutSignals(
    layoutFullScreen: Boolean?,
    immersiveModeEnabled: Boolean?,
): Boolean? {
    if (layoutFullScreen == null && immersiveModeEnabled == null) return null
    return layoutFullScreen == true || immersiveModeEnabled == true
}

internal data class WindowDecorProbeFailure(val code: Int?, val message: String)

/** Only the structured capability error is permanent; message text is not an error code. */
internal fun isWindowDecorUnsupported(failure: WindowDecorProbeFailure): Boolean =
    failure.code == 801

/** Synchronous window setters must invalidate every active Compose host after succeeding. */
internal object WindowChromeChangeNotifier {
    private val listeners = mutableSetOf<() -> Unit>()

    fun add(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun remove(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun notifyChanged() {
        listeners.toList().forEach { listener ->
            try {
                listener()
            } catch (e: Throwable) {
                kLog.w("WindowChromeChangeNotifier: refresh failed: ${e.message}")
            }
        }
    }
}

@InternalComposeApi
internal object WindowDecorApiSupport {
    private var supported: Boolean? = null
    private var deferredWarningLogged = false
    private var queryWarningLogged = false

    private fun logDeferred(detail: String) {
        val message = "WindowDecorApiSupport: probe deferred: $detail"
        if (!deferredWarningLogged) {
            deferredWarningLogged = true
            kLog.w(message)
        } else {
            kLog.d(message)
        }
    }

    fun logQueryFailure(detail: String) {
        val message = "Window: getWindowDecorVisible failed: $detail"
        if (!queryWarningLogged) {
            queryWarningLogged = true
            kLog.w(message)
        } else {
            kLog.d(message)
        }
    }

    fun isSupported(context: Context): Boolean {
        supported?.let {
            return it
        }
        val failure =
            try {
                probeWindowDecorVisible(context)
            } catch (e: Throwable) {
                logDeferred("exception=${e.message}")
                return false
            }
        if (failure == null) {
            supported = true
            return true
        }
        if (isWindowDecorUnsupported(failure)) {
            supported = false
            kLog.d("WindowDecorApiSupport: window decor APIs not supported on this device")
        } else {
            logDeferred("code=${failure.code} ${failure.message}")
        }
        return false
    }

    /**
     * Returns a structured failure, or null only when the call and exception check both succeed.
     */
    private fun probeWindowDecorVisible(context: Context): WindowDecorProbeFailure? {
        val win =
            context.rawValue
                .asJsObject()["windowStage"]
                .asJsObject()
                .call("getMainWindowSync")
                .asJsObject()
        val func = win["getWindowDecorVisible"]
        return memScoped {
            val result = alloc<napi_valueVar>()
            val status = napi_call_function(JsEnv.env(), win.jsValue, func, 0UL, null, result.ptr)
            val pending = alloc<BooleanVar>()
            val pendingStatus = napi_is_exception_pending(JsEnv.env(), pending.ptr)
            if (pendingStatus != napi_ok) {
                return@memScoped WindowDecorProbeFailure(
                    null,
                    "napiStatus=$status pendingStatus=$pendingStatus",
                )
            }
            if (!pending.value) {
                return@memScoped if (status == napi_ok) null
                else WindowDecorProbeFailure(null, "napiStatus=$status")
            }
            val exceptionResult = alloc<napi_valueVar> { value = null }
            val clearStatus = napi_get_and_clear_last_exception(JsEnv.env(), exceptionResult.ptr)
            val exceptionValue = if (clearStatus == napi_ok) exceptionResult.value else null
            val code =
                try {
                    val codeValue = exceptionValue?.asJsObject()?.get("code")
                    if (clearStatus == napi_ok && JsEnv.isNumber(codeValue)) codeValue.asInt()
                    else null
                } catch (_: Throwable) {
                    null
                }
            val message =
                try {
                    val messageValue = exceptionValue?.asJsObject()?.get("message")
                    when {
                        JsEnv.getType(messageValue) == napi_valuetype.napi_string ->
                            JsEnv.getValueStringUtf8(messageValue)
                        JsEnv.getType(exceptionValue) == napi_valuetype.napi_string ->
                            JsEnv.getValueStringUtf8(exceptionValue)
                        else -> null
                    }
                } catch (_: Throwable) {
                    null
                }
            WindowDecorProbeFailure(
                code,
                message ?: "napiStatus=$status exceptionStatus=$clearStatus",
            )
        }
    }
}

@InternalComposeApi
val LocalWindowDecorManager =
    staticCompositionLocalOf<WindowDecorManager> { error("No WindowDecorManager provided") }

@InternalComposeApi
class WindowDecorManager internal constructor(val owner: ArkUIViewController) {
    private val onWindowChromeChanged: () -> Unit = { refreshWindowChrome() }

    private fun registerMessengerListeners() { // Need to convert owner to
        // InternalArkUIViewController to access messenger
        val internalOwner = owner as? InternalArkUIViewController
        if (internalOwner == null) {
            kLog.e(
                "PlatformInsetsHolder: owner is not InternalArkUIViewController, cannot register messenger listeners"
            )
            return
        }
        internalOwner.onWindowStageEvent {
            windowStatus = getWindowStatus(owner.context)
            kLog.d("WindowDecorManager: windowStatus=$windowStatus")
        }
        internalOwner.messenger.onReceive("compose.ui:WindowInsets.refreshAll") {
            (owner as? ComposeArkUIViewContainer)?.insetsHolder?.refreshCurrentWindowInsets()
            refreshCurrentWindowState()
            ""
        }
        internalOwner.messenger.onReceive("compose.ui:WindowChrome.refresh") {
            refreshWindowChrome()
            ""
        }
    }

    /** Window decoration (title bar) visibility state, used to trigger Compose recomposition */
    var isDecorVisible by
        mutableStateOf(
            if (WindowDecorApiSupport.isSupported(owner.context)) {
                queryWindowDecorVisibleOrNull(owner.context) ?: false
            } else {
                false
            }
        )

    /** Immersive layout state, used to trigger Compose recomposition */
    var isImmersiveLayout by mutableStateOf(isImmersiveLayoutInternal(owner.context))

    /** Window status state, used to trigger Compose recomposition */
    var windowStatus by mutableStateOf(getWindowStatus(owner.context))

    // addObserver may synchronously dispatch onCreate/onResume when the owner is already resumed.
    // Register only after every state property accessed by those callbacks is initialized.
    init {
        owner.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    if (owner is ArkUIViewController) {
                        registerMessengerListeners()
                        WindowChromeChangeNotifier.add(onWindowChromeChanged)
                    }
                }

                override fun onResume(owner: LifecycleOwner) {
                    refreshCurrentWindowState()
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    WindowChromeChangeNotifier.remove(onWindowChromeChanged)
                }
            }
        )
    }

    internal fun refreshCurrentWindowState() {
        if (WindowDecorApiSupport.isSupported(owner.context)) {
            try {
                queryWindowDecorVisibleOrNull(owner.context)?.let { isDecorVisible = it }
            } catch (e: Throwable) {
                kLog.w(
                    "WindowDecorManager: refreshCurrentWindowState isDecorVisible failed: ${e.message}"
                )
            }
        }
        try {
            queryImmersiveLayoutOrNull(owner.context)?.let { isImmersiveLayout = it }
        } catch (e: Throwable) {
            kLog.w(
                "WindowDecorManager: refreshCurrentWindowState isImmersiveLayout failed: ${e.message}"
            )
        }
        kLog.d(
            "WindowDecorManager: refreshCurrentWindowState isDecorVisible=$isDecorVisible, isImmersiveLayout=$isImmersiveLayout"
        )
    }

    private fun refreshWindowChrome() {
        refreshCurrentWindowState()
        try {
            (owner as? ComposeArkUIViewContainer)?.insetsHolder?.refreshWindowChrome()
        } catch (e: Throwable) {
            kLog.w("WindowDecorManager: window chrome insets refresh failed: ${e.message}")
        }
    }

    internal fun refreshImmersiveLayout() {
        try {
            queryImmersiveLayoutOrNull(owner.context)?.let { isImmersiveLayout = it }
        } catch (e: Throwable) {
            kLog.w("WindowDecorManager: refreshImmersiveLayout failed: ${e.message}")
        }
    }
}

@OptIn(InternalComposeApi::class)
internal fun clearNapiException(): String? {
    return memScoped {
        val pending = alloc<BooleanVar>()
        val pendingStatus = napi_is_exception_pending(JsEnv.env(), pending.ptr)
        if (pendingStatus != napi_ok)
            return@memScoped "napi_is_exception_pending failed: $pendingStatus"
        if (!pending.value) return@memScoped null
        val exceptionResult = alloc<napi_valueVar> { value = null }
        val clearStatus = napi_get_and_clear_last_exception(JsEnv.env(), exceptionResult.ptr)
        if (clearStatus != napi_ok)
            return@memScoped "napi_get_and_clear_last_exception failed: $clearStatus"
        val exceptionValue =
            exceptionResult.value ?: return@memScoped "pending JavaScript exception without a value"
        try {
            val exObj = exceptionValue.asJsObject()
            val msgValue = exObj["message"]
            if (msgValue != null) {
                JsEnv.getValueStringUtf8(msgValue)
            } else {
                JsEnv.getValueStringUtf8(exceptionValue)
            }
        } catch (_: Exception) {
            null
        } ?: "pending JavaScript exception"
    }
}
