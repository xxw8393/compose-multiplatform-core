/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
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
import androidx.compose.ui.napi.asBoolean
import androidx.compose.ui.napi.asInt
import androidx.compose.ui.napi.asJsObject
import androidx.compose.ui.platform.Context
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toCValues
import kotlinx.cinterop.value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_get_and_clear_last_exception
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ok
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valueVar
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_call_function

/**
 * Set whether the layout of the application's main window or sub-window is immersive layout (HarmonyOS implementation)
 *
 * @param context Current ArkUI context
 * @param isLayoutFullScreen Whether the window layout is immersive layout
 * Supported devices: Phones, MatePad Pro, Emulators.
 */
@OptIn(InternalComposeApi::class)
fun setWindowLayoutFullScreen(context: Context, isLayoutFullScreen: Boolean) {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["setWindowLayoutFullScreen"]
    memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            1UL,
            arrayOf(JsEnv.getBoolean(isLayoutFullScreen)).toCValues(),
            result.ptr
        )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.e("Window: setWindowLayoutFullScreen - NAPI call failed: $errMsg")
        }
    }
}

/**
 * Composable convenience wrapper for [setWindowLayoutFullScreen].
 * Uses [LocalContext] to obtain the current ArkUI context.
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
 * @return true if the current window is in immersive layout state
 * Supported devices: Phones, MatePad Pro, Emulators.
 */
@OptIn(InternalComposeApi::class)
fun isImmersiveLayout(context: Context): Boolean {
    return isImmersiveLayoutInternal(context)
}

/**
 * Composable convenience wrapper for [isImmersiveLayout].
 *
 * The returned value is backed by [LocalWindowDecorManager], so changes notified
 * from the ArkUI window layer can trigger recomposition.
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
 * @return Current window mode
 * Supported devices: Phones, MatePad Pro, MateBook Pro 2in1 and Emulators.
 */
@OptIn(InternalComposeApi::class)
fun getWindowStatus(context: Context): WindowStatusType {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["getWindowStatus"]
    return memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            0UL,
            null,
            result.ptr
        )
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

/**
 * Composable convenience wrapper for [getWindowStatus].
 */
@OptIn(InternalComposeApi::class)
@Composable
fun getWindowStatus(): WindowStatusType {
    return LocalWindowDecorManager.current.windowStatus
}

/**
 * Set window system bar properties (HarmonyOS implementation)
 *
 * @param context Current ArkUI context
 * @param properties System bar properties
 * Supported devices: Phones, MatePad Pro and Emulators.
 */
@OptIn(InternalComposeApi::class)
fun setWindowSystemBarProperties(context: Context, properties: SystemBarProperties) {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["setWindowSystemBarProperties"]
    val propertiesObj = JsEnv.createObject()
    properties.statusBarColor?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("statusBarColor"), JsEnv.createStringUtf8(it))
    }
    properties.isStatusBarLightIcon?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("isStatusBarLightIcon"), JsEnv.getBoolean(it))
    }
    properties.statusBarContentColor?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("statusBarContentColor"), JsEnv.createStringUtf8(it))
    }
    properties.navigationBarColor?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("navigationBarColor"), JsEnv.createStringUtf8(it))
    }
    properties.isNavigationBarLightIcon?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("isNavigationBarLightIcon"), JsEnv.getBoolean(it))
    }
    properties.navigationBarContentColor?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("navigationBarContentColor"), JsEnv.createStringUtf8(it))
    }
    properties.enableStatusBarAnimation?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("enableStatusBarAnimation"), JsEnv.getBoolean(it))
    }
    properties.enableNavigationBarAnimation?.let {
        JsEnv.setProperty(propertiesObj, JsEnv.createStringUtf8("enableNavigationBarAnimation"), JsEnv.getBoolean(it))
    }
    memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            1UL,
            arrayOf(propertiesObj).toCValues(),
            result.ptr
        )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.e("Window: setWindowSystemBarProperties - NAPI call failed: $errMsg")
        }
    }
}

/**
 * Composable convenience wrapper for [setWindowSystemBarProperties].
 */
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
 * @param enabled Whether to enable
 * Supported devices: Phones, MatePad Pro and Emulators.
 */
@OptIn(InternalComposeApi::class)
fun setSpecificSystemBarEnabled(context: Context, type: SystemBarType, enabled: Boolean) {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["setSpecificSystemBarEnabled"]
    memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            2UL,
            arrayOf(JsEnv.createStringUtf8(type.value), JsEnv.getBoolean(enabled)).toCValues(),
            result.ptr
        )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.e("Window: setSpecificSystemBarEnabled - NAPI call failed, type=$type: $errMsg")
        }
    }
}

/**
 * Composable convenience wrapper for [setSpecificSystemBarEnabled].
 */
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
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["setWindowDecorVisible"]
    memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            1UL,
            arrayOf(JsEnv.getBoolean(visible)).toCValues(),
            result.ptr
        )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.w("Window: setWindowDecorVisible - not supported on this device: $errMsg")
        }
    }
}

