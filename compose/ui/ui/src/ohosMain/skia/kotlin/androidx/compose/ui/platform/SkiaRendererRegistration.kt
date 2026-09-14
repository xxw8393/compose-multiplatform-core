/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.registerSkiaNativeImageDecoding
import androidx.compose.ui.interop.SkiaInteropViewStrategy
import androidx.compose.ui.res.registerSkiaImageDecodeBackend
import androidx.compose.ui.scene.OhosParallelSceneDrawStrategy

internal fun registerSkiaStrategies() {
    registerSkiaNativeImageDecoding()
    registerSkiaRendererBackendHooks()
    registerSkiaImageDecodeBackend()
    registerSkiaRendererFactories(
        StrategyFactories(
            provideRendererLocals = { container, content ->
                ProvideSkiaCompositionLocals(container, content)
            },
            surfaceHandler = { container -> SkiaRendererSurfaceLifecycleHandler(container) },
            frameDispatcher = { container ->
                SkiaRendererFrameDispatcher(
                    container = container,
                    context = getOrCreateSkiaRendererContext(container),
                )
            },
            drawPipeline = { container -> SkiaRendererDrawPipeline(container) },
            inputStrategy = { container -> SkiaRendererInputStrategy(container) },
            contentBinding = { SkiaRendererContentBindingStrategy() },
            interopWrapping = { container -> SkiaInteropContentWrappingDelegate(container) },
            interopViewStrategy = { SkiaInteropViewStrategy() },
            uiDvsyncStrategy = NoOpUiDvsyncStrategy,
            sceneDrawStrategy = { OhosParallelSceneDrawStrategy() },
            mediatorDelegate = { container ->
                { sceneProvider ->
                    SkiaRendererMediatorDelegate(
                        sceneProvider = sceneProvider,
                        container = container,
                        context = getOrCreateSkiaRendererContext(container),
                    )
                }
            },
            // nestedScrollSupport: omitted — defaults to NoOpNestedScrollSupport.
            // Skia self-rendering does not bridge Compose<->ArkUI nested scroll.
        )
    )
    kLog.i("registerSkiaRendererStrategies succeed.")
}
