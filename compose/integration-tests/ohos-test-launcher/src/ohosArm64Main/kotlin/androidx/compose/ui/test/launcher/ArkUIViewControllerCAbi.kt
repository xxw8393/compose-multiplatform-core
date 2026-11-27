/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:Suppress("OPT_IN_USAGE_ERROR", "OPT_IN_USAGE")
@file:OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)

package androidx.compose.ui.test.launcher

import androidx.compose.ui.arkui._ArkUIViewController_aboutToAppear
import androidx.compose.ui.arkui._ArkUIViewController_aboutToDisappear
import androidx.compose.ui.arkui._ArkUIViewController_acquireLifecycleLimit
import androidx.compose.ui.arkui._ArkUIViewController_cancelSyncRefresh
import androidx.compose.ui.arkui._ArkUIViewController_consumeOuterScroll
import androidx.compose.ui.arkui._ArkUIViewController_dispatchComposeKeyEvent
import androidx.compose.ui.arkui._ArkUIViewController_dispatchComposeMouseEvent
import androidx.compose.ui.arkui._ArkUIViewController_dispatchComposePinchEvent
import androidx.compose.ui.arkui._ArkUIViewController_dispatchHoverEvent
import androidx.compose.ui.arkui._ArkUIViewController_dispatchMouseEvent
import androidx.compose.ui.arkui._ArkUIViewController_dispatchTouchEvent
import androidx.compose.ui.arkui._ArkUIViewController_disposeOnDetach
import androidx.compose.ui.arkui._ArkUIViewController_draw
import androidx.compose.ui.arkui._ArkUIViewController_findNodeIdAt
import androidx.compose.ui.arkui._ArkUIViewController_getId
import androidx.compose.ui.arkui._ArkUIViewController_getJsNode
import androidx.compose.ui.arkui._ArkUIViewController_getXComponentRender
import androidx.compose.ui.arkui._ArkUIViewController_initFusionRendererNodeImpl
import androidx.compose.ui.arkui._ArkUIViewController_keyboardWillHide
import androidx.compose.ui.arkui._ArkUIViewController_keyboardWillShow
import androidx.compose.ui.arkui._ArkUIViewController_onBackPress
import androidx.compose.ui.arkui._ArkUIViewController_onConfigurationUpdate
import androidx.compose.ui.arkui._ArkUIViewController_onFinalize
import androidx.compose.ui.arkui._ArkUIViewController_onFocusEvent
import androidx.compose.ui.arkui._ArkUIViewController_onFrame
import androidx.compose.ui.arkui._ArkUIViewController_onIdle
import androidx.compose.ui.arkui._ArkUIViewController_onKeyEvent
import androidx.compose.ui.arkui._ArkUIViewController_onPageHide
import androidx.compose.ui.arkui._ArkUIViewController_onPageShow
import androidx.compose.ui.arkui._ArkUIViewController_onSurfaceChanged
import androidx.compose.ui.arkui._ArkUIViewController_onSurfaceCreated
import androidx.compose.ui.arkui._ArkUIViewController_onSurfaceDestroyed
import androidx.compose.ui.arkui._ArkUIViewController_onSurfaceHide
import androidx.compose.ui.arkui._ArkUIViewController_onSurfaceShow
import androidx.compose.ui.arkui._ArkUIViewController_releaseLifecycleLimit
import androidx.compose.ui.arkui._ArkUIViewController_requestSyncRefresh
import androidx.compose.ui.arkui._ArkUIViewController_sendMessage
import androidx.compose.ui.arkui._ArkUIViewController_setContext
import androidx.compose.ui.arkui._ArkUIViewController_setEnv
import androidx.compose.ui.arkui._ArkUIViewController_setFusionRendererRootNode
import androidx.compose.ui.arkui._ArkUIViewController_setId
import androidx.compose.ui.arkui._ArkUIViewController_setLocaleAndStringProvider
import androidx.compose.ui.arkui._ArkUIViewController_setMessenger
import androidx.compose.ui.arkui._ArkUIViewController_setNestedScrollInterop
import androidx.compose.ui.arkui._ArkUIViewController_setParentScrollBridge
import androidx.compose.ui.arkui._ArkUIViewController_setRendererBackendId
import androidx.compose.ui.arkui._ArkUIViewController_setRootView
import androidx.compose.ui.arkui._ArkUIViewController_setUIContext
import androidx.compose.ui.arkui._ArkUIViewController_setXComponentRender
import androidx.compose.ui.arkui._InitJsRenderNodeContext
import kotlin.experimental.ExperimentalNativeApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

