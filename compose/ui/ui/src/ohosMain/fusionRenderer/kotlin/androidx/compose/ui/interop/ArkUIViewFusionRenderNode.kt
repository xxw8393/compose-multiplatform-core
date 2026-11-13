/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:OptIn(
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class
)

package androidx.compose.ui.interop

import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.platform.accessibility.AccessibilityExportTreeInterop
import androidx.compose.ui.platform.accessibility.nextAccessibilityExportTreeInstanceId

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReusableComposeNode
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.bindExternalRenderNode
import androidx.compose.ui.arkui.pointerInteropFilterRenderNode
import androidx.compose.ui.arkui.pointerInteropFilterC2ADriver
import androidx.compose.ui.arkui.C2AActiveInner
import androidx.compose.ui.arkui.nestedscroll.C2AInnerMarkerConnection
import androidx.compose.ui.arkui.trackUIKitInteropRenderNode
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.platform.isNestedScrollEnabledByApi
import androidx.compose.ui.platform.nestedScrollSupport
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.materializerOf
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.call
import androidx.compose.ui.napi.js
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.napi.set
import androidx.compose.ui.node.ComposeUiNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalEnableCApi
import androidx.compose.ui.platform.LocalFrameManager
import androidx.compose.ui.platform.LocalRootNodeId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.FrameManager
import kotlinx.atomicfu.atomic
import org.jetbrains.skiko.ExternalRenderNode

private val STUB_CALLBACK_WITH_RECEIVER: Any.() -> Unit = {}

private const val MaxLayoutDimensionInList = 4096

private val extNodeIdCounter = atomic(0)

internal fun nextExtNodeId(): Int = extNodeIdCounter.getAndIncrement()

private fun Int.limitSizeWhenExceeds(limit: Int, target: Int?): Int =
    if (this < limit) this else (target ?: limit)

@Composable
private fun PlaceInteropLayout(modifier: Modifier, measurePolicy: MeasurePolicy) {
    val compositeKeyHash = currentCompositeKeyHash
    val localMap = currentComposer.currentCompositionLocalMap
    ReusableComposeNode<ComposeUiNode, Applier<Any>>(
        factory = ComposeUiNode.Constructor,
        update = {
            set(measurePolicy, ComposeUiNode.SetMeasurePolicy)
            set(localMap, ComposeUiNode.SetResolvedCompositionLocals)
            @OptIn(ExperimentalComposeUiApi::class)
            set(compositeKeyHash, ComposeUiNode.SetCompositeKeyHash)
        },
        skippableUpdate = materializerOf(modifier),
        content = {}
    )
}

/**
 * Used for attaching ArkUIView to ArkTs RenderNode tree
 *
 * @param factory The block creating the [ArkUIView] to be composed.
 * @param modifier The modifier to be applied to the layout. Size should be specified in modifier.
 * Modifier may contains crop() modifier with different shapes.
 * @param update A callback to be invoked after the layout is inflated.
 * @param background A color of [ArkUIView] background wrapping the view created by [factory].
 * @param onRelease A callback invoked as a signal that this view instance has exited the
 * composition hierarchy entirely and will not be reused again. Any additional resources used by the
 * View should be freed at this time.
 * @param onResize May be used to custom resize logic.
 * @param interactive If true, then user touches will be passed to this ArkUIView
 * @param container Only applies to the stacked interop path. In the OHRender RenderNode path
 * layering follows Compose paint order and touch is bridged through Compose.
 */
