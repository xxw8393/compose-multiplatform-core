/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.platform.accessibility.OHNativeXComponent
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.skia.Canvas
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

@OptIn(ExperimentalForeignApi::class)
internal class FusionRendererSurfaceLifecycleHandler(
    private val container: ComposeArkUIViewContainer,
    private val context: FusionRendererContext
) : SurfaceLifecycleHandler {
    private var surfaceTeardownComplete = false
    private var contentBoundMediator: ComposeSceneMediator? = null

    private var pendingSurfaceChange = false
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0

    override fun onSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {
        if (container.surfaceCallbacksClosed) return
        surfaceTeardownComplete = false
        container.nativeSurfaceHasBeenDestroyed = false
        container.createMediatorIfNeeded(null)
        container.superOnSurfaceCreated(component, width, height)
        container.syncSystemThemeState()
    }

    override fun onSurfaceChanged(width: Int, height: Int) {
        if (container.surfaceCallbacksClosed || container.nativeSurfaceHasBeenDestroyed) return
        if (width <= 0 || height <= 0) return
        // onSurfaceShow followed by a valid resize starts a new surface cycle even when ArkUI
        // does not emit onSurfaceCreated for the unified-rendering path.
        surfaceTeardownComplete = false
        surfaceWidth = width
        surfaceHeight = height
        if (!container.isActive()) {
            pendingSurfaceChange = true
            kLog.d(
                "FusionRendererSurfaceLifecycleHandler onSurfaceChanged ${width}x${height} deferred (inactive)"
            )
            return
        }
        applySurfaceChanged(width, height)
    }

    override fun applyPendingSurfaceChangeIfNeeded() {
        if (!pendingSurfaceChange) return
        pendingSurfaceChange = false
        if (surfaceWidth > 0 && surfaceHeight > 0) {
            kLog.d("FusionRendererSurfaceLifecycleHandler applyPendingSurfaceChange ${surfaceWidth}x$surfaceHeight")
            applySurfaceChanged(surfaceWidth, surfaceHeight)
        }
    }

    override fun syncAfterDensityConfigurationChange(): IntSize? {
        syncFusionRendererDensityAfterConfigurationChange(container, surfaceWidth, surfaceHeight)
        return if (surfaceWidth > 0 && surfaceHeight > 0) IntSize(surfaceWidth, surfaceHeight) else null
    }

    override fun reapplyCachedSurfaceSizeIfNeeded() {
        if (surfaceWidth > 0 && surfaceHeight > 0) {
            container.mediator?.setSize(surfaceWidth, surfaceHeight)
        }
    }

    private fun applySurfaceChanged(width: Int, height: Int) {
        if (container.surfaceCallbacksClosed || container.nativeSurfaceHasBeenDestroyed) return
        container.createMediatorIfNeeded(null)
        val mediator = container.mediator ?: return
        val needsContentBinding = contentBoundMediator !== mediator
        kLog.d("FusionRendererSurfaceLifecycleHandler applySurfaceChanged ${width}x${height} needsContentBinding=$needsContentBinding")
        mediator.setSize(width, height)
        if (context.enableCApi) {
            context.resize(width, height)
        }
        container.windowContext.setContainerSize(IntSize(width, height))
        container.updateInterfaceOrientationState()
        container.syncSystemThemeState()
        if (needsContentBinding) {
            container.contentBinding.onFirstSurfaceChanged(mediator, container.wrappedContent)
            contentBoundMediator = mediator
        }
        if (container.skipNextInvalidate) {
            container.skipNextInvalidate = false
        } else {
            container.invalidate()
        }
    }

    override fun onSurfaceDestroyed() {
        if (surfaceTeardownComplete) return
        surfaceTeardownComplete = true
        container.nativeSurfaceHasBeenDestroyed = true
        contentBoundMediator = null
        var failure: Throwable? = null

        fun recordFailure(throwable: Throwable) {
            val previousFailure = failure
            if (previousFailure == null) {
                failure = throwable
            } else {
                previousFailure.addSuppressed(throwable)
            }
        }

        runCatching { container.frameDispatcher.dispose() }
            .onFailure(::recordFailure)
        runCatching { container.superOnSurfaceDestroyed() }
            .onFailure(::recordFailure)
        runCatching { context.onSurfaceDestroyed() }
            .onFailure(::recordFailure)
        runCatching { container.disposeMediator() }
            .onFailure(::recordFailure)
        surfaceWidth = 0
        surfaceHeight = 0
        failure?.let { throw it }
    }
}