@OptIn(InternalComposeApi::class)
@Composable
fun setWindowDecorVisible(visible: Boolean) {
    setWindowDecorVisible(LocalContext.current, visible)
}

@OptIn(InternalComposeApi::class)
fun getWindowDecorHeight(context: Context): Int {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["getWindowDecorHeight"]
    return memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            0UL,
            null,
            result.ptr
        )
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            kLog.w("Window: getWindowDecorHeight - not supported on this device: status=$status err=$errMsg")
            0
        } else {
            JsEnv.getValueInt32(result.value) ?: 0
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
    isCloseButtonVisible: Boolean
): Boolean {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["setWindowTitleButtonVisible"]
    return memScoped {
        val maximizeValue = JsEnv.getBoolean(isMaximizeButtonVisible)
        val minimizeValue = JsEnv.getBoolean(isMinimizeButtonVisible)
        val closeValue = JsEnv.getBoolean(isCloseButtonVisible)
        val args = arrayOf(maximizeValue, minimizeValue, closeValue)
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            3UL,
            args.toCValues(),
            result.ptr
        )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.w("Window: setWindowTitleButtonVisible - not supported on this device: $errMsg")
            false
        } else {
            JsEnv.getValueBool(result.value) ?: false
        }
    }
}

@OptIn(InternalComposeApi::class)
@Composable
fun setWindowTitleButtonVisible(
    isMaximizeButtonVisible: Boolean,
    isMinimizeButtonVisible: Boolean,
    isCloseButtonVisible: Boolean
): Boolean {
    return setWindowTitleButtonVisible(LocalContext.current, isMaximizeButtonVisible, isMinimizeButtonVisible, isCloseButtonVisible)
}

@OptIn(InternalComposeApi::class)
fun getTitleButtonRect(context: Context): TitleButtonRect {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["getTitleButtonRect"]
    return memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            0UL,
            null,
            result.ptr
        )
        if (status != napi_ok) {
            val errMsg = clearNapiException()
            kLog.w("Window: getTitleButtonRect - not supported on this device: $errMsg")
            TitleButtonRect.Zero
        } else {
            try {
                val rectObj = result.value.asJsObject()
                TitleButtonRect(
                    left = rectObj["left"].asInt() ?: 0,
                    top = rectObj["top"].asInt() ?: 0,
                    width = rectObj["width"].asInt() ?: 0,
                    height = rectObj["height"].asInt() ?: 0,
                )
            } catch (e: Exception) {
                kLog.e("Window: getTitleButtonRect - exception parsing result: ${e.message}")
                TitleButtonRect.Zero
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
 * This interface is only effective in free window mode on 2-in-1 devices or tablets; calling on phone devices will throw error code 801.
 * Uses [napi_get_and_clear_last_exception] to catch and clear JS-side exceptions to avoid crashes,
 * returns false in case of exceptions.
 *
 * @param context Current ArkUI context
 * @return Returns true when title bar is visible, false on unsupported devices or call failure
 */
@InternalComposeApi
fun getWindowDecorVisibleInternal(context: Context): Boolean {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["getWindowDecorVisible"]
    return memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            0UL,
            null,
            result.ptr
        )
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            kLog.w("Window: getWindowDecorVisible - not supported on this device: status=$status err=$errMsg")
            false
        } else {
            JsEnv.getValueBool(result.value) ?: false
        }
    }
}

/**
 * Query whether the current window is in immersive layout state (HarmonyOS implementation)
 *
 * This interface is only effective in free window mode on 2-in-1 devices or tablets; calling on phone devices will throw error code 801.
 * Uses [napi_get_and_clear_last_exception] to catch and clear JS-side exceptions to avoid crashes,
 * returns false in case of exceptions.
 *
 * @return true indicates the current window is in immersive layout state, false indicates not in immersive layout state
 */
@InternalComposeApi
fun isImmersiveLayoutInternal(context: Context): Boolean {
    val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
        .call("getMainWindowSync").asJsObject()
    val func = win["getImmersiveModeEnabledState"]
    val primary: Boolean? = memScoped {
        val result = alloc<napi_valueVar>()
        val status = napi_call_function(
            JsEnv.env(),
            win.jsValue,
            func,
            0UL,
            null,
            result.ptr
        )
        val errMsg = clearNapiException()
        if (status != napi_ok || errMsg != null) {
            kLog.w("Window: getImmersiveModeEnabledState - NAPI call failed: status=$status err=$errMsg, fallback to isLayoutFullScreen")
            null
        } else {
            JsEnv.getValueBool(result.value)
        }
    }
    if (primary != null) {
        return primary
    }
    return try {
        win.call("getWindowProperties").asJsObject()["isLayoutFullScreen"].asBoolean() ?: false
    } catch (e: Throwable) {
        kLog.w("Window: isLayoutFullScreen fallback failed: ${e.message}")
        false
    }
}

