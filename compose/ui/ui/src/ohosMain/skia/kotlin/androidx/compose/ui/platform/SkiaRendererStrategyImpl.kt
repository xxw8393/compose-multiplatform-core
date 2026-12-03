/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.arkui.messenger.MessengerImpl
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.ArkUIInteropTransaction
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsEnv.env
import androidx.compose.ui.platform.accessibility.OHNativeXComponent
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.scene.ComposeSceneRender
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.DirectContext
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

@OptIn(ExperimentalForeignApi::class)
internal class SkiaRendererSurfaceLifecycleHandler(
    private val container: ComposeArkUIViewContainer
) : SurfaceLifecycleHandler {

    @OptIn(InternalComposeApi::class)
    override fun onSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {
        if (container.surfaceCallbacksClosed || container.isDisposed) return
        container.nativeSurfaceHasBeenDestroyed = false
        val currentEnv = env()
        if (currentEnv != null) {
            JsEnv.init(currentEnv)
        }
        val rebound = container.mediator != null
        container.createMediatorIfNeeded(component)
        if (rebound) {
            // onPageShow clears eglRecoverBlockedUntilShow before this XComponent exists. A hide
            // that lands after that leaves the latch set, so the first frame never marks EGL ready
            // (white) until a later peer page-show. Native EglInit has already run; reset the GPU
            // target against this surface the same way OnSurfaceShow / peer disruption does.
            kLog.i("ArkUIViewController(${container.id}) onSurfaceCreated rebind existing scene")
            OhosSkiaDirectContextRegistry.sessionFor(container.id).allowEglRecoverAfterSurfaceShow()
            container.mediator?.onSurfaceShow()
        }
        container.syncSkiaSessionEglReadyFromNative()
        container.mediator?.setSize(width, height)
        container.windowContext.setContainerSize(IntSize(width, height))
        container.updateInterfaceOrientationState()
        container.syncSystemThemeState()
        container.mediator?.let { mediator ->
            container.contentBinding.onFirstSurfaceChanged(mediator, container.wrappedContent)
        }
        container.invalidate()
        kLog.d("onSurfaceCreated: currentInterfaceOrientation=${container.interfaceOrientationState.value}")
    }

    override fun onSurfaceChanged(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        kLog.i("ArkUIViewController(${container.id}) onSurfaceChanged width:$width height:$height, nativeSurfaceHasBeenDestroyed=${container.nativeSurfaceHasBeenDestroyed}")
        container.nativeSurfaceHasBeenDestroyed = false
        val currentEnv = env()
        if (currentEnv != null) {
            JsEnv.init(currentEnv)
        }
        // Native OnSurfaceChanged recreates EGL; drop stale Skia GPU surfaces before resizing scene.
        container.resetSkiaGpuSessionForPeerDisruption()
        container.mediator?.setSize(width, height)
        container.windowContext.setContainerSize(IntSize(width, height))
        container.updateInterfaceOrientationState()
        container.syncSystemThemeState()
        container.invalidate()
    }

    override fun onSurfaceDestroyed() {
        kLog.d("ArkUIViewController(${container.id}) onSurfaceDestroyed")
        // XComponent unmount (page hide) drops this surface's GPU target only. The scene and
        // content binding stay so ON_PAGE_SHOW can rebind a new EGL context and draw again.
        container.mediator?.closeRender()
        container.superOnSurfaceDestroyed()
        container.nativeSurfaceHasBeenDestroyed = true
    }
}

internal class SkiaRendererContext(
    val skiaParallelRendering: Boolean,
) {
    private var vsyncHandler: (() -> Boolean)? = null

    fun attachVsyncHandler(handler: () -> Boolean) {
        vsyncHandler = handler
    }

    fun detachVsyncHandler(handler: () -> Boolean) {
        if (vsyncHandler === handler) {
            vsyncHandler = null
        }
    }

    fun onVsync(): Boolean = vsyncHandler?.invoke() ?: true
}

internal fun getOrCreateSkiaRendererContext(
    container: ComposeArkUIViewContainer,
): SkiaRendererContext {
    container.interopContext.setDelayGeometryOneFrameEnabled(container.skiaParallelRendering)
    return (container.rendererBackendContext as? SkiaRendererContext)
        ?: SkiaRendererContext(container.skiaParallelRendering).also {
            container.rendererBackendContext = it
        }
}

