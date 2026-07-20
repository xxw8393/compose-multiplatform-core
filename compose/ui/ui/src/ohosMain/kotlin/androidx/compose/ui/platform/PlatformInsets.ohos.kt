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

@file:OptIn(
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class
)
package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.napi.asBoolean
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsFunction
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.asInt
import androidx.compose.ui.napi.asJsObject
import androidx.compose.ui.napi.jsFunction
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toCValues
import kotlinx.cinterop.value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_call_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ok
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valueVar
import androidx.compose.ui.platform.AvoidAreaType.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.compose.ui.window.clearNapiException
import androidx.compose.ui.window.getWindowDecorHeight
import androidx.compose.ui.window.getTitleButtonRect

/**
 * Composition local for SafeArea of ComposeUIViewController
 *
 * Provides safe area insets (status bar + navigation bar) for the current window.
 * The value is derived from LocalPlatformInsetsHolder in ComposeArkUIViewContainer.
 */
@InternalComposeApi
val LocalSafeArea: ProvidableCompositionLocal<PlatformInsets> = compositionLocalOf {
    PlatformInsets.Zero
}

/**
 * Composition local for layoutMargins of ComposeUIViewController.
 *
 * On HarmonyOS, layout margins are always Zero as the platform does not have
 * a layout margins concept. This CompositionLocal is retained for API consistency
 * with the UIKit platform and for use by SafeAreaInsetsConfig.excludeInsets.
 */
@InternalComposeApi
val LocalLayoutMargins: ProvidableCompositionLocal<PlatformInsets> = staticCompositionLocalOf {
    PlatformInsets.Zero
}

@InternalComposeApi
val LocalPlatformInsetsHolder = staticCompositionLocalOf<PlatformInsetsHolder> {
    error("No PlatformInsetsHolder provided")
}

@InternalComposeUiApi
internal class OhosPlatformWindowInsets(
    private val holder: PlatformInsetsHolder,
    private val excludedSafeInsets: Boolean = false,
    private val excludedIme: Boolean = false,
) : PlatformWindowInsets {
    private val statusBarInsets = dynamicInsets(excludedSafeInsets) { statusBars }
    private val navigationBarInsets = dynamicInsets(excludedSafeInsets) { navigationBars }

    override val displayCutout = dynamicInsets(excludedSafeInsets) { displayCutout }
    override val ime = dynamicInsets(excludedIme) { ime }
    override val navigationBars: PlatformInsets = navigationBarInsets
    override val statusBars: PlatformInsets = statusBarInsets
    override val systemBars: PlatformInsets = statusBarInsets.union(navigationBarInsets)
    override val systemGestures = dynamicInsets(excludedSafeInsets) { systemGestures }
    override val tappableElement: PlatformInsets = navigationBarInsets

    override fun excluding(safeInsets: Boolean, ime: Boolean): PlatformWindowInsets {
        val nextExcludedSafeInsets = excludedSafeInsets || safeInsets
        val nextExcludedIme = excludedIme || ime
        if (
            nextExcludedSafeInsets == excludedSafeInsets &&
            nextExcludedIme == excludedIme
        ) {
            return this
        }
        return OhosPlatformWindowInsets(
            holder = holder,
            excludedSafeInsets = nextExcludedSafeInsets,
            excludedIme = nextExcludedIme,
        )
    }

    private fun dynamicInsets(
        excluded: Boolean,
        values: PlatformInsetsHolder.() -> PlatformInsetsValues,
    ): PlatformInsets = if (excluded) {
        PlatformInsets.Zero
    } else {
        PlatformInsets(
            getLeft = { holder.values().left },
            getTop = { holder.values().top },
            getRight = { holder.values().right },
            getBottom = { holder.values().bottom },
        )
    }
}

@InternalComposeApi
class PlatformInsetsHolder internal constructor(private val owner: ArkUIViewController) {

    val containerSize: IntSize
        get() = currentContainerSize()

