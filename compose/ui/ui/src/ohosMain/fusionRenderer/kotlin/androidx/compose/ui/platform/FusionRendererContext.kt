/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_registerFusionAccessibilityRenderNode
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.interop.TraceChainToken
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.call
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.ArkTsContext
import org.jetbrains.skiko.CRenderNode
import org.jetbrains.skiko.JsRenderNode
import org.jetbrains.skiko.RenderNode
import org.jetbrains.skiko.currentNanoTime
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

internal val FUSION_RENDERER_VIEW_MAP = HashMap<Int, ComposeArkUIViewContainer>()
private val FUSION_RENDERER_FRAME_TRACE_TOKENS = HashMap<Int, ArrayDeque<TraceChainToken>>()
private val FUSION_RENDERER_DRAW_TRACE_TOKENS = HashMap<Int, ArrayDeque<TraceChainToken>>()

private fun HashMap<Int, ArrayDeque<TraceChainToken>>.enqueue(id: Int, token: TraceChainToken) {
    getOrPut(id) { ArrayDeque() }.addLast(token)
}

private fun HashMap<Int, ArrayDeque<TraceChainToken>>.endOldest(id: Int) {
    val tokens = get(id) ?: return
    OhosTrace.endChain(tokens.removeFirst())
    if (tokens.isEmpty()) remove(id)
}

private fun HashMap<Int, ArrayDeque<TraceChainToken>>.endNewest(id: Int) {
    val tokens = get(id) ?: return
    OhosTrace.endChain(tokens.removeLast())
    if (tokens.isEmpty()) remove(id)
}

private fun HashMap<Int, ArrayDeque<TraceChainToken>>.endAll(id: Int) {
    remove(id)?.forEach { token -> OhosTrace.endChain(token) }
}
private fun napi_value.getFrameManager(): FrameManager =
    JsImportFrameManager(JsEnv.createReference(this))

private class JsImportFrameManager(private var instance: napi_ref?) : FrameManager {

    override fun postFrameCallback() {
        this.instance?.call("postFrameCallback")
    }

    override fun enableFrameCallback(id: Int) {
        this.instance?.call("enableFrameCallback", id.nApiValue())
    }

    override fun disableFrameCallback(id: Int) {
        this.instance?.call("disableFrameCallback", id.nApiValue())
    }

    override fun buildArkUIView(view: ArkUIView) {
        val arkUIView = this.instance.call("buildView", view.name.nApiValue(), view.parameter.jsValue)
        OhosTrace.traceSync("bindJs") {
            view.bindJs(arkUIView)
        }
    }

    override fun buildNativeView(): napi_value {
        val nativeView = this.instance.call("buildNativeView")
        return nativeView!!
    }

    override fun onDispose() {
        this.instance?.call("onDispose")
        JsEnv.deleteReference(this.instance)
        this.instance = null
    }
}

@OptIn(ExperimentalForeignApi::class)
fun fusionRendererNodeDrawCallback(id: Int, canvas: COpaquePointer) {
    FUSION_RENDERER_FRAME_TRACE_TOKENS.endOldest(id)
    FUSION_RENDERER_DRAW_TRACE_TOKENS.endOldest(id)
    val renderNodeUIView = FUSION_RENDERER_VIEW_MAP[id] ?: run {
        kLog.w("fusionRendererNodeDrawCallback: no view for id=$id in VIEW_MAP")
        return
    }
    val frameTime = currentNanoTime()
    OhosTrace.traceSync("ui", "fusion_renderer", "draw_callback") {
        OhosTrace.traceValue(
            "ui",
            "fusion_renderer",
            "draw_callback_timestamp",
            frameTime,
            "ns",
        )
        renderNodeUIView.onDraw(Canvas.makeFromNative(canvas.rawValue), frameTime, frameTime)
    }
}

private fun BasicArkUIViewController.fusionRendererContext(): FusionRendererContext? =
    (this as? ComposeArkUIViewContainer)?.rendererBackendContext as? FusionRendererContext

@OptIn(ExperimentalForeignApi::class)
internal fun fusionRendererDraw(controller: BasicArkUIViewController, canvas: napi_value) {
    controller.fusionRendererContext()?.draw(canvas)
}

@OptIn(ExperimentalForeignApi::class)
internal fun fusionRendererGetJsNode(controller: BasicArkUIViewController): napi_value? =
    controller.fusionRendererContext()?.getJsNode()

@OptIn(ExperimentalForeignApi::class)
internal fun fusionRendererInitNode(
    controller: BasicArkUIViewController,
    enableCApi: Boolean,
    rootContent: napi_value?,
    frameMgr: napi_value?
) {
    val container = controller as? ComposeArkUIViewContainer ?: return
    getOrCreateFusionRendererContext(container)?.initNode(enableCApi, rootContent, frameMgr)
}

@OptIn(ExperimentalForeignApi::class)
internal fun initFusionRendererContext(
    env: napi_env,
    nodeConstructor: napi_value,
    statusModifyConstructor: napi_value,
    ratio: Double,
    fixed: Boolean
) {
    ArkTsContext.initEnv(env)
    JsRenderNode.initJsRenderNodeContext(nodeConstructor, statusModifyConstructor, staticCFunction(::fusionRendererNodeDrawCallback))
    JsRenderNode.setPixelRatio(ratio)
    CRenderNode.setCAPIFixed(fixed)
}