@Composable
internal fun InternalArkUIViewRenderNode(
    name: String,
    modifier: Modifier,
    parameter: JsObject = js(),
    update: (JsObject) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    background: Color = Color.Unspecified,
    updater: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    onCreate: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    onRelease: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    interactive: Boolean = true,
    adaptiveParams: AdaptiveParams? = null,
    tag: String? = null,
    container: InteropContainer = InteropContainer.BACK,
    stopPropagation: Boolean = false,
    nestedScrollConnection: NestedScrollConnection? = null
) {
    // TODO: adapt UIKitView to reuse inside LazyColumn like in AndroidView:
    //  https://developer.android.com/reference/kotlin/androidx/compose/ui/viewinterop/package-summary#AndroidView(kotlin.Function1,kotlin.Function1,androidx.compose.ui.Modifier,kotlin.Function1,kotlin.Function1)
    val frameMgr = LocalFrameManager.current
    val enableCApi = LocalEnableCApi.current
    val rootNodeId = LocalRootNodeId.current
    val extNodeId = remember { nextExtNodeId() }
    val interopContext = LocalArkUIInteropContext.current
    val nestedScrollSupport = nestedScrollSupport()
    val currentOnCreate = rememberUpdatedState(onCreate)
    var layoutKey by remember { mutableStateOf(0) }
    var measuredSize: IntSize by remember { mutableStateOf(IntSize.Zero) }
    var lastFontScale: Float? by remember { mutableStateOf<Float?>(null) }
    val composeId = (LocalArkUIViewController.current as? androidx.compose.ui.arkui.InternalArkUIViewController)?.id ?: ""
    val exportTreeInstanceId = remember { nextAccessibilityExportTreeInstanceId() }
    val exportTreeModifier = AccessibilityExportTreeInterop.placeholderSemanticsModifier(exportTreeInstanceId)
    val embeddedInteropComponent = remember {
        EmbeddedArkUIViewRenderNode(
            frameMgr,
            onRelease,
            component = ArkUIView(
                name, parameter,
                onMeasured = { width, height ->
                    val newSize = IntSize(width, height)
                    if (newSize != measuredSize) {
                        measuredSize = newSize
                        layoutKey++
                    }
                },
                composeParameterUpdater = {
                    // Need more work. JsObject will be invalid when recomposing.
                    update(it)
                }
            ),
            composeId = composeId,
            extNodeId = extNodeId,
            parameter = parameter,
            tag = tag,
        )
    }
    // Delegates to NestedScrollSupport strategy: fusion impl calls installFusionNestedScroll
    // to register NAPI bridge and returns a dispatcher; skia impl returns null. Registration
    // must happen before buildArkUIView triggers onBindJsHooks — the externalRenderNode
    // remember block below calls buildArkUIView, so this ordering is safe.
    val nestedScrollDispatcher: NestedScrollDispatcher? = remember(embeddedInteropComponent, nestedScrollConnection) {
        if (nestedScrollConnection != null) {
            nestedScrollSupport.installArkUI(embeddedInteropComponent.component)
        } else null
    }
    // C→A same-axis driver mode (opt-in via Modifier.arkUIC2AInner()).
    // [API17 compat] Gate by device API: below MIN_NESTED_SCROLL_API the outer connection is NoOp, so
    // the C2A driver filter would never be driven — fall back to the default filter (native behavior).
    // Mirrors the nestedScrollSupport() NoOp gate.
    val isC2ADriver = nestedScrollConnection === C2AInnerMarkerConnection && isNestedScrollEnabledByApi()
    // C→A driver: clear the global active-inner when this inner is disposed/recycled (e.g. an outer
    // LazyColumn recycles it mid-fling), so the fling's async frames don't call into a freed view ref.
    if (isC2ADriver) {
        val c2aComponent = embeddedInteropComponent.component
        DisposableEffect(c2aComponent) {
            onDispose { C2AActiveInner.clearIf(c2aComponent) }
        }
    }
    val densityState = LocalDensity.current
    val density = densityState.density
    val controller = LocalArkUIViewController.current as? BasicArkUIViewController
    val windowOffsetPx = controller?.fusionWindowOffsetPx?.value ?: IntOffset.Zero
    val fontScale = densityState.fontScale

    LaunchedEffect(fontScale) {
        val previousFontScale = lastFontScale
        if (previousFontScale == null) {
            lastFontScale = fontScale
        } else if (previousFontScale != fontScale) {
            lastFontScale = fontScale
            measuredSize = IntSize.Zero
            layoutKey++
        }
    }

    val externalRenderNode = remember {
        embeddedInteropComponent.frameMgr.buildArkUIView(embeddedInteropComponent.component)
        val component = embeddedInteropComponent.component
        val node: ExternalRenderNode? = if (enableCApi) {
            component.jsArkUIViewRef["rootNodeId"] = rootNodeId.nApiValue()
            component.jsArkUIViewRef["extNodeId"] = extNodeId.nApiValue()
            ExternalRenderNode.makeForCApi(
                rootNodeId, extNodeId,
                component.jsArkUIViewRef.call("getFrameNode")!!
            )
        } else {
            ExternalRenderNode.makeForArkTs(
                component.jsArkUIViewRef.call("getRenderNode")!!
            )
        }
        requireNotNull(node) { "ArkUIViewPainter init failed: empty jsArkUIView" }
        component.bindExternalRenderNode(node)
        if (exportTreeInstanceId >= 0L) {
            AccessibilityExportTreeInterop.registerExportedRootFromArkUIView(
                composeId = composeId,
                interopInstanceId = exportTreeInstanceId,
                jsArkUIViewRef = component.jsArkUIViewRef,
            )
        }
        node
    }

    val painter = remember {
        ArkUIViewPainter(externalRenderNode)
    }
    // Compose paints the external node at its surface-relative position, while
    // ArkUI's Web selection overlay queries the native node's window position.
    // Keep the two positions aligned without changing touch hit-test coordinates.
    val interopOriginPx = remember(externalRenderNode) { floatArrayOf(Float.NaN, Float.NaN) }
    SideEffect {
        if (enableCApi && interopOriginPx[0].isFinite() && interopOriginPx[1].isFinite()) {
            val position = interopWindowPositionPx(
                Offset(interopOriginPx[0], interopOriginPx[1]), windowOffsetPx
            )
            externalRenderNode.setWindowPosition(position.x, position.y)
        }
    }

    PlaceInteropLayout(
        modifier = modifier
            .then(if (enableCApi) Modifier.onGloballyPositioned { coordinates ->
                val origin = coordinates.localToRoot(Offset.Zero)
                val firstPlacement = interopOriginPx[0].isNaN()
                interopOriginPx[0] = origin.x
                interopOriginPx[1] = origin.y
                val position = interopWindowPositionPx(origin, windowOffsetPx)
                externalRenderNode.setWindowPosition(position.x, position.y)
                if (firstPlacement) {
                    kLog.i("FusionInteropWindow: root=$rootNodeId ext=$extNodeId " +
                        "originPx=$origin hostOffsetPx=${position - origin}")
                }
            } else Modifier)
            .then(exportTreeModifier)
            .let { currentModifier ->
                if (nestedScrollConnection != null && nestedScrollDispatcher != null) {
                    currentModifier.nestedScroll(nestedScrollConnection, nestedScrollDispatcher)
                } else {
                    currentModifier
                }
            }
            .drawBehind {
                if (background != Color.Unspecified) drawRect(background)
            }
            .paint(painter)
            .trackUIKitInteropRenderNode(embeddedInteropComponent.component.jsArkUIViewRef!!).let {
                if (interactive) {
                    // C→A same-axis driver mode (opt-in via Modifier.arkUIC2AInner()): the outer
                    // Compose scrollable owns drag+fling and drives this inner via onPreScroll
                    // (see C2AOuterNestedScroll.kt). Identity-matched so only opted-in inners switch;
                    // plain arkUINestedScroll users (e.g. S12) keep the default filter.
                    if (isC2ADriver) {
                        it.pointerInteropFilterC2ADriver(embeddedInteropComponent.component, stopPropagation)
                    } else {
                        it.pointerInteropFilterRenderNode(embeddedInteropComponent.component, stopPropagation)
                    }
                } else {
                    it
                }
            }
        ,
        measurePolicy = { _, constraints ->
            // Snapshot read only: layoutKey changes should remeasure without rebuilding modifier state.
            @Suppress("UNUSED_VARIABLE")
            val remeasureKey = layoutKey
            val contentMinHeight =
                if (constraints.hasBoundedHeight) constraints.minHeight else 0
            val localConstraints = Constraints(
                minWidth = constraints.minWidth,
                maxWidth = constraints.maxWidth,
                minHeight = contentMinHeight,
                maxHeight = adaptiveParams?.maxHeight?.toPx(density) ?: constraints.maxHeight
            )
            kLog.d(
                "ArkUIView measure, tag=$tag, id=${embeddedInteropComponent.component.id}" +
                    ", constraints=$constraints, localConstraints=$localConstraints"
            )
            OhosTrace.traceSync("ArkUIView:measure") {
                embeddedInteropComponent.component.measure(localConstraints, density)
            }

            // If already measured, use the measure result from ArkUI.
            // This is designed to handle wrap content.
            val intrinsicMeasuredWidth =
                embeddedInteropComponent.component.measuredWidth?.toInt()
            val intrinsicMeasuredHeight =
                embeddedInteropComponent.component.measuredHeight?.toInt()

            val width = intrinsicMeasuredWidth?.coerceIn(constraints.minWidth, constraints.maxWidth)
                ?: constraints.maxWidth
            val height = intrinsicMeasuredHeight?.coerceIn(contentMinHeight, constraints.maxHeight)
                ?: constraints.maxHeight

            // Make sure the layout size is bounded.
            val boundedMaxWidth =
                if (constraints.hasBoundedWidth) constraints.maxWidth else MaxLayoutDimensionInList
            val boundedMaxHeight =
                if (constraints.hasBoundedHeight) constraints.maxHeight else MaxLayoutDimensionInList

            val layoutWidth: Int = width.coerceAtMost(boundedMaxWidth)

            val layoutHeight: Int = adaptiveParams?.run {
                height.limitSizeWhenExceeds(this.maxHeight.toPx(density), this.translateHeight?.toPx(density))
            } ?: height.coerceAtMost(boundedMaxHeight)

            kLog.d(
                "ArkUIView measurePolicy, tag=$tag, id=${embeddedInteropComponent.component.id}" +
                    ", width=$width, height=$height" +
                    ", layoutWidth=$layoutWidth, layoutHeight=$layoutHeight" +
                    ", intrinsicMeasuredWidth=$intrinsicMeasuredWidth, intrinsicMeasuredHeight=$intrinsicMeasuredHeight" +
                    ", constraints.maxWidth=$constraints" +
                    ", adaptiveParams=$adaptiveParams"
            )

            painter.srcSize = IntSize(layoutWidth, layoutHeight)

            layout(
                layoutWidth,
                layoutHeight
            ) {}
        }
    )

    DisposableEffect(Unit) {
        currentOnCreate.value(embeddedInteropComponent.component)

        embeddedInteropComponent.updater = Updater(embeddedInteropComponent.component, updater) {
            interopContext.deferAction(action = it)
        }

        onDispose {
            if (exportTreeInstanceId >= 0L) {
                AccessibilityExportTreeInterop.release(exportTreeInstanceId)
            }
            // externalRenderNode.closeAndThen {
            // TODO 1.12: Restore closeAndThen once Skiko provides a disposal completion callback.
            // Temporarily queue cleanup after close; native finalization is not guaranteed.
            externalRenderNode.close()
            Dispatchers.Main.dispatch(EmptyCoroutineContext) {
                embeddedInteropComponent.dispose()
            }
        }
    }

    LaunchedEffect(parameter) {
        interopContext.deferAction {
            embeddedInteropComponent.component.update(parameter)
        }
    }

    SideEffect {
        if (embeddedInteropComponent.hasUpdater()) {
            embeddedInteropComponent.updater.update = updater
        }
    }
}