    var statusBarArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_SYSTEM))
        private set
    val statusBars: PlatformInsetsValues
        get() = platformInsets(TYPE_SYSTEM, statusBarArea, containerSize.width, containerSize.height)

    var navigationBarArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_NAVIGATION_INDICATOR))
        private set
    val navigationBars: PlatformInsetsValues
        get() = platformInsets(TYPE_NAVIGATION_INDICATOR, navigationBarArea, containerSize.width, containerSize.height)

    var displayCutoutArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_CUTOUT))
        private set
    val displayCutout: PlatformInsetsValues
        get() = platformInsets(TYPE_CUTOUT, displayCutoutArea, containerSize.width, containerSize.height)

    var keyboardArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_KEYBOARD))
        private set
    val ime: PlatformInsetsValues
        get() = platformInsets(TYPE_KEYBOARD, keyboardArea, containerSize.width, containerSize.height)

    var systemGestureArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_SYSTEM_GESTURE))
        private set
    val systemGestures: PlatformInsetsValues
        get() = platformInsets(TYPE_SYSTEM_GESTURE, systemGestureArea, containerSize.width, containerSize.height)

    var windowDecor by mutableStateOf(initWindowDecorInsets(owner.context))
    var windowTitleButton by mutableStateOf(initWindowTitleButtonInsets(owner.context))

    private var callback: JsFunction<PlatformInsetsHolder, Unit>? = null
    private var titleButtonRectCallback: JsFunction<PlatformInsetsHolder, Unit>? = null

    init {
        owner.lifecycle.addObserver(
            object : DefaultLifecycleObserver{
                override fun onCreate(owner: LifecycleOwner) {
                    if (owner is ArkUIViewController) {
                        bindListener(owner.context)
                        registerMessengerListeners()
                        bindTitleButtonRectListener(owner.context)
                    }
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    if (owner is ArkUIViewController) {
                        unbindListener(owner.context)
                        unbindTitleButtonRectListener(owner.context)
                    }
                }
            }
        )
    }

    private fun registerMessengerListeners() {
        val internalOwner = owner as? InternalArkUIViewController
        if (internalOwner == null) {
            kLog.e("PlatformInsetsHolder: owner is not InternalArkUIViewController, cannot register messenger listeners")
            return
        }

        internalOwner.messenger.onReceive("compose.ui:WindowInsets.refreshAll") {
            windowDecor = initWindowDecorInsets(owner.context)
            windowTitleButton = initWindowTitleButtonInsets(owner.context)
            ""
        }
    }

    private fun bindListener(context: Context) {

        if (callback != null) {
            unbindListener(context)
        }

        val callback = jsFunction(this) { data: JsObject? ->

            data ?: return@jsFunction

            val typeValue = data["type"].asInt() ?: return@jsFunction
            val type = avoidAreaTypeOrNull(typeValue)
                ?: run {
                    reportUnknownAvoidAreaType(typeValue)
                    return@jsFunction
                }

            val area = platformAvoidArea(data["area"].asJsObject())
            when (type) {
                TYPE_SYSTEM -> statusBarArea = area
                TYPE_CUTOUT -> displayCutoutArea = area
                TYPE_SYSTEM_GESTURE -> systemGestureArea = area
                TYPE_KEYBOARD -> keyboardArea = area
                TYPE_NAVIGATION_INDICATOR -> navigationBarArea = area
            }
        }

        context.rawValue.asJsObject()
            .get("windowStage").asJsObject()
            .call("getMainWindowSync").asJsObject()
            .call("on", JsEnv.createStringUtf8("avoidAreaChange"), callback.jsValue)

        this.callback = callback
    }

    private fun unbindListener(context: Context) {

        val callback = callback ?: return

        context.rawValue.asJsObject()
            .get("windowStage").asJsObject()
            .call("getMainWindowSync").asJsObject()
            .call("off", JsEnv.createStringUtf8("avoidAreaChange"), callback.jsValue)

        callback.dispose()
        this.callback = null
    }

    private fun currentContainerSize(): IntSize =
        (owner as? ComposeArkUIViewContainer)?.windowContext?.windowInfo?.containerSize ?: IntSize.Zero

    private fun initAvoidAreaValue(context: Context, type: AvoidAreaType): PlatformAvoidArea {
        val avoidArea = context.rawValue.asJsObject()
            .get("windowStage").asJsObject()
            .call("getMainWindowSync").asJsObject()
            .call("getWindowAvoidArea", JsEnv.createInt32(type.platformValue)).asJsObject()
        return platformAvoidArea(avoidArea)
    }

    private fun platformAvoidArea(area: JsObject): PlatformAvoidArea =
        PlatformAvoidArea(
            visible = area["visible"].asBoolean() ?: false,
            topRect = platformAvoidRect(area["topRect"].asJsObject()),
            leftRect = platformAvoidRect(area["leftRect"].asJsObject()),
            rightRect = platformAvoidRect(area["rightRect"].asJsObject()),
            bottomRect = platformAvoidRect(area["bottomRect"].asJsObject())
        )

    private fun platformAvoidRect(rect: JsObject): PlatformAvoidRect =
        PlatformAvoidRect(
            left = rect["left"].asInt() ?: 0,
            top = rect["top"].asInt() ?: 0,
            width = rect["width"].asInt() ?: 0,
            height = rect["height"].asInt() ?: 0
        )

    private fun platformInsets(
        type: AvoidAreaType,
        area: PlatformAvoidArea,
        containerWidth: Int,
        containerHeight: Int
    ): PlatformInsetsValues =
        PlatformInsetsValues(
            left = insetOrZero(area.leftRect.width) { area.leftRect.right },
            top = insetOrZero(area.topRect.height) { area.topRect.bottom },
            right = insetOrZero(area.rightRect.width) { containerWidth - area.rightRect.left },
            bottom = bottomInset(type, area.bottomRect, containerHeight)
        )

    private inline fun insetOrZero(size: Int, value: () -> Int): Int =
        if (size > 0) value().coerceAtLeast(0) else 0

    private fun bottomInset(
        type: AvoidAreaType,
        rect: PlatformAvoidRect,
        containerHeight: Int
    ): Int =
        insetOrZero(rect.height) {
            if (type == TYPE_NAVIGATION_INDICATOR) {
                rect.height
            } else {
                containerHeight - rect.top
            }
        }

    private fun avoidAreaTypeOrNull(typeValue: Int): AvoidAreaType? =
        when (typeValue) {
            TYPE_SYSTEM.platformValue -> TYPE_SYSTEM
            TYPE_CUTOUT.platformValue -> TYPE_CUTOUT
            TYPE_SYSTEM_GESTURE.platformValue -> TYPE_SYSTEM_GESTURE
            TYPE_KEYBOARD.platformValue -> TYPE_KEYBOARD
            TYPE_NAVIGATION_INDICATOR.platformValue -> TYPE_NAVIGATION_INDICATOR
            else -> null
        }

    private fun reportUnknownAvoidAreaType(typeValue: Int) {
        kLog.e(
            "PlatformInsetsHolder: unsupported avoidAreaChange type=$typeValue, " +
                "supported=${AvoidAreaType.entries.joinToString { "${it.name}=${it.platformValue}" }}. " +
                "Ignoring this event to keep the application running."
        )
    }

    /**
     * Enable listening for changes in the rectangular area of minimize, maximize, and close buttons on the window title bar.
     *
     * Effective for window forms with title bar and three-button area.
     * If using Stage model, this interface needs to be used after loadContent() or setUIContent() takes effect.
     *
     * Corresponds to HarmonyOS API: window.on('windowTitleButtonRectChange')
     *
     * @param context Application context
     */
    private fun bindTitleButtonRectListener(context: Context) {
        if (titleButtonRectCallback != null) {
            unbindTitleButtonRectListener(context)
        }

        val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
            .call("getMainWindowSync").asJsObject()
        val func = win["on"]
        val callback = jsFunction(this) { rectData: JsObject? ->
            if (rectData == null) return@jsFunction
            try {
                val widthVp = rectData["width"].asInt() ?: 0
                val heightVp = rectData["height"].asInt() ?: 0
                val density = currentDensity()
                windowTitleButton = PlatformInsetsValues(
                    0,
                    (heightVp * density).toInt(),
                    (widthVp * density).toInt(),
                    0
                )
            } catch (_: Exception) {
                // Swallow parsing errors
            }
        }
        memScoped {
            val result = alloc<napi_valueVar>()
            val status = napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                2UL,
                arrayOf(
                    JsEnv.createStringUtf8("windowTitleButtonRectChange"),
                    callback.jsValue
                ).toCValues(),
                result.ptr
            )
            if (status != napi_ok) {
                val errMsg = clearNapiException()
                kLog.w("PlatformInsetsHolder: bindTitleButtonRectListener - not supported: $errMsg")
                callback.dispose()
            } else {
                titleButtonRectCallback = callback
            }
        }
    }

    /**
     * Disable listening for changes in the rectangular area of minimize, maximize, and close buttons on the window title bar.
     *
     * Effective for window forms with title bar and three-button area.
     * If using Stage model, this interface needs to be used after loadContent() or setUIContent() takes effect.
     *
     * Corresponds to HarmonyOS API: window.off('windowTitleButtonRectChange')
     *
     * @param context Application context
     */
    private fun unbindTitleButtonRectListener(context: Context) {
        val callback = titleButtonRectCallback
        if (callback == null) return

        val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
            .call("getMainWindowSync").asJsObject()
        val func = win["off"]
        memScoped {
            val result = alloc<napi_valueVar>()
            val status = napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                2UL,
                arrayOf(
                    JsEnv.createStringUtf8("windowTitleButtonRectChange"),
                    callback.jsValue
                ).toCValues(),
                result.ptr
            )
            if (status != napi_ok) {
                clearNapiException()
            }
        }
        callback.dispose()
        this.titleButtonRectCallback = null
    }

    /**
     * Initialize free window Decor avoidance information.
     * If getWindowDecorVisible returns true, then top = getWindowDecorHeight(), otherwise 0.
     */
    private fun initWindowDecorInsets(context: Context): PlatformInsetsValues {
        val decorHeightVp = getWindowDecorHeight(context)
        val decorHeightPx = (decorHeightVp * currentDensity()).toInt()
        return PlatformInsetsValues(left = 0, top = decorHeightPx, right = 0, bottom = 0)
    }

    private fun initWindowTitleButtonInsets(context: Context): PlatformInsetsValues {
        val rect = getTitleButtonRect(context)
        val density = currentDensity()
        val heightPx = (rect.height * density).toInt()
        val widthPx = (rect.width * density).toInt()
        return PlatformInsetsValues(left = 0, top = heightPx, right = widthPx, bottom = 0)
    }

    private fun currentDensity(): Float =
        (owner as? InternalArkUIViewController)?.density ?: 1f

    companion object {
        @Composable
        fun current(): PlatformInsetsHolder {
            return LocalPlatformInsetsHolder.current
        }

    }
}