/**
 * Skia (XComponent/EGL): toggles native vsync registration via [ComposeArkUIViewContainer.applyNativeFramePumpPageActive].
 * LTPO frame-rate **voting** (touch / scroll / animation) is wired in the container and [androidx.compose.ui.scene.ComposeSceneMediator]
 * through [androidx.compose.ui.platform.OhosFrameRateSink] → ArkTS `RenderFrameManager`, not in this dispatcher.
 */
internal class SkiaRendererFrameDispatcher(
    private val container: ComposeArkUIViewContainer,
    private val context: SkiaRendererContext,
) : FrameDispatcher {
    // EGL requires finishDraw to flush the GL surface after onDraw.
    override fun hasPendingRenderRequest(): Boolean = container.hasPendingRenderRequest()

    override fun requiresPostDrawFlush(): Boolean = true

    override fun onPageActive() {
        container.applyNativeFramePumpPageActive(true)
    }

    override fun onPageInactive() {
        container.applyNativeFramePumpPageActive(false)
    }

    override fun invalidate() {
        container.superInvalidate()
    }

    override fun onFrame(timestamp: Long, targetTimestamp: Long) {
        val shouldRecord = context.onVsync()
        if (context.skiaParallelRendering) {
            if (!shouldRecord) {
                try {
                    container.dispatchComposeVsyncOnly(timestamp)
                } finally {
                    container.requireFrameCallback()
                }
                return
            }
            container.superOnFrameRecordOnly(timestamp, targetTimestamp)
        } else {
            container.superOnFrame(timestamp, targetTimestamp)
        }
    }

    override fun onIdle(timeLeft: Long) = Unit

    override fun dispose() = Unit

    override fun onInterfaceOrientationChanged() {
        container.requestSyncRefresh()
        container.invalidate()
    }
}

internal class SkiaRendererDrawPipeline(
    private val container: ComposeArkUIViewContainer
) : DrawPipeline {

    @OptIn(ExperimentalForeignApi::class)
    override fun onDraw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long) {
        if (!container.nativeSurfaceHasBeenDestroyed) {
            val currentEnv = env()
            if (currentEnv != null) {
                JsEnv.init(currentEnv)
            }
            container.mediator?.onDraw(canvas, id, timestamp, targetTimestamp)
        }
    }
}

internal class SkiaRendererInputStrategy(
    private val container: ComposeArkUIViewContainer
) : InputStrategy {
    override fun shouldDispatchTouch(): Boolean = !container.nativeSurfaceHasBeenDestroyed

    @OptIn(ExperimentalForeignApi::class)
    override fun onDispatchTouch(nativeTouchEvent: napi_value): Boolean {
        kLog.d("ArkUIViewController(${container.id}) dispatchTouchEvent nativeSurfaceHasBeenDestroyed=${container.nativeSurfaceHasBeenDestroyed}, mediator=${container.mediator != null}")
        if (!container.nativeSurfaceHasBeenDestroyed) {
            // Removed isEglReady check: gesture processing should remain balanced even if rendering is delayed.
            val currentEnv = env()
            if (currentEnv != null) {
                JsEnv.init(currentEnv)
            }
            val result = container.mediator?.sendPointerEvent(container.requiredEnv, nativeTouchEvent) ?: false
            kLog.d("ArkUIViewController(${container.id}) dispatchTouchEvent result=$result")
            return result
        }
        kLog.w("ArkUIViewController(${container.id}) dispatchTouchEvent ignored because nativeSurfaceHasBeenDestroyed=true")
        return false
    }

    override fun onDispatchComposeMouse(nativeMouseEvent: napi_value): Boolean {
        if (!container.nativeSurfaceHasBeenDestroyed) {
            if (!container.isEglReady()) {
                return false
            }
            val currentEnv = env()
            if (currentEnv != null) {
                JsEnv.init(currentEnv)
            }
            return container.mediator?.sendComposeMousePointerEvent(nativeMouseEvent) ?: false
        }
        return false
    }

    override fun onDispatchComposePinch(nativePinchEvent: napi_value): Boolean {
        if (!container.nativeSurfaceHasBeenDestroyed) {
            if (!container.isEglReady()) {
                return false
            }
            val currentEnv = env()
            if (currentEnv != null) {
                JsEnv.init(currentEnv)
            }
            return container.mediator?.sendComposePinchPointerEvent(nativePinchEvent) ?: false
        }
        return false
    }
}

internal class SkiaInteropContentWrappingDelegate(
    private val container: ComposeArkUIViewContainer
) : InteropContentWrappingDelegate {
    @Composable
    override fun wrapContent(content: @Composable () -> Unit) {
        container.setTrackInteropContent(content)
    }

    override fun shouldSkipKeyboardShow(): Boolean =
        !InputMethodManager.hasActiveSession()

    override fun onKeyboardHide(focusManager: ComposeSceneFocusManager) {
        InputMethodManager.invalidateExternalSession()
        focusManager.clearFocus(force = true)
    }
}

