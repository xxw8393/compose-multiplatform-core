/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Abstracts the fusion renderer RenderNode backend behind a stable interface.
 *
 * Implemented by `FusionRendererContext` in the fusion renderer strategy source set.
 * When the fusion renderer module is excluded at build time (`compose.ohos.rendererbackend=skia`),
 * no implementation exists and `ComposeArkUIContainerFactory.createFusionRendererBackend` is null.
 */
internal interface FusionRendererBackend {
    val enableCApi: Boolean
    val renderNodeId: Int?

    fun initNode(enableCApi: Boolean, rootContent: napi_value?, frameMgr: napi_value?)

    fun draw(canvas: napi_value)

    fun getJsNode(): napi_value?

    fun notifyRedraw()

    fun resize(width: Int, height: Int)

    fun postFrameCallback()

    fun enableFrameCallback(id: Int)

    fun disableFrameCallback(id: Int)

    fun onSurfaceDestroyed()
}