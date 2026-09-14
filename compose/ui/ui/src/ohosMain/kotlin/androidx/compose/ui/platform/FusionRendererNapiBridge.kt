/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.kLog
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Kotlin-level soft bridge for fusion renderer per-controller NAPI operations.
 *
 * When fusion renderer is excluded (`compose.ohos.rendererbackend=skia`), the handlers stay null
 * and all operations become no-ops.
 *
 * Density / surface sync must NOT go through this bridge from shared OHOS paths — use
 * [SurfaceLifecycleHandler.syncAfterDensityConfigurationChange] instead so backends own the
 * mode-specific behavior.
 */
internal object FusionRendererNapiBridge {
    private var drawFn: ((BasicArkUIViewController, napi_value) -> Unit)? = null
    private var getJsNodeFn: ((BasicArkUIViewController) -> napi_value?)? = null
    private var initNodeFn: ((BasicArkUIViewController, Boolean, napi_value?, napi_value?) -> Unit)? = null
    private var setRootFrameNodeFn: ((BasicArkUIViewController, napi_value, napi_value) -> Unit)? = null

    fun register(
        draw: (BasicArkUIViewController, napi_value) -> Unit,
        getJsNode: (BasicArkUIViewController) -> napi_value?,
        initNode: (BasicArkUIViewController, Boolean, napi_value?, napi_value?) -> Unit,
        setRootFrameNode: (BasicArkUIViewController, napi_value, napi_value) -> Unit,
    ) {
        drawFn = draw
        getJsNodeFn = getJsNode
        initNodeFn = initNode
        setRootFrameNodeFn = setRootFrameNode
    }

    fun draw(controller: BasicArkUIViewController, canvas: napi_value) {
        if (drawFn == null) ensureStrategiesInitialized()
        drawFn?.invoke(controller, canvas)
    }

    fun getJsNode(controller: BasicArkUIViewController): napi_value? {
        if (getJsNodeFn == null) ensureStrategiesInitialized()
        return getJsNodeFn?.invoke(controller)
    }

    fun initNode(controller: BasicArkUIViewController, enableCApi: Boolean, rootContent: napi_value?, frameMgr: napi_value?) {
        if (initNodeFn == null) ensureStrategiesInitialized()
        initNodeFn?.invoke(controller, enableCApi, rootContent, frameMgr)
    }

    fun setRootFrameNode(controller: BasicArkUIViewController, rootFrameNode: napi_value, uiContext: napi_value) {
        if (setRootFrameNodeFn == null) ensureStrategiesInitialized()
        val handler = setRootFrameNodeFn
        if (handler == null) {
            kLog.w("Scrollable.Fling.RootNodeBridge skipped reason=handlerNotRegistered")
            return
        }
        handler(controller, rootFrameNode, uiContext)
    }

}