internal class SkiaRendererContentBindingStrategy : ContentBindingStrategy {
    private var contentBound = false

    override fun onMediatorCreated(mediator: ComposeSceneMediator, content: @Composable () -> Unit) = Unit

    override fun onFirstSurfaceChanged(mediator: ComposeSceneMediator, content: @Composable () -> Unit) {
        if (contentBound) return
        contentBound = true
        mediator.setContent(content)
    }

    override fun onMediatorDisposed() {
        contentBound = false
    }
}

internal class SkiaRendererMediatorDelegate(
    sceneProvider: () -> ComposeScene,
    private val container: ComposeArkUIViewContainer,
    private val context: SkiaRendererContext,
) : MediatorRenderDelegate, InteropTransactionRenderDelegate {
    private val controllerId = container.id
    private val prepareGl = { container.prepareGlForDmaImport() }
    private val prepareGlForDrain = { container.prepareGlForDmaDrain() }
    private val skiaParallelRendering = context.skiaParallelRendering
    private val messenger = container.messenger as MessengerImpl
    private var skiaParallelDispatcher: SkiaParallelRenderDispatcher? = null
    private val vsyncHandler: () -> Boolean = { skiaParallelDispatcher?.onVsync() ?: true }

    init {
        if (skiaParallelRendering) {
            context.attachVsyncHandler(vsyncHandler)
        }
    }

    private val render: ComposeSceneRender by lazy {
        ComposeSceneRender(
            controllerId = controllerId,
            skiaParallelRendering = skiaParallelRendering,
            // Survive ControllerRegistry.Unregister racing ahead of owner-thread dispose:
            // bind for GPU teardown ignores teardownPending, probe never steals eglMakeCurrent.
            bindEglForGpuTeardown = { container.prepareDrawForGpuTeardown() },
            isEglCurrentOnOwner = { container.isEglCurrent() },
            // ComposeScene.render(canvas, time) was replaced in 1.12 by the mediator-owned
            // FrameRecomposer + SingleComposeSceneRenderingScope pipeline.
            onDraw = { canvas, timestamp -> container.mediator?.render(canvas, timestamp) },
        ).also {
            if (!skiaParallelRendering) {
                OhosSkiaDirectContextRegistry.registerImportSessionFactory(controllerId) {
                    SkiaGlImportSession(it, prepareGl, controllerId, prepareGlForDrain)
                }
            }
        }
    }
    private val sizeChangeDispatcher by lazy { PlatformSizeChangeDispatcher(messenger) }

    override fun shouldInvalidateLayoutOnSurfaceResize(): Boolean = true

    override fun setRenderSize(width: Int, height: Int) {
        closeSkiaParallelDispatcherIfNeeded(bumpGeneration = false)
        render.setSize(width, height)
        sizeChangeDispatcher.onComposeSizeChange(controllerId, render.width, render.height)
    }

    override fun draw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long) {
        closeSkiaParallelDispatcherIfNeeded(bumpGeneration = false)
        // A false return means the surface/EGL was not ready (startup race or teardown), so no frame
        // was produced: request one instead of leaving the UI frozen until an unrelated invalidate.
        if (!render.draw(targetTimestamp)) {
            container.invalidate()
        }
    }

    override fun drawWithInteropTransaction(
        canvas: Canvas?,
        id: String,
        timestamp: Long,
        targetTimestamp: Long,
        retrieveInteropTransaction: () -> ArkUIInteropTransaction
    ): Boolean {
        if (skiaParallelRendering) {
            return ensureSkiaParallelDispatcher().draw(
                targetTimestamp = targetTimestamp,
                retrieveInteropTransaction = retrieveInteropTransaction,
            )
        }
        draw(canvas, id, timestamp, targetTimestamp)
        return false
    }

    override fun dispose() {
        context.detachVsyncHandler(vsyncHandler)
        closeSkiaParallelDispatcherIfNeeded(bumpGeneration = true)
        OhosSkiaDirectContextRegistry.unregisterImportSessionFactory(controllerId)
        render.close()
    }

    override fun resetSurface() {
        closeSkiaParallelDispatcherIfNeeded(bumpGeneration = false)
        render.resetSurface()
        // Surface show / peer-disruption path ([ComposeSceneMediator.onSurfaceShow] →
        // resetSurface): always clear the hide latch — otherwise [eglRecoverBlockedUntilShow]
        // stays stuck and refuses markEglReadyFromParallel forever. Cleared after the owner join
        // so an in-flight parallel frame cannot re-publish eglReady while the owner is torn down.
        OhosSkiaDirectContextRegistry.sessionFor(controllerId).allowEglRecoverAfterSurfaceShow()
    }

    /**
     * Called from native OnSurfaceHide **before** EGLSurface destroy. Parallel: run the GPU
     * unlock purge on the GL owner; serial: Main is the GL owner.
     */
    override fun prepareGpuForNativeSurfaceHide() {
        // Force Skia off EGL + block in-flight prepareDraw→markEglReadyFromParallel resurrection
        // before native DestroySurface (see OhosSkiaDirectContextSession.blockEglRecoverUntilSurfaceShow).
        OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            .blockEglRecoverUntilSurfaceShow()
        if (skiaParallelRendering) {
            // Prefer teardown hop: must finish purge while window surface / EGL context still
            // exist — native InvalidateEglSurface runs right after this callback.
            val dispatcher = skiaParallelDispatcher
            val purged =
                dispatcher?.runOnOwnerForTeardownOrSkip {
                    forcePurgeGpuUnlockedForSurfaceHide()
                } == true
            if (!purged) {
                // Fallback: shorter pause path (same timeout) or log miss.
                val paused = dispatcher?.runOnOwnerTimedOrSkip(500L) {
                    forcePurgeGpuUnlockedForSurfaceHide()
                } == true
                if (!paused) {
                    dispatcher?.invalidatePendingOwnerTasks()
                }
                kLog.w(
                    "SkiaRendererStrategy($controllerId) surfaceHide GPU purge hop missed — " +
                        "stale owner tasks invalidated before native InvalidateEglSurface",
                )
            }
        } else {
            forcePurgeGpuUnlockedForSurfaceHide()
        }
    }

    /**
     * Must run on the GL owner while the XComponent still has display/context (before
     * InvalidateEglSurface). Uses the container bind — not the controller registry
     * (Unregister may already have raced on dispose paths).
     *
     * Unlocked GPU purge is opt-in reclaim ([OhosImageMemoryPolicy.trimGpuUnlockedOnHide]) and
     * must also honor the master / hide gates. EGL unbind always runs so native surface destroy
     * does not leave a current context.
     */
    private fun forcePurgeGpuUnlockedForSurfaceHide() {
        val allowUnlockedPurge =
            OhosImageMemoryPolicy.proactiveReclaimActive() &&
                OhosImageMemoryPolicy.trimOnHideEnabled &&
                OhosImageMemoryPolicy.trimGpuUnlockedOnHide
        if (allowUnlockedPurge) {
            val bound =
                container.prepareDrawForGpuTeardown() || container.prepareDraw()
            if (bound) {
                render.purgeUnlockedAndDrainOnOwnerThread()
            } else {
                kLog.w("SkiaRendererStrategy($controllerId) surfaceHide bindForGpuTeardown failed")
            }
        }
        if (container.isEglCurrent()) {
            container.releaseEglCurrent()
        }
    }

    override fun close() {
        closeSkiaParallelDispatcherIfNeeded(bumpGeneration = true)
        render.close()
    }

    override fun ensureSurface() {
        if (!skiaParallelRendering) render.ensureSurface()
    }

    override fun ensureGpuSessionReadyForDma(prepareGl: () -> Boolean): DirectContext? {
        if (skiaParallelRendering) return null
        return render.ensureGpuSessionReady(prepareGl, directContextOnly = true)
    }

    private fun ensureSkiaParallelDispatcher(): SkiaParallelRenderDispatcher {
        val existingDispatcher = skiaParallelDispatcher
        if (existingDispatcher != null) {
            return existingDispatcher
        }
        return SkiaParallelRenderDispatcher(
            controllerId = controllerId,
            controllerIdentity = container.hashCode(),
            prepareDraw = container::prepareDraw,
            prepareDrawForGpuTeardown = container::prepareDrawForGpuTeardown,
            finishDraw = container::finishDraw,
            releaseEglCurrent = container::releaseEglCurrent,
            render = render,
        ).also {
            skiaParallelDispatcher = it
        }
    }

    private fun closeSkiaParallelDispatcherIfNeeded(bumpGeneration: Boolean) {
        val dispatcher = skiaParallelDispatcher ?: return
        skiaParallelDispatcher = null
        dispatcher.close(bumpGeneration)
    }
}
