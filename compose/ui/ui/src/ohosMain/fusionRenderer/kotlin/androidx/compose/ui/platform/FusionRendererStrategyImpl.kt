/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.platform.accessibility.OHNativeXComponent
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.scene.SingleComposeSceneRenderingScope
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.currentNanoTime
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

@OptIn(ExperimentalForeignApi::class)
internal class FusionRendererSurfaceLifecycleHandler(
    private val container: ComposeArkUIViewContainer,
    private val context: FusionRendererContext
) : SurfaceLifecycleHandler {
    private var surfaceTeardownComplete = false
    private var contentBoundMediator: ComposeSceneMediator? = null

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
        if (!container.isActive()) return
        container.createMediatorIfNeeded(null)
        val mediator = container.mediator ?: return
        val needsContentBinding = contentBoundMediator !== mediator
        kLog.d(
            "FusionRendererSurfaceLifecycleHandler onSurfaceChanged " +
                "${width}x${height} needsContentBinding=$needsContentBinding"
        )
        container.fusionRendererSurfaceWidth = width
        container.fusionRendererSurfaceHeight = height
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
        container.invalidate()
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

        runCatching { container.superOnSurfaceDestroyed() }
            .onFailure(::recordFailure)
        runCatching { context.onSurfaceDestroyed() }
            .onFailure(::recordFailure)
        runCatching { container.disposeMediator() }
            .onFailure(::recordFailure)
        container.fusionRendererSurfaceWidth = 0
        container.fusionRendererSurfaceHeight = 0
        failure?.let { throw it }
    }
}

internal class FusionRendererFrameDispatcher(
    private val container: ComposeArkUIViewContainer,
    private val context: FusionRendererContext
) : FrameDispatcher {
    private var previousTimestamp = 0L

    // VSync is driven by ArkTS RenderNode callbacks; background heartbeat is unsafe.
    override fun shouldRunBackgroundHeartbeat(): Boolean = false

    // RenderNode-based pipeline does not use EGL; no post-draw flush needed.
    override fun requiresPostDrawFlush(): Boolean = false

    override fun invalidate() {
        if (
            !container.isActive() ||
            container.surfaceCallbacksClosed ||
            container.nativeSurfaceHasBeenDestroyed ||
            container.fusionRendererInvalid
        ) return
        container.fusionRendererInvalid = true
        context.beginPostFrameCallbackTrace()
        context.frameMgr?.postFrameCallback()
        if (context.frameMgr == null) {
            context.cancelPostFrameCallbackTrace()
            kLog.w("FusionRendererFrameDispatcher invalidate skipped: frameMgr is null")
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    override fun onFrame(timestamp: Long, targetTimestamp: Long) {
        OhosTrace.traceSync("ui", "fusion_renderer", "on_frame") {
            val now = currentNanoTime()
            val frameDelta =
                if (timestamp > 0L && previousTimestamp > 0L) timestamp - previousTimestamp else 0L
            val dispatchDelay = if (timestamp > 0L) now - timestamp else 0L
            OhosTrace.traceValue("ui", "fusion_renderer", "timestamp", timestamp, "ns")
            OhosTrace.traceValue(
                "ui",
                "fusion_renderer",
                "target_timestamp",
                targetTimestamp,
                "ns",
            )
            OhosTrace.traceValue("ui", "fusion_renderer", "frame_delta", frameDelta, "ns")
            OhosTrace.traceValue(
                "ui",
                "fusion_renderer",
                "now_minus_timestamp",
                dispatchDelay,
                "ns",
            )
            OhosTrace.traceValue(
                "ui",
                "fusion_renderer",
                "render_node_id",
                context.renderNodeId?.toLong() ?: 0L,
                "id",
            )
            if (timestamp > 0L) previousTimestamp = timestamp
            if (
                !container.isActive() ||
                container.surfaceCallbacksClosed ||
                container.nativeSurfaceHasBeenDestroyed
            ) return
            container.mediator?.onFusionFrameStarted()
            container.fusionRendererPendingOnIdle = true
            if (!container.fusionRendererInvalid) return
            container.fusionRendererInvalid = false
            container.fusionRendererVsyncTimeStamp = timestamp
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
        context.cancelPostFrameCallbackTrace()
    }
}

internal class FusionRendererDrawPipeline(
    private val container: ComposeArkUIViewContainer
) : DrawPipeline {
    override fun onDraw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long) {
        if (
            !container.isActive() ||
            container.surfaceCallbacksClosed ||
            container.nativeSurfaceHasBeenDestroyed
        ) return
        container.mediator?.onDraw(canvas, id, container.fusionRendererVsyncTimeStamp, targetTimestamp)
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
    // not). The CALLER (KeyboardVisibilityListenerImpl) defers this and cancels it when a
    // keyboardWillShow arrives shortly after, so a secure<->normal keyboard switch (HarmonyOS
    // emits HIDE then SHOW) does NOT clear focus; only a real external close runs it.
    override fun onKeyboardHide(focusManager: ComposeSceneFocusManager) {
        InputMethodManager.invalidateExternalSession()
        focusManager.releaseFocus()
    }

    // Fusion / unified rendering animates the inset to follow the keyboard slide; skia snaps.
    override fun shouldAnimateKeyboardInset(): Boolean = true
}

internal class FusionRendererContentBindingStrategy : ContentBindingStrategy {
    override fun onMediatorCreated(mediator: ComposeSceneMediator, content: @Composable () -> Unit) = Unit

    override fun onFirstSurfaceChanged(mediator: ComposeSceneMediator, content: @Composable () -> Unit) {
        mediator.setContent(content)
    }
}

internal class FusionRendererMediatorDelegate(
    private val controller: InternalArkUIViewController,
    private val sceneProvider: () -> ComposeScene,
    private val frameRecomposer: FrameRecomposer,
    private val renderingScope: SingleComposeSceneRenderingScope,
) : MediatorRenderDelegate {
    override fun setRenderSize(width: Int, height: Int) = Unit

    override fun draw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long) {
        if (canvas == null) return

        val scene = sceneProvider()
        try {
            drawScene(canvas, scene, timestamp, targetTimestamp)
        } catch (e: Throwable) {
            controller.invalidate()
        }
    }

    private fun drawScene(
        canvas: Canvas,
        scene: ComposeScene,
        timestamp: Long,
        targetTimestamp: Long
    ) {
        val now = currentNanoTime()
        val frameTime = when {
            timestamp > 0L -> timestamp
            targetTimestamp > 0L -> targetTimestamp
            else -> now
        }
        OhosTrace.traceValue("ui", "fusion_renderer", "selected_frame_time", frameTime, "ns")
        OhosTrace.traceValue(
            "ui",
            "fusion_renderer",
            "draw_start_minus_frame_time",
            now - frameTime,
            "ns",
        )
        with(renderingScope) {
            scene.render(frameRecomposer, canvas.asComposeCanvas(), frameTime)
        }
    }

    override fun dispose() = Unit
    override fun resetSurface() = Unit
    override fun close() = Unit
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
