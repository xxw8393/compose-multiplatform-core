/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_registerFusionAccessibilityRenderNode
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.call
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.platform.accessibility.AccessibilityExportTreeBindingManager
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.staticCFunction
import org.jetbrains.skia.impl.SkikoOverlayExports
import org.jetbrains.skiko.ArkTsContext
import org.jetbrains.skiko.CRenderNode
import org.jetbrains.skiko.JsRenderNode
import org.jetbrains.skiko.RenderNode
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

internal val FUSION_RENDERER_VIEW_MAP = HashMap<Int, ComposeArkUIViewContainer>()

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
        OhosTrace.traceSync("FusionRendererContext:buildArkUIView") {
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
    val renderNodeUIView = FUSION_RENDERER_VIEW_MAP[id] ?: run {
        kLog.w("fusionRendererNodeDrawCallback: no view for id=$id in VIEW_MAP")
        return
    }
    // Overlay puncture: makeFromNative lives on fusion Companion extension; call the
    // api-base SkikoOverlayExports so both/api+overlay compiles without relying on
    // extension import visibility across unique_name boundaries.
    renderNodeUIView.onDraw(SkikoOverlayExports.makeUnmanagedCanvas(canvas.rawValue), 0, 0)
    ChoreographerManager.onRenderNodeRedrawFinished(id)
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
    ArkTsContext.initRatio(ratio.toFloat())
    JsRenderNode.initJsRenderNodeContext(nodeConstructor, statusModifyConstructor, staticCFunction(::fusionRendererNodeDrawCallback))
    updateFusionRendererPixelRatio(ratio)
    CRenderNode.setCAPIFixed(fixed)
}

internal fun updateFusionRendererPixelRatio(ratio: Double) {
    JsRenderNode.setPixelRatio(ratio)
}

internal fun syncFusionRendererDensityAfterConfigurationChange(
    container: ComposeArkUIViewContainer,
    surfaceWidth: Int,
    surfaceHeight: Int,
) {
    // Called only from Fusion SurfaceLifecycleHandler. Resolve context first so JsRenderNode is
    // never touched when context is unavailable (avoids IrLinkageError with skia-only skiko).
    val ctx = getOrCreateFusionRendererContext(container) ?: return
    val ratio = container.rawDensity.toDouble()
    updateFusionRendererPixelRatio(ratio)
    kLog.d(
        "syncFusionRendererDensityAfterConfigurationChange[v3-forceResize] ratio=$ratio " +
            "surface=${surfaceWidth}x$surfaceHeight"
    )
    if (surfaceWidth > 0 && surfaceHeight > 0) {
        // Some fused-renderer stacks keep an internal "same size" short-circuit while density
        // changed but px size remains unchanged. Force a tiny resize pulse to break the cache,
        // then restore the real size so vp<->px mapping is recalculated with latest ratio.
        val pulseWidth = if (surfaceWidth > 1) surfaceWidth - 1 else surfaceWidth + 1
        ctx.resize(pulseWidth, surfaceHeight)
        ctx.resize(surfaceWidth, surfaceHeight)
    }
    ctx.notifyRedraw()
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

    private val uiDvsyncLease = FusionRendererUiDvsyncLease(container.hashCode())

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

    @OptIn(ExperimentalForeignApi::class)
    private fun registerAccessibilityRootNode(cRenderNode: CRenderNode?) {
        if (accessibilityRootNodeRegistered) return
        val nodePtr = cRenderNode?.ptr?.toLong()
        if (nodePtr == null || nodePtr == 0L) {
            kLog.w("FusionAccessibility:", "root node unavailable", container.id)
            return
        }
        memScoped {
            androidx_compose_ui_arkui_utils_registerFusionAccessibilityRenderNode(
                container.id.cstr.ptr,
                nodePtr
            )
        }
        accessibilityRootNodeRegistered = true
        kLog.d("FusionAccessibility:", "root node registered", container.id, cRenderNode.id)
        // Owner may appear after ExportTree already tried Bind (-10002); retry pending records.
        AccessibilityExportTreeBindingManager.retryPendingBinds(container.id)
    }

    @OptIn(ExperimentalForeignApi::class)
    fun draw(canvas: napi_value) {
        (renderNode as? JsRenderNode)?.draw(canvas)
    }

    @OptIn(ExperimentalForeignApi::class)
    fun getJsNode(): napi_value? =
        (renderNode as? JsRenderNode)?.getJsNode()

    fun notifyRedraw() {
        OhosTrace.tracePoint("FusionRendererContext:notifyRedraw")
        renderNode?.notifyRedraw()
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

    @OptIn(ExperimentalForeignApi::class)
    fun onSurfaceDestroyed() {
        uiDvsyncLease.dispose()
        frameMgr?.onDispose()
        frameMgr = null
        FUSION_RENDERER_VIEW_MAP.remove(renderNode?.id)
        if (accessibilityRootNodeRegistered) {
            androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
                .onNodeHandleReleased(container.id)
            memScoped {
                androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle(container.id.cstr.ptr)
            }
            kLog.d("FusionAccessibility:", "root node unregistered", container.id)
        }
        accessibilityRootNodeRegistered = false
        container.rendererBackendContext = null
    }
}
