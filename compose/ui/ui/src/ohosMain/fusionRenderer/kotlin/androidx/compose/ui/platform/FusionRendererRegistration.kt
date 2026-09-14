/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.activateOhosFusionImageDecode
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.registerFusionNativeImageDecoding
import androidx.compose.ui.interop.FusionInteropViewStrategy
import androidx.compose.ui.res.registerFusionImageDecodeBackend
import androidx.compose.ui.text.InternalTextApi
import androidx.compose.ui.text.platform.LoadedFontTypefaceLoader
import androidx.compose.ui.text.platform.LoadedFontTypefaceLoaders
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.Data
import org.jetbrains.skia.Typeface as SkTypeface
import org.jetbrains.skia.makeFromData

/**
 * Fusion-renderer impl of [LoadedFontTypefaceLoader]. Routes [LoadedFont]
 * typeface creation through the fusion-only `Typeface.makeFromData` — a
 * data-only `SkTypeface` (the OHRender fork's `SkTypeface::MakeFromData`).
 */
@OptIn(InternalTextApi::class)
private object FusionLoadedFontTypefaceLoader : LoadedFontTypefaceLoader {
    override fun loadTypeface(data: ByteArray, ttcIndex: Int): SkTypeface =
        SkTypeface.makeFromData(Data.makeFromBytes(data), ttcIndex)
}

@OptIn(ExperimentalForeignApi::class, InternalTextApi::class)
internal fun registerFusionRendererStrategies() {
    registerFusionNativeImageDecoding()
    registerFusionImageDecodeBackend()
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
            mediatorDelegate = { container -> { _ -> FusionRendererMediatorDelegate(container) } },
            provideRendererLocals = { container, content -> ProvideFusionRendererLocals(container, content) },
            interopWrapping = { container -> FusionRendererInteropContentWrappingDelegate(container) },
            interopViewStrategy = { FusionInteropViewStrategy() },
            uiDvsyncStrategy = FusionRendererUiDvsyncStrategy,
            nestedScrollSupport = { FusionNestedScrollSupport() },
            // Skiko symbols (Typeface.makeFromData) must not be touched until the backend
            // is confirmed as fusion. onActivated is invoked by setRendererBackendId(fusion)
            // after the runtime backend choice is known — guaranteed to run AFTER bootstrap.
            onActivated = {
                activateOhosFusionImageDecode()
                LoadedFontTypefaceLoaders.fusionLoader = FusionLoadedFontTypefaceLoader
            },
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

    // Register the ArkTsContext.Ratio provider so the shared ohosMain source set can
    // access the global pixel ratio without directly importing ArkTsContext (a Fusion KLIB
    // type). In Skia-only builds this registration doesn't run and the provider stays null.
    androidx.compose.ui.arkui.arkTsRatioProvider = { org.jetbrains.skiko.ArkTsContext.Ratio }

    kLog.i("registerFusionRendererStrategies succeed.")
}
