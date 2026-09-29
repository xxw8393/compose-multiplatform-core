/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class
)
package androidx.compose.ui.interop.arkc

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.C2AActiveInner
import androidx.compose.ui.arkui.RequestDisallowInterceptTouchEvent
import androidx.compose.ui.arkui.nestedscroll.C2AInnerMarkerConnection
import androidx.compose.ui.arkui.pointerInteropPlaceholderFilterC2ADriverRenderNode
import androidx.compose.ui.arkui.pointerInteropPlaceholderFilterRenderNode
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.interop.LocalArkUIInteropContext
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.interop.InteropViewPainter
import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.platform.accessibility.AccessibilityExportTreeInterop
import androidx.compose.ui.platform.accessibility.nextAccessibilityExportTreeInstanceId
import androidx.compose.ui.interop.nextExtNodeId
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsFunction
import androidx.compose.ui.napi.asFloat
import androidx.compose.ui.napi.call
import androidx.compose.ui.napi.get
import androidx.compose.ui.napi.js
import androidx.compose.ui.napi.jsFunction
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.napi.set
import androidx.compose.ui.platform.CApiNestedScrollHook
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalEnableCApi
import androidx.compose.ui.platform.isNestedScrollEnabledByApi
import androidx.compose.ui.platform.nestedScrollSupport
import androidx.compose.ui.platform.LocalFrameManager
import androidx.compose.ui.platform.LocalRootNodeId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skiko.ExternalRenderNode
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

private fun buildArkUILayoutConstraint(constraints: Constraints): napi_value =
    js {
        fun size(width: Int, height: Int) = js {
            "width"(width)
            "height"(height)
        }.jsValue

        "minSize"(size(constraints.minWidth, constraints.minHeight))
        "maxSize"(size(constraints.maxWidth, constraints.maxHeight))
        "percentReference"(size(constraints.maxWidth, constraints.maxHeight))
    }.jsValue!!

private fun bindNativeViewMapFrameNodePos(
    nativeViewRef: napi_ref,
    externalRenderNode: ExternalRenderNode
): JsFunction<Any, napi_value?> {
    nativeViewRef["mapFrameNodePos"] = null
    val jsMapFrameNodePos = jsFunction<Any, Int?, Int?, Double?, Double?, napi_value?>(null) { _, _, x, y ->
        if (x == null || y == null) {
            return@jsFunction JsEnv.getUndefined()
        }
        val (px, py) = externalRenderNode.mapPointFromGlobal(x, y)
        val arr = JsEnv.createArray(2)
        JsEnv.setElement(arr, 0, px.nApiValue())
        JsEnv.setElement(arr, 1, py.nApiValue())
        arr
    }
    nativeViewRef["mapFrameNodePos"] = jsMapFrameNodePos.jsValue
    return jsMapFrameNodePos
}

private fun asPositiveInt(value: napi_value?): Int? =
    value.asFloat()?.takeIf { !it.isNaN() && it.isFinite() && it > 0f }?.toInt()

private fun resolveNativeViewLayoutSize(
    constraints: Constraints,
    nativeViewRef: napi_ref,
    fallbackSize: IntSize
): IntSize {
    val width = asPositiveInt(nativeViewRef["measuredWidth"])
        ?.coerceIn(constraints.minWidth, constraints.maxWidth)
        ?: fallbackSize.width
    val height = asPositiveInt(nativeViewRef["measuredHeight"])
        ?.coerceIn(constraints.minHeight, constraints.maxHeight)
        ?: fallbackSize.height
    return IntSize(width, height)
}