@InternalComposeApi
@Immutable
class PlatformInsetsValues(val left: Int, val top: Int, val right: Int, val bottom: Int) {

    companion object {
        val Zero = PlatformInsetsValues(0, 0, 0, 0)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is PlatformInsetsValues) {
            return false
        }

        return left == other.left &&
            top == other.top &&
            right == other.right &&
            bottom == other.bottom
    }

    override fun hashCode(): Int {
        var result = left
        result = 31 * result + top
        result = 31 * result + right
        result = 31 * result + bottom
        return result
    }

    override fun toString(): String =
        "PlatformInsetsValues(left=$left, top=$top, right=$right, bottom=$bottom)"
}

@InternalComposeApi
@Immutable
class PlatformAvoidRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height

    companion object {
        val Zero = PlatformAvoidRect(0, 0, 0, 0)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is PlatformAvoidRect) {
            return false
        }

        return left == other.left &&
            top == other.top &&
            width == other.width &&
            height == other.height
    }

    override fun hashCode(): Int {
        var result = left
        result = 31 * result + top
        result = 31 * result + width
        result = 31 * result + height
        return result
    }

    override fun toString(): String =
        "PlatformAvoidRect(left=$left, top=$top, width=$width, height=$height)"
}

@InternalComposeApi
@Immutable
class PlatformAvoidArea(
    val visible: Boolean,
    val topRect: PlatformAvoidRect,
    val leftRect: PlatformAvoidRect,
    val rightRect: PlatformAvoidRect,
    val bottomRect: PlatformAvoidRect
) {
    companion object {
        val Zero = PlatformAvoidArea(
            visible = false,
            topRect = PlatformAvoidRect.Zero,
            leftRect = PlatformAvoidRect.Zero,
            rightRect = PlatformAvoidRect.Zero,
            bottomRect = PlatformAvoidRect.Zero
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is PlatformAvoidArea) {
            return false
        }

        return visible == other.visible &&
            topRect == other.topRect &&
            leftRect == other.leftRect &&
            rightRect == other.rightRect &&
            bottomRect == other.bottomRect
    }

    override fun hashCode(): Int {
        var result = visible.hashCode()
        result = 31 * result + topRect.hashCode()
        result = 31 * result + leftRect.hashCode()
        result = 31 * result + rightRect.hashCode()
        result = 31 * result + bottomRect.hashCode()
        return result
    }

    override fun toString(): String =
        "PlatformAvoidArea(visible=$visible, topRect=$topRect, leftRect=$leftRect, " +
            "rightRect=$rightRect, bottomRect=$bottomRect)"
}

private enum class AvoidAreaType(val platformValue: Int) {
    TYPE_SYSTEM(0), // actually is statusBars
    TYPE_CUTOUT(1),
    TYPE_SYSTEM_GESTURE(2),
    TYPE_KEYBOARD(3),
    TYPE_NAVIGATION_INDICATOR(4)
}
