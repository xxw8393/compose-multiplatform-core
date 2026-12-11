/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LinearMotionBackend
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.activateOhosFusionImageDecode
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.layer.GraphicsLayer
import org.jetbrains.skiko.node.clearLinearTranslation
import org.jetbrains.skiko.node.requestLinearTranslation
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

@OptIn(InternalComposeUiApi::class)
private object FusionLayerMotion : LinearMotionBackend {
    override fun clear(layer: GraphicsLayer, x: Float, y: Float) {
        layer.animateForMotionFrame {
            it.clearLinearTranslation(x, y)
            false
        }
    }

    override fun animate(
        layer: GraphicsLayer,
        canvas: Canvas,
        targetX: Float,
        targetY: Float,
        durationMillis: Int,
    ): Boolean {
        val result =
            layer.animateForMotionFrame {
                it.requestLinearTranslation(canvas.skiaCanvas, targetX, targetY, durationMillis)
            }
        if (result && durationMillis > 0) {
            OhosTrace.traceValue("ArkUINative:submittedDurationMs", durationMillis.toLong())
        }
        return result
    }
}

@OptIn(ExperimentalForeignApi::class, InternalTextApi::class)
internal fun registerFusionRendererStrategies() {
    registerFusionImageDecodeBackend()
    registerFusionRendererFactories(
        StrategyFactories(
            layerMotion = FusionLayerMotion,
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
                installPurgeableSupport()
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