@Composable
internal fun <T : ArkUINativeView> ArkUINativeViewRenderNode(
    factory: () -> T,
    modifier: Modifier,
    update: (T) -> Unit = {},
    background: Color = Color.Unspecified,
    onRelease: (T) -> Unit = {},
    interactive: Boolean = true,
    stopPropagation: Boolean = false,
    nestedScrollConnection: NestedScrollConnection? = null
) {
    val enableCApi = LocalEnableCApi.current
    val rootNodeId = LocalRootNodeId.current
    val frameMgr = LocalFrameManager.current
    val interopContext = LocalArkUIInteropContext.current
    val nestedScrollSupport = nestedScrollSupport()
    val density = LocalDensity.current.density
    val currentUpdate = rememberUpdatedState(update)
    val applyUpdate = remember {
        { component: T ->
            val update = Snapshot.withoutReadObservation { currentUpdate.value }
            update(component)
            Snapshot.withoutReadObservation {
                component.needMeasure()
                component.needLayout()
                component.needRender()
            }
        }
    }

    val embeddedInteropComponent = remember {
        EmbeddedNativeViewRenderNode(onRelease).also { interop ->
            interop.component = factory().also {
                interop.wrappingView.interopView = it
            }
        }
    }
    // Delegates to NestedScrollSupport strategy: fusion impl registers FRAME_BEGIN /
    // WILL_SCROLL receiver via installCApiNestedScroll; skia impl returns null. Installed
    // after embeddedInteropComponent construction and before Layout modifier is applied —
    // the dispatcher must be ready before Modifier.nestedScroll consumes it.
    // C→A same-axis driver mode (opt-in via Modifier.arkUIC2AInner()): the outer Compose LazyColumn
    // owns the gesture+fling and drives this inner CAPI Scroll via NODE_SCROLL_BY (see C2ACApiDriver).
    // The inner gets enableScrollInteraction(false) and is NOT a Compose nested-scroll participant —
    // it installs neither the FRAME_BEGIN/WILL_SCROLL bridge nor a Modifier.nestedScroll dispatcher.
    // [API17 compat] Gate by device API: below MIN_NESTED_SCROLL_API the outer connection is NoOp (it
    // won't drive), so we must NOT disableInteraction here or the inner freezes — fall back to the
    // inner's native CAPI scrolling. Mirrors the nestedScrollSupport() NoOp gate.
    val isC2ADriver = nestedScrollConnection === C2AInnerMarkerConnection && isNestedScrollEnabledByApi()
    val c2aDriver: C2ACApiDriver? = remember(embeddedInteropComponent, isC2ADriver, density) {
        val handle = embeddedInteropComponent.component.handle
        if (isC2ADriver && handle != null) {
            C2ACApiDriver(handle, density).also { it.disableInteraction() }
        } else null
    }
    val nestedScrollHook: CApiNestedScrollHook? = remember(embeddedInteropComponent, nestedScrollConnection, density) {
        val handle = embeddedInteropComponent.component.handle
        if (handle != null && nestedScrollConnection != null && !isC2ADriver) {
            nestedScrollSupport.installCApi(handle, density)
        } else null
    }
    val nestedScrollDispatcher: NestedScrollDispatcher? = nestedScrollHook?.dispatcher
    // Clear the global active-inner when this inner is disposed/recycled (e.g. an outer LazyColumn
    // recycles it mid-fling), so the fling's async frames don't drive a freed CAPI handle.
    val c2aComponent = embeddedInteropComponent.component
    if (isC2ADriver) {
        DisposableEffect(c2aComponent) {
            onDispose { C2AActiveInner.clearIf(c2aComponent) }
        }
    }
    val nativeViewRef = remember { requireNotNull(JsEnv.createReference(frameMgr.buildNativeView())) }
    val composeId = (LocalArkUIViewController.current as? InternalArkUIViewController)?.id ?: ""
    val exportTreeInstanceId = remember { nextAccessibilityExportTreeInstanceId() }
    val exportTreeModifier = AccessibilityExportTreeInterop.placeholderSemanticsModifier(exportTreeInstanceId)
    val extNodeId = remember { nextExtNodeId() }
    remember(nativeViewRef, enableCApi, rootNodeId, extNodeId) {
        ExternalRenderNode.mountHandleToNodeContent(
            nativeViewRef["nodeContent"]!!,
            embeddedInteropComponent.component.handle!!
        )
        if (enableCApi) {
            nativeViewRef["rootNodeId"] = rootNodeId.nApiValue()
            nativeViewRef["extNodeId"] = extNodeId.nApiValue()
        }
    }
    val externalRenderNode = remember(nativeViewRef, enableCApi, rootNodeId, extNodeId) {
        val node = if (enableCApi) {
            ExternalRenderNode.makeForCApi(rootNodeId, extNodeId, nativeViewRef.call("getFrameNode")!!)
        } else {
            ExternalRenderNode.makeForArkTs(nativeViewRef.call("getRenderNode")!!)
        }
        requireNotNull(node) {
            "ArkUINativeViewPainter init failed: empty nativeArkUIView"
        }
        if (stopPropagation) {
            nativeViewRef.call("setStopPropagation")
        }
        if (exportTreeInstanceId >= 0L) {
            AccessibilityExportTreeInterop.registerExportedRootFromArkUIView(
                composeId = composeId,
                interopInstanceId = exportTreeInstanceId,
                jsArkUIViewRef = nativeViewRef,
            )
        }
        node
    }
    val jsMapFrameNodePos = remember(nativeViewRef, externalRenderNode) {
        bindNativeViewMapFrameNodePos(nativeViewRef, externalRenderNode)
    }
    // Disallow-intercept relay: ArkTS PanGestureDetector → NAPI → Compose filter sink.
    // The sink slot is filled by pointerInteropPlaceholderFilterRenderNode's bindRequestDisallow
    // (below); registering the NAPI function once and reading the sink each call avoids
    // re-registering on every recomposition.
    val disallowSink = remember { object { var value: RequestDisallowInterceptTouchEvent? = null } }
    val jsOnRequestDisallow = remember(nativeViewRef) {
        val js = jsFunction(embeddedInteropComponent.component) { disallow: Boolean? ->
            disallow?.let { disallowSink.value?.invoke(it) }
        }
        nativeViewRef["onRequestDisallowInterceptTouchEvent"] = js.jsValue
        js
    }
    val painter = remember(externalRenderNode) {
        ArkUINativeViewPainter(externalRenderNode)
    }

    Layout({}, modifier = modifier.then(exportTreeModifier)
        .let { mod ->
            if (nestedScrollConnection != null && nestedScrollDispatcher != null) {
                mod.nestedScroll(nestedScrollConnection, nestedScrollDispatcher)
            } else mod
        }
        .drawBehind {
            if (background != Color.Unspecified) drawRect(background)
        }
        .paint(painter)
        .trackArkUINativeInteropRenderNode(view = nativeViewRef).let {
            if (interactive) {
                if (isC2ADriver && c2aDriver != null) {
                    // C→A driver: register the native NODE_SCROLL_BY drive into C2AActiveInner on DOWN;
                    // outer LazyColumn intercepts the drag on slop and drives this inner via onPreScroll.
                    it.pointerInteropPlaceholderFilterC2ADriverRenderNode(
                        view = nativeViewRef,
                        bindRequestDisallow = { sink -> disallowSink.value = sink },
                        owner = c2aComponent,
                        drive = c2aDriver::drive
                    )
                } else {
                    it.pointerInteropPlaceholderFilterRenderNode(
                        view = nativeViewRef,
                        bindRequestDisallow = { sink -> disallowSink.value = sink },
                        stopPropagation = stopPropagation
                    )
                }
            } else {
                it
            }
        }
        , measurePolicy = { _, constraints ->
        nativeViewRef.call("measure", buildArkUILayoutConstraint(constraints))

        with(embeddedInteropComponent.wrappingView) {
            measure(constraints)
            val layoutSize = resolveNativeViewLayoutSize(constraints, nativeViewRef, measuredSize)
            painter.srcSize = layoutSize
            layout(layoutSize.width, layoutSize.height) {}
        }
    })

    DisposableEffect(Unit) {
        embeddedInteropComponent.updater = Updater(embeddedInteropComponent.component, applyUpdate) {
            interopContext.deferAction(action = it)
        }

        // nestedScrollHook was registered in the remember block above (fusion path).
        // This block only handles lifecycle dispose.

        onDispose {
            if (exportTreeInstanceId >= 0L) {
                AccessibilityExportTreeInterop.release(exportTreeInstanceId)
            }
            nestedScrollHook?.dispose()
            nativeViewRef["mapFrameNodePos"] = null
            jsMapFrameNodePos.dispose()
            nativeViewRef["onRequestDisallowInterceptTouchEvent"] = null
            jsOnRequestDisallow.dispose()
            // externalRenderNode.closeAndThen {
            // TODO 1.12: Restore closeAndThen once Skiko provides a disposal completion callback.
            // Temporarily queue cleanup after close; native finalization is not guaranteed.
            externalRenderNode.close()
            Dispatchers.Main.dispatch(EmptyCoroutineContext) {
                try {
                    nativeViewRef.call("dispose")
                } finally {
                    try {
                        JsEnv.deleteReference(nativeViewRef)
                    } finally {
                        embeddedInteropComponent.dispose()
                    }
                }
            }
        }
    }
}

internal class EmbeddedNativeViewRenderNode<T : Any>(
    private val onRelease: (T) -> Unit
) {
    val wrappingView = InteropWrapper().apply {
        offset = Offset.Infinite
    }
    lateinit var component: T
    lateinit var updater: Updater<T>

    fun dispose() {
        wrappingView.onRequestReMeasure = null
        wrappingView.interopView = null
        wrappingView.dispose()
        if (this::updater.isInitialized) {
            updater.dispose()
        }
        if (this::component.isInitialized) {
            onRelease(component)
        }
    }
}

class ArkUINativeViewPainter(
    externalRenderNode: ExternalRenderNode,
    srcOffset: IntOffset = IntOffset.Zero,
) : InteropViewPainter(srcOffset) {
    init {
        this.externalRenderNode = externalRenderNode
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ArkUINativeViewPainter) return false
        return hasSameBaseFields(other)
    }

    override fun toString(): String {
        return "ArkUINativeViewPainter(externalRenderNode=$externalRenderNode, srcOffset=$srcOffset, srcSize=$srcSize, " +
            "filterQuality=$filterQuality)"
    }
}