@InternalComposeApi
internal object WindowDecorApiSupport {
    private var supported: Boolean? = null

    fun isSupported(context: Context): Boolean {
        supported?.let { return it }
        val errMsg = probeWindowDecorVisible(context)
        val isSupported = errMsg == null
        supported = isSupported
        if (!isSupported) {
            kLog.d("WindowDecorApiSupport: window decor APIs not supported on this device")
        }
        return isSupported
    }

    /** Returns error message if unsupported, null if supported. */
    private fun probeWindowDecorVisible(context: Context): String? {
        val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
            .call("getMainWindowSync").asJsObject()
        val func = win["getWindowDecorVisible"]
        return memScoped {
            val result = alloc<napi_valueVar>()
            val status = napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                0UL,
                null,
                result.ptr
            )
            clearNapiException().let { pending ->
                when {
                    status != napi_ok -> pending ?: "napi_call_function failed: $status"
                    pending != null -> pending
                    else -> null
                }
            }
        }
    }
}

@InternalComposeApi
val LocalWindowDecorManager = staticCompositionLocalOf<WindowDecorManager> {
    error("No WindowDecorManager provided")
}

@InternalComposeApi
class WindowDecorManager internal constructor(val owner: ArkUIViewController){
    init {
        owner.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    if (owner is ArkUIViewController) {
                        registerMessengerListeners()
                    }
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    // Clean up resources (if needed)
                }
            }
        )
    }
    private fun registerMessengerListeners() {        // Need to convert owner to InternalArkUIViewController to access messenger
        val internalOwner = owner as? InternalArkUIViewController
        if (internalOwner == null) {
            kLog.e("PlatformInsetsHolder: owner is not InternalArkUIViewController, cannot register messenger listeners")
            return
        }
        internalOwner.onWindowStageEvent {
            windowStatus = getWindowStatus(owner.context)
            kLog.d("WindowDecorManager: windowStatus=$windowStatus")
        }
        internalOwner.messenger.onReceive("compose.ui:WindowInsets.refreshAll") {
            if (WindowDecorApiSupport.isSupported(owner.context)) {
                try {
                    isDecorVisible = getWindowDecorVisibleInternal(owner.context)
                } catch (e: Throwable) {
                    kLog.w("WindowDecorManager: refreshAll isDecorVisible failed: ${e.message}")
                }
            }
            try {
                isImmersiveLayout = isImmersiveLayoutInternal(owner.context)
            } catch (e: Throwable) {
                kLog.w("WindowDecorManager: refreshAll isImmersiveLayout failed: ${e.message}")
            }
            kLog.d("WindowDecorManager: refreshAll isDecorVisible=$isDecorVisible, isImmersiveLayout=$isImmersiveLayout")
            ""
        }
    }

    /** Window decoration (title bar) visibility state, used to trigger Compose recomposition */
    var isDecorVisible by mutableStateOf(
        if (WindowDecorApiSupport.isSupported(owner.context)) {
            getWindowDecorVisibleInternal(owner.context)
        } else {
            false
        }
    )

    /** Immersive layout state, used to trigger Compose recomposition */
    var isImmersiveLayout by mutableStateOf(isImmersiveLayoutInternal(owner.context))

    /** Window status state, used to trigger Compose recomposition */
    var windowStatus by mutableStateOf(getWindowStatus(owner.context))

    internal fun refreshAfterDensityChange() {
        if (WindowDecorApiSupport.isSupported(owner.context)) {
            try {
                isDecorVisible = getWindowDecorVisibleInternal(owner.context)
            } catch (e: Throwable) {
                kLog.w("WindowDecorManager: refreshAfterDensityChange isDecorVisible failed: ${e.message}")
            }
        }
        try {
            isImmersiveLayout = isImmersiveLayoutInternal(owner.context)
        } catch (e: Throwable) {
            kLog.w("WindowDecorManager: refreshAfterDensityChange isImmersiveLayout failed: ${e.message}")
        }
        kLog.d("WindowDecorManager: refreshAfterDensityChange isDecorVisible=$isDecorVisible, isImmersiveLayout=$isImmersiveLayout")
    }

    internal fun refreshImmersiveLayout() {
        try {
            isImmersiveLayout = isImmersiveLayoutInternal(owner.context)
        } catch (e: Throwable) {
            kLog.w("WindowDecorManager: refreshImmersiveLayout failed: ${e.message}")
        }
    }

}

@OptIn(InternalComposeApi::class)
internal fun clearNapiException(): String? {
    return memScoped {
        val exceptionResult = alloc<napi_valueVar>()
        napi_get_and_clear_last_exception(JsEnv.env(), exceptionResult.ptr)
        val exceptionValue = exceptionResult.value
        if (exceptionValue == null) return null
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
        }
    }
}
