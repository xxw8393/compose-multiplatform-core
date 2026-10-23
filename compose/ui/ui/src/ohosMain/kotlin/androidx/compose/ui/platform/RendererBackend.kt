/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(androidx.compose.ui.annotation.InternalComposeApi::class)

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.AdaptiveParams
import androidx.compose.ui.interop.ArkUIInteropTransaction
import androidx.compose.ui.interop.InteropContainer
import androidx.compose.ui.interop.arkc.ArkUINativeView
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.platform.accessibility.OHNativeXComponent
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.DirectContext
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

// Render Backend Strategy Contracts
internal interface FrameDispatcher {
    fun invalidate()
    fun onFrame(timestamp: Long, targetTimestamp: Long)
    fun onIdle(timeLeft: Long)
    fun dispose()

    /** Page/surface visible again; Skia clears XComponent registration suspension. Fusion: default no-op. */
    fun onPageActive() = Unit

    /**
     * Page hidden or app background; Skia suspends XComponent registration. Fusion cancels any
     * pending hidden-page refresh.
     */
    fun onPageInactive() = Unit

    /** Optional hidden-page refresh; default backends keep deferring until page show. */
    fun requestHiddenConfigurationRefresh(): Boolean = false

    /** Whether the draw pipeline requires an EGL flush (finishDraw) after onDraw completes. */
    fun requiresPostDrawFlush(): Boolean = true

    /** Skia: sync refresh after ETS rotationChange; Fusion: default no-op. */
    fun onInterfaceOrientationChanged() = Unit
}

internal interface SurfaceLifecycleHandler {
    fun onSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int)
    fun onSurfaceChanged(width: Int, height: Int)
    fun onSurfaceDestroyed()

    /** Apply a surface resize that was deferred while the page was inactive (e.g. density change in background). */
    fun applyPendingSurfaceChangeIfNeeded() = Unit

    /**
     * Backend-specific native sync after display density / configuration changes.
     *
     * @return cached surface size in px when [androidx.compose.ui.scene.ComposeSceneMediator.setSize]
     * should run with that size; `null` when only Compose density / remasure is needed.
     */
    fun syncAfterDensityConfigurationChange(): IntSize? = null

    /** Re-apply a previously cached surface size (e.g. after page show) without a new OS resize event. */
    fun reapplyCachedSurfaceSizeIfNeeded() = Unit
}

internal interface DrawPipeline {
    fun onDraw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long)
}

internal interface InputStrategy {
    fun shouldDispatchTouch(): Boolean
    fun onDispatchTouch(nativeTouchEvent: napi_value): Boolean
    fun onDispatchComposeMouse(nativeMouseEvent: napi_value): Boolean
    fun onDispatchComposePinch(nativePinchEvent: napi_value): Boolean
}

internal interface ContentBindingStrategy {
    fun onMediatorCreated(mediator: ComposeSceneMediator, content: @Composable () -> Unit)
    fun onFirstSurfaceChanged(mediator: ComposeSceneMediator, content: @Composable () -> Unit)
    fun onMediatorDisposed() = Unit
}

internal interface InteropContentWrappingDelegate {
    /** Wrap the content with the appropriate interop container structure. */
    @Composable
    fun wrapContent(content: @Composable () -> Unit)

    /** Whether to skip keyboard-will-show forwarding to mediator. */
    fun shouldSkipKeyboardShow(): Boolean

    /** Called when keyboard hides. Fusion clears stale IME session stolen by embedded ArkUI TextInput; skia no-op. */
    fun onKeyboardHide(focusManager: ComposeSceneFocusManager) {}

    /**
     * Whether the keyboard inset should be animated to follow the keyboard's slide-up/slide-down
     * (fusion / unified rendering), instead of snapping to its final value in a single step.
     * Defaults to false so self-render (skia) keeps its original one-step behavior and is unaffected.
     */
    fun shouldAnimateKeyboardInset(): Boolean = false
}

/**
 * Controls how interop views (ArkUIView / ArkUINativeView) are rendered.
 * Each renderer backend provides its own implementation:
 * - Fusion: internally decides between RenderNode (tree-mixing) and stacked (sandwich)
 * - Skia: always uses stacked (sandwich)
 */
internal interface InteropViewStrategy {

    @Composable
    fun ArkUIViewInterop(
        name: String,
        modifier: Modifier,
        parameter: JsObject,
        update: (JsObject) -> Unit,
        background: Color,
        onRelease: (ArkUIView) -> Unit,
        interactive: Boolean,
        extraParams: InteropViewExtraParams
    )

    @Composable
    fun ArkUINativeViewInterop(
        factory: () -> ArkUINativeView,
        modifier: Modifier,
        update: (ArkUINativeView) -> Unit,
        background: Color,
        onRelease: (ArkUINativeView) -> Unit,
        interactive: Boolean,
        extraParams: NativeInteropExtraParams
    )
}

internal data class InteropViewExtraParams(
    val adaptiveParams: AdaptiveParams? = null,
    val tag: String? = null,
    val stopPropagation: Boolean = false,
    val updater: (ArkUIView) -> Unit = {},
    val onCreate: (ArkUIView) -> Unit = {},
    val container: InteropContainer = InteropContainer.BACK,
)

internal data class NativeInteropExtraParams(
    val container: InteropContainer = InteropContainer.BACK,
    val stopPropagation: Boolean = false,
)

internal interface MediatorRenderDelegate {
    fun setRenderSize(width: Int, height: Int)
    fun draw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long)
    fun dispose()
    fun resetSurface()

    /**
     * Called from native OnSurfaceHide **before** EGLSurface destroy. Parallel: cancel gate and
     * unbind on the GL owner so this thread never steals eglMakeCurrent. Serial: unbind if
     * current. Also marks Skia session eglReady=false without flush.
     */
    fun prepareGpuForNativeSurfaceHide() {}

    fun close()

    fun ensureSurface()

    /** Skia-only: early DirectContext for DMA decode before first draw frame. */
    fun ensureGpuSessionReadyForDma(prepareGl: () -> Boolean): DirectContext? = null

    /**
     * Skia (XComponent/EGL): remeasure when px surface size changes.
     * Fusion (RenderNode): density-only remeasure (default).
     */
    fun shouldInvalidateLayoutOnSurfaceResize(): Boolean = false
}

/** Optional capability implemented only by render delegates that take ownership of interop work. */
internal interface InteropTransactionRenderDelegate {
    fun drawWithInteropTransaction(
        canvas: Canvas?,
        id: String,
        timestamp: Long,
        targetTimestamp: Long,
        retrieveInteropTransaction: () -> ArkUIInteropTransaction,
    ): Boolean
}