internal fun getOrCreateFusionRendererContext(container: ComposeArkUIViewContainer): FusionRendererContext? =
    if (!isFusionRenderer()) null
    else (container.rendererBackendContext as? FusionRendererContext)
        ?: FusionRendererContext(container).also { container.rendererBackendContext = it }

@OptIn(ExperimentalForeignApi::class)
private fun createRenderNode(enableCApi: Boolean, rootContent: napi_value?): RenderNode? {
    ArkTsContext.initEnv(JsEnv.env())
    return if (enableCApi && rootContent != null) {
        CRenderNode(rootContent)
    } else {
        if (!JsRenderNode.isContextReady) return null
        JsRenderNode()
    }
}

internal class FusionRendererContext(
    private val container: ComposeArkUIViewContainer
) : FusionRendererState {
    override var enableCApi: Boolean = false
        private set

    internal var renderNode: RenderNode? = null
        private set

    private val uiDvsyncLease = FusionRendererUiDvsyncLease()

    override val renderNodeId: Int?
        get() = renderNode?.id

    override val frameMgrInitialized: Boolean
        get() = frameMgr != null

    internal var frameMgr: FrameManager? = null
        private set

    private var accessibilityRootNodeRegistered = false

    @OptIn(ExperimentalForeignApi::class)
    fun initNode(enableCApi: Boolean, rootContent: napi_value?, frameMgr: napi_value?) {
        if (renderNode == null) {
            this.enableCApi = enableCApi
            renderNode = createRenderNode(enableCApi, rootContent)?.also { node ->
                FUSION_RENDERER_VIEW_MAP[node.id] = container
            }
            if (renderNode == null) {
                error("Fusion renderer init failed: renderNode is null after createRenderNode")
            }
            if (enableCApi) {
                registerAccessibilityRootNode(renderNode as? CRenderNode)
            }
        }
        if (this.frameMgr == null && frameMgr != null) {
            this.frameMgr = frameMgr.getFrameManager()
        }
    }

    private fun registerAccessibilityRootNode(cRenderNode: CRenderNode?) {
        if (accessibilityRootNodeRegistered) return
        val nodePtr = cRenderNode?.ptr?.toLong()
        if (nodePtr == null || nodePtr == 0L) {
            kLog.w("FusionAccessibility:", "root node unavailable", container.id)
            return
        }
        androidx_compose_ui_arkui_utils_registerFusionAccessibilityRenderNode(
            container.id,
            nodePtr
        )
        accessibilityRootNodeRegistered = true
        kLog.d("FusionAccessibility:", "root node registered", container.id, cRenderNode.id)
    }

    @OptIn(ExperimentalForeignApi::class)
    fun draw(canvas: napi_value) {
        (renderNode as? JsRenderNode)?.draw(canvas)
    }

    @OptIn(ExperimentalForeignApi::class)
    fun getJsNode(): napi_value? =
        (renderNode as? JsRenderNode)?.getJsNode()

    fun notifyRedraw() {
        OhosTrace.tracePoint("ui", "fusion_renderer", "notify_redraw")
        val id = renderNodeId
        if (id != null) {
            FUSION_RENDERER_DRAW_TRACE_TOKENS.enqueue(
                id,
                OhosTrace.beginChain("ui", "fusion_renderer", "notify_to_draw")
            )
        }
        try {
            renderNode?.notifyRedraw()
        } catch (throwable: Throwable) {
            if (id != null) {
                FUSION_RENDERER_DRAW_TRACE_TOKENS.endNewest(id)
            }
            throw throwable
        }
    }

    fun beginPostFrameCallbackTrace() {
        val id = renderNodeId ?: return
        FUSION_RENDERER_FRAME_TRACE_TOKENS.enqueue(
            id,
            OhosTrace.beginChain("ui", "fusion_renderer", "post_frame_callback_to_draw")
        )
    }

    fun cancelPostFrameCallbackTrace() {
        val id = renderNodeId ?: return
        FUSION_RENDERER_FRAME_TRACE_TOKENS.endNewest(id)
    }

    fun resize(width: Int, height: Int) {
        (renderNode as? CRenderNode)?.reSize(width, height)
    }

    fun bindUiDvsyncContext(uiContext: napi_value) {
        uiDvsyncLease.bindContext(uiContext)
    }

    fun setUiDvsyncSwitchForFling(enable: Boolean) {
        if (enable) {
            uiDvsyncLease.acquire()
        } else {
            uiDvsyncLease.release()
        }
    }

    fun onSurfaceDestroyed() {
        uiDvsyncLease.dispose()
        frameMgr?.onDispose()
        frameMgr = null
        renderNode?.id?.let { id ->
            FUSION_RENDERER_FRAME_TRACE_TOKENS.endAll(id)
            FUSION_RENDERER_DRAW_TRACE_TOKENS.endAll(id)
            FUSION_RENDERER_VIEW_MAP.remove(id)
        }
        if (accessibilityRootNodeRegistered) {
            androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle(container.id)
            kLog.d("FusionAccessibility:", "root node unregistered", container.id)
        }
        accessibilityRootNodeRegistered = false
        container.rendererBackendContext = null
    }
}