internal class FusionRendererFrameDispatcher(
    private val container: ComposeArkUIViewContainer,
    private val context: FusionRendererContext
) : FrameDispatcher {
    private var targetTimestampMissingLogged = false
    private var hiddenRefreshScope = CoroutineScope(Job() + Dispatchers.Main)

    // Experimental policy: one configuration transaction, at most two draw callbacks.
    // Normal hidden invalidations never extend this budget (including infinite animations).
    private var hiddenRefreshVersion = 0L
    private var hiddenDrawsRemaining = 0
    private var hiddenDrawPending = false
    private var hiddenRefreshTimeout: Job? = null

    private fun canRefreshHiddenPage(): Boolean =
        !container.isActive() &&
            !container.surfaceCallbacksClosed &&
            !container.nativeSurfaceHasBeenDestroyed &&
            container.mediator != null &&
            context.frameMgr != null &&
            context.renderNodeId != null &&
            (
                container.imageSurfaceVisibility.partiallyVisible ||
                    BasicArkUIViewController.hasVisiblePageForConfigurationRefresh()
            )

    override fun requestHiddenConfigurationRefresh(): Boolean {
        if (!canRefreshHiddenPage()) {
            kLog.i(
                "HiddenThemeRefresh id=${container.id} phase=defer active=${container.isActive()}"
            )
            return false
        }
        // The same controller can receive a new surface after the previous one was destroyed.
        if (!hiddenRefreshScope.isActive) {
            hiddenRefreshScope = CoroutineScope(Job() + Dispatchers.Main)
        }
        hiddenRefreshVersion++
        val alreadyPending = hiddenDrawsRemaining > 0
        hiddenDrawsRemaining = 2
        hiddenRefreshTimeout?.cancel()
        hiddenRefreshTimeout =
            hiddenRefreshScope.launch {
                delay(250)
                cancelHiddenRefresh("timeout")
            }
        kLog.i(
            "HiddenThemeRefresh id=${container.id} phase=request version=$hiddenRefreshVersion active=${container.isActive()} lifecycle=${container.lifecycle.currentState}"
        )
        if (!alreadyPending) postHiddenRefreshFrame()
        return true
    }

    private fun postHiddenRefreshFrame() {
        // Clear an ordinary request left over from before onPageHide. Only this explicit
        // transaction may wake a hidden page; invalidate() below still rejects it.
        container.fusionRendererInvalid = true
        context.frameMgr?.postFrameCallback()
    }

    internal fun beginHiddenConfigurationDraw(): Boolean {
        if (!hiddenDrawPending || hiddenDrawsRemaining <= 0) return false
        if (!canRefreshHiddenPage()) {
            cancelHiddenRefresh("ineligible_draw")
            return false
        }
        return true
    }

    internal fun finishHiddenConfigurationDraw(success: Boolean) {
        if (!hiddenDrawPending) return
        hiddenDrawPending = false
        if (!success || !canRefreshHiddenPage()) {
            cancelHiddenRefresh("draw_failed_or_ineligible")
            return
        }
        hiddenDrawsRemaining--
        kLog.i(
            "HiddenThemeRefresh id=${container.id} phase=draw_return version=$hiddenRefreshVersion remaining=$hiddenDrawsRemaining active=${container.isActive()} lifecycle=${container.lifecycle.currentState}"
        )
        if (hiddenDrawsRemaining > 0) postHiddenRefreshFrame() else cancelHiddenRefresh("complete")
    }

    private fun cancelHiddenRefresh(reason: String) {
        if (hiddenDrawsRemaining > 0 || reason == "complete") {
            kLog.i(
                "HiddenThemeRefresh id=${container.id} phase=$reason version=$hiddenRefreshVersion remaining=$hiddenDrawsRemaining"
            )
        }
        hiddenRefreshTimeout?.cancel()
        hiddenRefreshTimeout = null
        hiddenDrawsRemaining = 0
        hiddenDrawPending = false
        if (!container.isActive()) container.fusionRendererInvalid = false
    }

    override fun onPageActive() = cancelHiddenRefresh("page_show")

    override fun onPageInactive() = cancelHiddenRefresh("page_hide")

    // RenderNode-based pipeline does not use EGL; no post-draw flush needed.
    override fun hasPendingRenderRequest(): Boolean = container.fusionRendererInvalid

    override fun requiresPostDrawFlush(): Boolean = false

    override fun invalidate() {
        if (
            !container.isActive() ||
            container.surfaceCallbacksClosed ||
            container.nativeSurfaceHasBeenDestroyed
        ) return
        container.onRenderRequest()
        if (container.fusionRendererInvalid) return
        container.fusionRendererInvalid = true
        context.frameMgr?.postFrameCallback()
        if (context.frameMgr == null) {
            kLog.w("FusionRendererFrameDispatcher invalidate skipped: frameMgr is null")
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    override fun onFrame(timestamp: Long, targetTimestamp: Long) {
        OhosTrace.traceSync("FusionRendererStrategy:onFrame") {
            OhosTrace.traceValue("compose:fusion_renderer:render_node_id", context.renderNodeId?.toLong() ?: 0L)
            val canonicalTimestamp = ChoreographerManager.onVsync(timestamp)
            if (targetTimestamp <= 0L && !targetTimestampMissingLogged) {
                targetTimestampMissingLogged = true
                kLog.w(
                    "DVSync target timestamp unavailable; " +
                        "using the canonical frame timestamp for Fusion rendering"
                )
            }
            if (container.surfaceCallbacksClosed || container.nativeSurfaceHasBeenDestroyed) return
            if (!container.isActive()) {
                if (hiddenDrawsRemaining <= 0) return
                if (!canRefreshHiddenPage()) {
                    cancelHiddenRefresh("ineligible_frame")
                    return
                }
                if (hiddenDrawPending) return
                container.fusionRendererInvalid = false
                container.fusionRendererVsyncTimeStamp = canonicalTimestamp
                container.fusionRendererRawVsyncTimeStamp = timestamp
                hiddenDrawPending = true
                kLog.i(
                    "HiddenThemeRefresh id=${container.id} phase=frame version=$hiddenRefreshVersion"
                )
                context.notifyRedraw()
                return
            }
            container.mediator?.onFusionFrameStarted()
            container.fusionRendererPendingOnIdle = true
            if (!container.fusionRendererInvalid) return
            container.fusionRendererInvalid = false
            container.fusionRendererVsyncTimeStamp = canonicalTimestamp
            container.fusionRendererRawVsyncTimeStamp = timestamp
            container.mediator?.dispatchMotionFrame(canonicalTimestamp)
            context.notifyRedraw()
        }
    }

    override fun onIdle(timeLeft: Long) {
        if (!container.isActive()) return
        container.mediator?.onFusionFrameIdle(timeLeft)
        if (container.fusionRendererPendingOnIdle) {
            container.fusionRendererPendingOnIdle = false
        }
    }

    override fun dispose() {
        cancelHiddenRefresh("dispose")
        hiddenRefreshScope.cancel()
    }
}

internal class FusionRendererDrawPipeline(
    private val container: ComposeArkUIViewContainer
) : DrawPipeline {

    override fun onDraw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long) {
        if (container.surfaceCallbacksClosed || container.nativeSurfaceHasBeenDestroyed) return
        val hidden = !container.isActive()
        if (!hidden) {
            container.mediator?.onDraw(
                canvas,
                id,
                container.fusionRendererVsyncTimeStamp,
                targetTimestamp,
                prefetchFrameTimeNanos = container.fusionRendererRawVsyncTimeStamp,
            )
            return
        }
        val dispatcher = container.frameDispatcher as FusionRendererFrameDispatcher
        if (hidden && !dispatcher.beginHiddenConfigurationDraw()) return
        var success = false
        try {
            val sceneRenderTimestamp = container.fusionRendererVsyncTimeStamp
            val mediator = container.mediator
            if (canvas != null && mediator != null) {
                mediator.onDraw(
                    canvas,
                    id,
                    sceneRenderTimestamp,
                    targetTimestamp,
                    prefetchFrameTimeNanos = container.fusionRendererRawVsyncTimeStamp,
                )
                success = true
            }
        } finally {
            if (hidden) dispatcher.finishHiddenConfigurationDraw(success)
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class FusionRendererInputStrategy(
    private val container: ComposeArkUIViewContainer
) : InputStrategy {

    override fun shouldDispatchTouch(): Boolean = container.isActive()

    override fun onDispatchTouch(nativeTouchEvent: napi_value): Boolean {
        if (!container.isActive()) return true
        return container.mediator?.sendPointerEvent(container.requiredEnv, nativeTouchEvent) ?: false
    }

    override fun onDispatchComposeMouse(nativeMouseEvent: napi_value): Boolean {
        if (!container.isActive()) return true
        return container.mediator?.sendComposeMousePointerEvent(nativeMouseEvent) ?: false
    }

    override fun onDispatchComposePinch(nativePinchEvent: napi_value): Boolean {
        if (!container.isActive()) return true
        return container.mediator?.sendComposePinchPointerEvent(nativePinchEvent) ?: false
    }
}

internal class FusionRendererInteropContentWrappingDelegate(
    private val container: ComposeArkUIViewContainer
) : InteropContentWrappingDelegate {
    @Composable
    override fun wrapContent(content: @Composable () -> Unit) {
        val enableCApi = container.fusionState?.enableCApi ?: false
        if (enableCApi && container.harmonyApiVersion < 22) {
            container.setTrackInteropContent(content)
        } else {
            content()
        }
    }

    override fun shouldSkipKeyboardShow(): Boolean =
        !InputMethodManager.hasActiveSession()

    // Reset the stale external IME session, then clear focus so the next tap on the field is a
    // fresh focus-gain that triggers a full startInput restart (the only path that reliably
    // re-summons the keyboard on OHOS after a genuine external close — a show-only re-tap does
    // not). The caller skips this when focus already moved to a non-text-input (e.g. Tab to Button).
    override fun onKeyboardHide(focusManager: ComposeSceneFocusManager) {
        InputMethodManager.invalidateExternalSession()
        focusManager.clearFocus(force = true)
    }
}

internal class FusionRendererContentBindingStrategy : ContentBindingStrategy {
    override fun onMediatorCreated(
        mediator: ComposeSceneMediator,
        content: @Composable () -> Unit,
    ) = Unit

    override fun onFirstSurfaceChanged(mediator: ComposeSceneMediator, content: @Composable () -> Unit) {
        mediator.setContent(content)
    }
}

internal class FusionRendererMediatorDelegate(
    private val container: ComposeArkUIViewContainer,
) : MediatorRenderDelegate {
    override fun setRenderSize(width: Int, height: Int) = Unit

    override fun draw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long) {
        if (canvas != null) {
            container.mediator?.render(canvas.asComposeCanvas(), timestamp)
        }
    }

    override fun dispose() = Unit
    override fun resetSurface() = Unit
    override fun close() = Unit
    override fun ensureSurface() = Unit
}

@OptIn(ExperimentalForeignApi::class)
internal class FusionRendererContextBackendAdapter(
    private val container: ComposeArkUIViewContainer
) : FusionRendererBackend {
    private val context: FusionRendererContext
        get() = getOrCreateFusionRendererContext(container)!!

    override val enableCApi: Boolean get() = context.enableCApi
    override val renderNodeId: Int? get() = context.renderNodeId

    override fun initNode(enableCApi: Boolean, rootContent: napi_value?, frameMgr: napi_value?) =
        context.initNode(enableCApi, rootContent, frameMgr)

    override fun draw(canvas: napi_value) = context.draw(canvas)

    override fun getJsNode(): napi_value? = context.getJsNode()

    override fun notifyRedraw() {
        context.notifyRedraw()
    }

    override fun resize(width: Int, height: Int) {
        context.resize(width, height)
    }

    override fun postFrameCallback() {
        context.frameMgr?.postFrameCallback()
    }

    override fun enableFrameCallback(id: Int) {
        context.frameMgr?.enableFrameCallback(id)
    }

    override fun disableFrameCallback(id: Int) {
        context.frameMgr?.disableFrameCallback(id)
    }

    override fun onSurfaceDestroyed() = context.onSurfaceDestroyed()
}
