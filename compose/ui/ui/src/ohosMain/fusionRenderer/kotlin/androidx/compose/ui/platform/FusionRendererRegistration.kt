/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.activateOhosFusionImageDecode
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.FusionInteropViewStrategy
import androidx.compose.ui.text.InternalTextApi
import androidx.compose.ui.text.platform.LoadedFontTypefaceLoader
import androidx.compose.ui.text.platform.LoadedFontTypefaceLoaders
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.Data
import org.jetbrains.skia.Typeface as SkTypeface
import org.jetbrains.skia.makeFromData

@OptIn(InternalTextApi::class)
private object FusionLoadedFontTypefaceLoader : LoadedFontTypefaceLoader {
    override fun loadTypeface(data: ByteArray, ttcIndex: Int): SkTypeface {
        return SkTypeface.makeFromData(Data.makeFromBytes(data), ttcIndex)
    }
}

@OptIn(ExperimentalForeignApi::class, InternalTextApi::class)
internal fun registerFusionRendererStrategies() {
    activateOhosFusionImageDecode()
    LoadedFontTypefaceLoaders.fusionLoader = FusionLoadedFontTypefaceLoader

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
            uiDvsyncStrategy = FusionRendererUiDvsyncStrategy,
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
        initNode = ::fusionRendererInitNode,
        setRootFrameNode = ::fusionRendererSetRootFrameNode,
    )
    kLog.i("registerFusionRendererStrategies succeed.")
}
