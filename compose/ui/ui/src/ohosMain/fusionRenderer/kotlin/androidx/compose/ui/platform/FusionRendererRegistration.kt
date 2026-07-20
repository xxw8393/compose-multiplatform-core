/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.FusionInteropViewStrategy
import kotlinx.cinterop.ExperimentalForeignApi

@OptIn(ExperimentalForeignApi::class)
internal fun registerFusionRendererStrategies() {
    registerFusionRendererFactories(
        StrategyFactories(
            surfaceHandler = { container ->
                FusionRendererSurfaceLifecycleHandler(
                    container,
                    getOrCreateFusionRendererContext(container)!!
                )
            },
            frameDispatcher = { container ->
                FusionRendererFrameDispatcher(
                    container,
                    getOrCreateFusionRendererContext(container)!!
                )
            },
            drawPipeline = { container -> FusionRendererDrawPipeline(container) },
            inputStrategy = { container -> FusionRendererInputStrategy(container) },
            contentBinding = { FusionRendererContentBindingStrategy() },
            mediatorDelegate = { container ->
                { sceneProvider, frameRecomposer, renderingScope ->
                    FusionRendererMediatorDelegate(
                        controller = container,
                        sceneProvider = sceneProvider,
                        frameRecomposer = frameRecomposer,
                        renderingScope = renderingScope,
                    )
                }
            },
            provideRendererLocals = { container, content -> ProvideFusionRendererLocals(container, content) },
            interopWrapping = { container -> FusionRendererInteropContentWrappingDelegate(container) },
            interopViewStrategy = { FusionInteropViewStrategy() },
            nestedScrollSupport = { FusionNestedScrollSupport() },
        )
    )

    ComposeArkUIContainerFactory.createFusionRendererBackend = { container ->
        FusionRendererContextBackendAdapter(container)
    }

    JsRenderNodeBridge.registerFusionRenderer(
        initBlock = ::initFusionRendererContext,
        drawBlock = ::fusionRendererNodeDrawCallback
    )

    FusionRendererNapiBridge.register(
        draw = ::fusionRendererDraw,
        getJsNode = ::fusionRendererGetJsNode,
        initNode = ::fusionRendererInitNode
    )
    kLog.i("registerFusionRendererStrategies succeed.")
}