internal class EmbeddedArkUIViewRenderNode(
    val frameMgr: FrameManager,
    val onRelease: (ArkUIView) -> Unit,
    val component: ArkUIView,
    private val composeId: String = "",
    private val extNodeId: Int = -1,
    parameter: JsObject = js(),
    tag: String? = null,
) {
    lateinit var updater: Updater<ArkUIView>

    init {
        // Opportunistic: parameter.id / tag names the nested Compose controller the ETS Builder
        // creates for this hole (stressTest / nestedScrollOuterScroll). Released on teardown and
        // again by the parent disposeAnything sweep.
        InteropEmbeddedComposeRegistry.bindIfPresent(
            parentId = composeId,
            holeKey = "f:$extNodeId",
            parameter = parameter,
            tag = tag,
        )
    }

    fun hasUpdater(): Boolean = this::updater.isInitialized

    fun dispose() {
        if (this::updater.isInitialized) {
            updater.dispose()
        }
        component.dispose()
        // Eager child Compose teardown: drop the hole binding and aboutToDisappear the nested
        // controller before onRelease, in case the ETS Builder never drives the release callback.
        // Idempotent with the parent disposeAnything sweep (binding already gone -> no-op).
        InteropEmbeddedComposeRegistry.releaseHole(composeId, "f:$extNodeId")
        onRelease(component)
    }
}

class ArkUIViewPainter(
    externalRenderNode: ExternalRenderNode,
    srcOffset: IntOffset = IntOffset.Zero,
) : InteropViewPainter(srcOffset) {
    init {
        this.externalRenderNode = externalRenderNode
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ArkUIViewPainter) return false
        return hasSameBaseFields(other)
    }

    override fun toString(): String {
        return "ArkUIViewPainter(externalRenderNode=$externalRenderNode, srcOffset=$srcOffset, srcSize=$srcSize, " +
            "filterQuality=$filterQuality)"
    }
}
