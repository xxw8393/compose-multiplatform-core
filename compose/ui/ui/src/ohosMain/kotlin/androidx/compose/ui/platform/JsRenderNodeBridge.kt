/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import kotlinx.cinterop.COpaquePointer
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Kotlin-level soft bridge for JsRenderNode initialization and draw callback.
 *
 * When the fusion renderer strategy source set is excluded (`compose.ohos.rendererbackend=skia`),
 * [initFn] and [drawHandler] stay null, and [tryInit] / [tryDraw] become no-ops.
 */
internal object JsRenderNodeBridge {
    private var initFn: ((env: napi_env, nodeConstructor: napi_value, statusModifyConstructor: napi_value, ratio: Double, fixed: Boolean) -> Unit)? = null
    private var drawHandler: ((id: Int, canvas: COpaquePointer) -> Unit)? = null

    fun registerFusionRenderer(
        initBlock: (env: napi_env, nodeConstructor: napi_value, statusModifyConstructor: napi_value, ratio: Double, fixed: Boolean) -> Unit,
        drawBlock: (id: Int, canvas: COpaquePointer) -> Unit
    ) {
        initFn = initBlock
        drawHandler = drawBlock
    }

    fun tryInit(env: napi_env, nodeConstructor: napi_value, statusModifyConstructor: napi_value, ratio: Double, fixed: Boolean) {
        if (initFn == null) ensureStrategiesInitialized()
        initFn?.invoke(env, nodeConstructor, statusModifyConstructor, ratio, fixed)
    }

    fun tryDraw(id: Int, canvas: COpaquePointer) {
        if (drawHandler == null) ensureStrategiesInitialized()
        drawHandler?.invoke(id, canvas)
    }

    val isRegistered: Boolean get() = initFn != null
}