@CName("androidx_compose_ui_arkui_ArkUIViewController_setId")
fun exportArkUIViewControllerSetId(controllerRef: COpaquePointer, id: String) =
    _ArkUIViewController_setId(controllerRef, id)

@CName("androidx_compose_ui_arkui_ArkUIViewController_getId")
fun exportArkUIViewControllerGetId(controllerRef: COpaquePointer): String? =
    _ArkUIViewController_getId(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setEnv")
fun exportArkUIViewControllerSetEnv(controllerRef: COpaquePointer, env: napi_env) =
    _ArkUIViewController_setEnv(controllerRef, env)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setRendererBackendId")
fun exportArkUIViewControllerSetRendererBackendId(controllerRef: COpaquePointer, backendId: Int) =
    _ArkUIViewController_setRendererBackendId(controllerRef, backendId)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setContext")
fun exportArkUIViewControllerSetContext(controllerRef: COpaquePointer, context: napi_value) =
    _ArkUIViewController_setContext(controllerRef, context)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setUIContext")
fun exportArkUIViewControllerSetUIContext(controllerRef: COpaquePointer, uiContext: napi_value) =
    _ArkUIViewController_setUIContext(controllerRef, uiContext)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setMessenger")
fun exportArkUIViewControllerSetMessenger(controllerRef: COpaquePointer, messenger: napi_value) =
    _ArkUIViewController_setMessenger(controllerRef, messenger)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setLocaleAndStringProvider")
fun exportArkUIViewControllerSetLocaleAndStringProvider(
    controllerRef: COpaquePointer,
    provider: napi_value,
) = _ArkUIViewController_setLocaleAndStringProvider(controllerRef, provider)

@CName("androidx_compose_ui_arkui_ArkUIViewController_sendMessage")
fun exportArkUIViewControllerSendMessage(
    controllerRef: COpaquePointer,
    type: String,
    message: String,
): String? = _ArkUIViewController_sendMessage(controllerRef, type, message)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setXComponentRender")
fun exportArkUIViewControllerSetXComponentRender(
    controllerRef: COpaquePointer,
    render: COpaquePointer,
) = _ArkUIViewController_setXComponentRender(controllerRef, render)

@CName("androidx_compose_ui_arkui_ArkUIViewController_getXComponentRender")
fun exportArkUIViewControllerGetXComponentRender(controllerRef: COpaquePointer): COpaquePointer? =
    _ArkUIViewController_getXComponentRender(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setRootView")
fun exportArkUIViewControllerSetRootView(
    controllerRef: COpaquePointer,
    backRootView: napi_value,
    foreRootView: napi_value,
    touchableRootView: napi_value,
) = _ArkUIViewController_setRootView(controllerRef, backRootView, foreRootView, touchableRootView)

@CName("androidx_compose_ui_arkui_ArkUIViewController_aboutToAppear")
fun exportArkUIViewControllerAboutToAppear(controllerRef: COpaquePointer) =
    _ArkUIViewController_aboutToAppear(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_aboutToDisappear")
fun exportArkUIViewControllerAboutToDisappear(controllerRef: COpaquePointer) =
    _ArkUIViewController_aboutToDisappear(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onPageShow")
fun exportArkUIViewControllerOnPageShow(controllerRef: COpaquePointer) =
    _ArkUIViewController_onPageShow(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onPageHide")
fun exportArkUIViewControllerOnPageHide(controllerRef: COpaquePointer) =
    _ArkUIViewController_onPageHide(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onConfigurationUpdate")
fun exportArkUIViewControllerOnConfigurationUpdate(controllerRef: COpaquePointer) =
    _ArkUIViewController_onConfigurationUpdate(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onBackPress")
fun exportArkUIViewControllerOnBackPress(controllerRef: COpaquePointer): Boolean =
    _ArkUIViewController_onBackPress(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceCreated")
fun exportArkUIViewControllerOnSurfaceCreated(
    controllerRef: COpaquePointer,
    xcomponentPtr: COpaquePointer?,
    width: Int,
    height: Int,
) = _ArkUIViewController_onSurfaceCreated(controllerRef, xcomponentPtr, width, height)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceChanged")
fun exportArkUIViewControllerOnSurfaceChanged(
    controllerRef: COpaquePointer,
    width: Int,
    height: Int,
) = _ArkUIViewController_onSurfaceChanged(controllerRef, width, height)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceShow")
fun exportArkUIViewControllerOnSurfaceShow(controllerRef: COpaquePointer) =
    _ArkUIViewController_onSurfaceShow(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceHide")
fun exportArkUIViewControllerOnSurfaceHide(controllerRef: COpaquePointer) =
    _ArkUIViewController_onSurfaceHide(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceDestroyed")
fun exportArkUIViewControllerOnSurfaceDestroyed(controllerRef: COpaquePointer) =
    _ArkUIViewController_onSurfaceDestroyed(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onFrame")
fun exportArkUIViewControllerOnFrame(
    controllerRef: COpaquePointer,
    timestamp: Long,
    targetTimestamp: Long,
) = _ArkUIViewController_onFrame(controllerRef, timestamp, targetTimestamp)

@CName("AndroidXComposeUIArkUIArkUIViewControllerOnIdle")
fun exportArkUIViewControllerOnIdle(controllerRef: COpaquePointer, timeLeft: Long) =
    _ArkUIViewController_onIdle(controllerRef, timeLeft)

@CName("AndroidxComposeUiArkuiArkUiViewControllerDraw")
fun exportArkUIViewControllerDraw(controllerRef: COpaquePointer, canvas: napi_value) =
    _ArkUIViewController_draw(controllerRef, canvas)

@CName("AndroidxComposeUiArkuiArkUiViewControllerGetJsNode")
fun exportArkUIViewControllerGetJsNode(controllerRef: COpaquePointer): napi_value? =
    _ArkUIViewController_getJsNode(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onFocusEvent")
fun exportArkUIViewControllerOnFocusEvent(controllerRef: COpaquePointer) =
    _ArkUIViewController_onFocusEvent(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onKeyEvent")
fun exportArkUIViewControllerOnKeyEvent(controllerRef: COpaquePointer) =
    _ArkUIViewController_onKeyEvent(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchComposeKeyEvent")
fun exportArkUIViewControllerDispatchComposeKeyEvent(
    controllerRef: COpaquePointer,
    keyCode: Long,
    nativeAction: Int,
    modifierKeyStates: Long,
): Boolean =
    _ArkUIViewController_dispatchComposeKeyEvent(
        controllerRef,
        keyCode,
        nativeAction,
        modifierKeyStates,
    )

@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchComposeMouseEvent")
fun exportArkUIViewControllerDispatchComposeMouseEvent(
    controllerRef: COpaquePointer,
    nativeMouseEvent: napi_value,
): Boolean = _ArkUIViewController_dispatchComposeMouseEvent(controllerRef, nativeMouseEvent)

@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchComposePinchEvent")
fun exportArkUIViewControllerDispatchComposePinchEvent(
    controllerRef: COpaquePointer,
    nativePinchEvent: napi_value,
): Boolean = _ArkUIViewController_dispatchComposePinchEvent(controllerRef, nativePinchEvent)

@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchTouchEvent")
fun exportArkUIViewControllerDispatchTouchEvent(
    controllerRef: COpaquePointer,
    nativeTouchEvent: napi_value,
    ignoreInteropView: Boolean,
): Boolean =
    _ArkUIViewController_dispatchTouchEvent(controllerRef, nativeTouchEvent, ignoreInteropView)

@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchMouseEvent")
fun exportArkUIViewControllerDispatchMouseEvent(controllerRef: COpaquePointer) =
    _ArkUIViewController_dispatchMouseEvent(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchHoverEvent")
fun exportArkUIViewControllerDispatchHoverEvent(controllerRef: COpaquePointer) =
    _ArkUIViewController_dispatchHoverEvent(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_keyboardWillShow")
fun exportArkUIViewControllerKeyboardWillShow(
    controllerRef: COpaquePointer,
    keyboardHeight: Float,
) = _ArkUIViewController_keyboardWillShow(controllerRef, keyboardHeight)

@CName("androidx_compose_ui_arkui_ArkUIViewController_keyboardWillHide")
fun exportArkUIViewControllerKeyboardWillHide(controllerRef: COpaquePointer) =
    _ArkUIViewController_keyboardWillHide(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_requestSyncRefresh")
fun exportArkUIViewControllerRequestSyncRefresh(controllerRef: COpaquePointer): Int =
    _ArkUIViewController_requestSyncRefresh(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_cancelSyncRefresh")
fun exportArkUIViewControllerCancelSyncRefresh(controllerRef: COpaquePointer, refreshId: Int) =
    _ArkUIViewController_cancelSyncRefresh(controllerRef, refreshId)

@CName("androidx_compose_ui_arkui_ArkUIViewController_findNodeIdAt")
fun exportArkUIViewControllerFindNodeIdAt(controllerRef: COpaquePointer, x: Float, y: Float): Int =
    _ArkUIViewController_findNodeIdAt(controllerRef, x, y)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setParentScrollBridge")
fun exportArkUIViewControllerSetParentScrollBridge(
    controllerRef: COpaquePointer,
    scroller: napi_value,
) = _ArkUIViewController_setParentScrollBridge(controllerRef, scroller)

@CName("androidx_compose_ui_arkui_ArkUIViewController_consumeOuterScroll")
fun exportArkUIViewControllerConsumeOuterScroll(
    controllerRef: COpaquePointer,
    offsetVp: Float,
    sourceInt: Int,
): Float = _ArkUIViewController_consumeOuterScroll(controllerRef, offsetVp, sourceInt)

@CName("androidx_compose_ui_arkui_ArkUIViewController_onFinalize")
fun exportArkUIViewControllerOnFinalize(controllerRef: COpaquePointer) =
    _ArkUIViewController_onFinalize(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_initFusionRendererNode")
fun exportArkUIViewControllerInitFusionRendererNode(
    controllerRef: COpaquePointer,
    enableCApi: Boolean,
    rootContent: napi_value?,
    frameMgr: napi_value?,
) =
    _ArkUIViewController_initFusionRendererNodeImpl(
        controllerRef,
        enableCApi,
        rootContent,
        frameMgr,
        false,
    )

@CName("androidx_compose_ui_arkui_ArkUIViewController_initFusionRendererNodePreComposed")
fun exportArkUIViewControllerInitFusionRendererNodePreComposed(
    controllerRef: COpaquePointer,
    enableCApi: Boolean,
    rootContent: napi_value?,
    frameMgr: napi_value?,
    isPreCompose: Boolean,
) =
    _ArkUIViewController_initFusionRendererNodeImpl(
        controllerRef,
        enableCApi,
        rootContent,
        frameMgr,
        isPreCompose,
    )

@CName("androidx_compose_ui_arkui_ArkUIViewController_setFusionRendererRootNode")
fun exportArkUIViewControllerSetFusionRendererRootNode(
    controllerRef: COpaquePointer,
    rootFrameNode: napi_value,
    uiContext: napi_value,
) {
    _ArkUIViewController_setFusionRendererRootNode(controllerRef, rootFrameNode, uiContext)
}

@CName("InitJsRenderNodeContext")
fun exportInitJsRenderNodeContext(
    env: napi_env,
    nodeConstructor: napi_value,
    statusModifyConstructor: napi_value,
    ratio: Double,
    fixed: Boolean,
) = _InitJsRenderNodeContext(env, nodeConstructor, statusModifyConstructor, ratio, fixed)

@CName("androidx_compose_ui_arkui_ArkUIViewController_acquireLifecycleLimit")
fun exportArkUIViewControllerAcquireLifecycleLimit(
    controllerRef: COpaquePointer,
    maxStateOrdinal: Int,
): Long = _ArkUIViewController_acquireLifecycleLimit(controllerRef, maxStateOrdinal)

@CName("androidx_compose_ui_arkui_ArkUIViewController_releaseLifecycleLimit")
fun exportArkUIViewControllerReleaseLifecycleLimit(controllerRef: COpaquePointer, token: Long) =
    _ArkUIViewController_releaseLifecycleLimit(controllerRef, token)

@CName("androidx_compose_ui_arkui_ArkUIViewController_disposeOnDetach")
fun exportArkUIViewControllerDisposeOnDetach(controllerRef: COpaquePointer) =
    _ArkUIViewController_disposeOnDetach(controllerRef)

@CName("androidx_compose_ui_arkui_ArkUIViewController_setNestedScrollInterop2")
fun exportArkUIViewControllerSetNestedScrollInterop(
    controllerRef: COpaquePointer,
    interop: napi_value,
) = _ArkUIViewController_setNestedScrollInterop(controllerRef, interop)
