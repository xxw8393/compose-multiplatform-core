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

import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReusableComposeNode
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.ArkUIRootView
import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.arkui.ArkUIViewContainer
import androidx.compose.ui.arkui.pointerInteropFilter
import androidx.compose.ui.arkui.pointerInteropPlaceholderFilter
import androidx.compose.ui.arkui.trackUIKitInterop
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.materializerOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.js
import androidx.compose.ui.node.ComposeUiNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.platform.accessibility.AccessibilityExportTreeInterop
import androidx.compose.ui.platform.accessibility.nextAccessibilityExportTreeInstanceId
import androidx.compose.ui.platform.InteropViewExtraParams
import androidx.compose.ui.platform.interopViewStrategy
import androidx.compose.ui.platform.scheduleOhosSnapshotWrite
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.atomicfu.atomic

private val STUB_CALLBACK_WITH_RECEIVER: Any.() -> Unit = {}

// This is about 16 million pixels. That should be big enough. We'll treat anything bigger as an
// error.
private const val MaxLayoutDimension = (1 shl 24) - 1

private const val MaxLayoutDimensionInList = 4096

private val RECT_UNDEFINED = Rect(Float.NaN, Float.NaN, Float.NaN, Float.NaN)

/**
 * Non-snapshot layout caches for [InternalArkUIView]. Size/clip are only used to dedupe native
 * updates; writing them via [mutableStateOf] from onGloballyPositioned/measure caused
 * ConcurrentModificationException under LazyColumn scroll.
 */
private class ArkUIViewLayoutCache {
    var offset: Offset? = null
    var density: Float = Float.NaN
    var layoutKey: Int = -1
    var size: IntSize = IntSize.Zero
    var clipBounds: Rect = RECT_UNDEFINED
}

/**
 * Coalesces wrap-content remount requests onto the next non-prefetch Choreographer vsync.
 * Posts from onMeasured/measure must not write layoutKey on the same stack.
 */
private class ArkUIViewRemountScheduler {
    var bumpLayoutKey: (() -> Unit)? = null
    private var scheduled = false

    fun requestRemount() {
        if (scheduled) return
        scheduled = true
        scheduleOhosSnapshotWrite {
            scheduled = false
            bumpLayoutKey?.invoke()
        }
    }

    fun dispose() {
        scheduled = false
        bumpLayoutKey = null
    }
}

/**
 * Adaptive sizing params for ArkUIView placeholders when intrinsic size exceeds limits.
 *
 * - `translateHeight` / `translateWidth`: placeholder size used after clamping.
 * - `maxHeight` / `maxWidth`: maximum allowed size during measure/layout.
 */
data class AdaptiveParams(
    internal val translateHeight: Dp? = null,
    internal val maxHeight: Dp = 500.dp,
    internal val translateWidth: Dp? = null,
    internal val maxWidth: Dp = 500.dp,
)

enum class InteropContainer { BACK, FORE, TOUCHABLE }

/**
 * Used for CApi RenderNode Since CApi do not support attaching ArkUIView to RenderNode tree until API22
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
 */
@Composable
internal fun InternalArkUIView(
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
    container: InteropContainer = InteropContainer.BACK
) {
    // TODO: adapt UIKitView to reuse inside LazyColumn like in AndroidView:
    //  https://developer.android.com/reference/kotlin/androidx/compose/ui/viewinterop/package-summary#AndroidView(kotlin.Function1,kotlin.Function1,androidx.compose.ui.Modifier,kotlin.Function1,kotlin.Function1)

    val rootView = when (container) {
        InteropContainer.BACK -> LocalBackInteropContainer.current
        InteropContainer.FORE -> LocalForeInteropContainer.current
        InteropContainer.TOUCHABLE -> LocalTouchableInteropContainer.current
    }
    val composeId = (LocalArkUIViewController.current as? androidx.compose.ui.arkui.InternalArkUIViewController)?.id ?: ""
    val exportTreeInstanceId = remember { nextAccessibilityExportTreeInstanceId() }
    val exportTreeModifier = AccessibilityExportTreeInterop.placeholderSemanticsModifier(exportTreeInstanceId)

    val embeddedInteropComponent = remember {
        EmbeddedInteropView(
            rootView = rootView,
            onRelease = onRelease,
            composeId = composeId,
            exportTreeInstanceId = exportTreeInstanceId,
            parameter = parameter,
            tag = tag,
        )
    }
    val density = LocalDensity.current.density
    val layoutCache = remember { ArkUIViewLayoutCache() }

    val interopContext = LocalArkUIInteropContext.current
    // A state to notify relayout. Any better way to handle this?
    var layoutKey by remember { mutableStateOf(0) }
    val remountScheduler = remember { ArkUIViewRemountScheduler() }
    remountScheduler.bumpLayoutKey = { layoutKey++ }

    Place(
        key = layoutKey,
        modifier = modifier.then(exportTreeModifier).onGloballyPositioned { coordinates ->
            val rootCoordinates = coordinates.findRootCoordinates()
            // Calculates the unclipped bounds in the root coordinates.
            val bounds = rootCoordinates.localBoundingBoxOf(coordinates, clipBounds = false)
            // When the component has been clipped, we need to check whether the clipping bounds have changed.
            val newOffset = bounds.topLeft
            val newSize = coordinates.size
            val previousOffset = layoutCache.offset
            val previousDensity = layoutCache.density
            val previousLayoutKey = layoutCache.layoutKey
            val isInitialOrRemounted = previousOffset == null || previousLayoutKey != layoutKey
            val applyTranslation: (Offset, Float) -> Unit = { offset, densityToApply ->
                // TODO: Gavin Temporarily fix setPosition not taking effect for the emulator
                // It's possible that setTranslation is a better choice.
                // In the current version of Harmony OS, setPosition causes a redraw, and it does not take effect on the emulator.
                OhosTrace.traceSync("ArkUIView:setTranslation") {
                    OhosTrace.traceValue("compose:interop:translation_x", offset.x.toLong())
                    OhosTrace.traceValue("compose:interop:translation_y", offset.y.toLong())
                    embeddedInteropComponent.component.setTranslation(
                        offset.x / densityToApply,
                        offset.y / densityToApply
                    )
                }
            }
            if (!interopContext.isDelayGeometryOneFrameEnabled) {
                interopContext.deferAction {
                    applyTranslation(newOffset, density)
                }
            } else {
                when {
                    isInitialOrRemounted -> {
                        interopContext.deferAction {
                            applyTranslation(newOffset, density)
                        }
                    }

                    previousOffset != newOffset || previousDensity != density -> {
                        interopContext.deferGeometryAction {
                            if (coordinates.isAttached) {
                                val latestRootCoordinates = coordinates.findRootCoordinates()
                                val latestBounds = latestRootCoordinates.localBoundingBoxOf(
                                    coordinates,
                                    clipBounds = false
                                )
                                applyTranslation(latestBounds.topLeft, layoutCache.density)
                            }
                        }
                    }
                }
            }
            layoutCache.offset = newOffset
            layoutCache.density = density
            layoutCache.layoutKey = layoutKey
            if (layoutCache.size != newSize) {
                interopContext.deferAction {
                    val measureHeight = adaptiveParams?.maxHeight?.value ?: newSize.height / density
                    kLog.d(
                        "ArkUIView setSize tag=${tag}, id=${embeddedInteropComponent.component.id}" +
                            "newSize=${newSize}, adaptiveParams=$adaptiveParams, measureHeight=$measureHeight"
                    )
                    embeddedInteropComponent.component.setSize(
                        newSize.width / density,
                        measureHeight
                    )
                }
                layoutCache.size = newSize
            }

            // Calculates the clipped bounds in the root coordinates.
            val clipBounds = rootCoordinates.localBoundingBoxOf(coordinates, clipBounds = true)
            // Reduce rect to zero if it is empty.
            val clipBoundsBasedSelf =
                clipBounds.translate(-bounds.left, -bounds.top).takeIf { !it.isEmpty } ?: Rect.Zero

            if (bounds != clipBounds || layoutCache.clipBounds != RECT_UNDEFINED) {
                // bounds != clipBounds means need to clip
                // layoutCache.clipBounds != RECT_UNDEFINED means that clipping has been set before and needs to be updated
                if (layoutCache.clipBounds != clipBoundsBasedSelf) {
                    layoutCache.clipBounds = clipBoundsBasedSelf
                    val clip = clipBoundsBasedSelf
                    val applyClipBounds: (Rect) -> Unit = { clipToApply ->
                        embeddedInteropComponent.component.setVisible(!clipToApply.isEmpty)
                        embeddedInteropComponent.component.setClipBounds(
                            clipToApply.left,
                            clipToApply.top,
                            clipToApply.right,
                            clipToApply.bottom
                        )
                    }
                    if (!isInitialOrRemounted && interopContext.isDelayGeometryOneFrameEnabled) {
                        interopContext.deferGeometryAction {
                            if (coordinates.isAttached) {
                                val latestRootCoordinates = coordinates.findRootCoordinates()
                                val latestBounds = latestRootCoordinates.localBoundingBoxOf(
                                    coordinates,
                                    clipBounds = false
                                )
                                val latestClipBounds = latestRootCoordinates.localBoundingBoxOf(
                                    coordinates,
                                    clipBounds = true
                                )
                                val latestClip = latestClipBounds
                                    .translate(-latestBounds.left, -latestBounds.top)
                                    .takeIf { !it.isEmpty } ?: Rect.Zero
                                applyClipBounds(latestClip)
                            }
                        }
                    } else {
                        interopContext.deferAction {
                            applyClipBounds(clip)
                        }
                    }
                }
            }
        }.trackUIKitInterop(embeddedInteropComponent.container).let {
            when (container) {
                InteropContainer.BACK -> it.drawBehind {
                    // draw transparent hole
                    drawRect(Color.Transparent, blendMode = BlendMode.DstAtop)
                }

                InteropContainer.FORE, InteropContainer.TOUCHABLE -> it
            }
        }.let {
            when (container) {
                InteropContainer.FORE, InteropContainer.BACK ->
                    if (interactive) {
                        it.pointerInteropFilter(embeddedInteropComponent.container)
                    } else {
                        it
                    }

                InteropContainer.TOUCHABLE ->
                    it.pointerInteropPlaceholderFilter(embeddedInteropComponent.container)
            }
        },
        measurePolicy = { _, constraints ->
            val localConstraints = Constraints(
                minWidth = constraints.minWidth,
                maxWidth = constraints.maxWidth,
                minHeight = constraints.minHeight,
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
            val height = intrinsicMeasuredHeight?.coerceIn(constraints.minHeight, constraints.maxHeight)
                ?: constraints.maxHeight

            // Make sure the layout size is bounded.
            val boundedMaxWidth =
                if (constraints.hasBoundedWidth) constraints.maxWidth else MaxLayoutDimensionInList
            val boundedMaxHeight =
                if (constraints.hasBoundedHeight) constraints.maxHeight else MaxLayoutDimensionInList

            val layoutWidth: Int = adaptiveParams?.run {
                width.limitSizeWhenExceeds(this.maxWidth.toPx(density), this.translateWidth?.toPx(density))
            } ?: width.coerceAtMost(boundedMaxWidth)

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

            layoutCache.size = IntSize(layoutWidth, layoutHeight)

            layout(
                layoutWidth,
                layoutHeight
            ) {}
        }
    )

    DisposableEffect(Unit) {
        embeddedInteropComponent.component = ArkUIView(
            name, parameter,
            onMeasured = { width, height ->
                kLog.d(
                    "ArkUIView onMeasured tag=$tag, id=${embeddedInteropComponent.component.id}" +
                        ", width=$width, height=$height, " +
                        ", old.width=${layoutCache.size.width}, old.height=${layoutCache.size.height}"
                )
                if (width != layoutCache.size.width || height != layoutCache.size.height) {
                    remountScheduler.requestRemount()
                }
            },
            composeParameterUpdater = {
                // Need more work. JsObject will be invalid when recomposing.
                update(it)
            }
        )

        embeddedInteropComponent.rootView.buildView(embeddedInteropComponent.component)

        onCreate(embeddedInteropComponent.component)

        embeddedInteropComponent.updater = Updater(embeddedInteropComponent.component, updater) {
            interopContext.deferAction(action = it)
        }

        // Call addToHierarchy immediately to trigger the measurement of ArkUI a.s.a.p.
        // It may be lucky to get the measuredWidth and measuredHeight in the measurePolicy above in the first time,
        // but most of the time it is not.
        // Need a better way to interop with the measurement of ArkUI component.

        interopContext.deferAction(ArkUIInteropViewHierarchyChange.VIEW_ADDED) {
            embeddedInteropComponent.addToHierarchy()
        }

        onDispose {
            remountScheduler.dispose()
            interopContext.deferAction(ArkUIInteropViewHierarchyChange.VIEW_REMOVED) {
                embeddedInteropComponent.removeFromHierarchy()
            }
        }
    }

    LaunchedEffect(background) {
        interopContext.deferAction {
            embeddedInteropComponent.setBackgroundColor(background)
        }
    }

    LaunchedEffect(parameter) {
        interopContext.deferAction {
            embeddedInteropComponent.component.update(parameter)
        }
    }

    SideEffect {
        embeddedInteropComponent.updater.update = updater
    }
}

/**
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
 */
@Deprecated("Use ArkUIView2")
@Composable
fun ArkUIView(
    name: String,
    modifier: Modifier,
    parameter: JsObject = js(),
    update: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    background: Color = Color.Unspecified,
    onRelease: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    interactive: Boolean = true,
    stopPropagation: Boolean = false
) = ArkUIView2(
    name = name,
    modifier = modifier,
    parameter = parameter,
    background = background,
    onRelease = onRelease,
    interactive = interactive,
    stopPropagation = stopPropagation
)

@Composable
fun ArkUIView2(
    name: String,
    modifier: Modifier,
    parameter: JsObject = js(),
    update: (JsObject) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    background: Color = Color.Unspecified,
    onRelease: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    interactive: Boolean = true,
    stopPropagation: Boolean = false
) = ArkUIViewAdaptive(
    name = name,
    modifier = modifier,
    parameter = parameter,
    update = update,
    background = background,
    onRelease = onRelease,
    interactive = interactive,
    stopPropagation = stopPropagation
)

@Composable
fun ArkUIViewAdaptive(
    name: String,
    modifier: Modifier,
    parameter: JsObject = js(),
    update: (JsObject) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    background: Color = Color.Unspecified,
    onRelease: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    interactive: Boolean = true,
    adaptiveParams: AdaptiveParams? = null,
    tag: String? = null,
    stopPropagation: Boolean = false
) {
    interopViewStrategy().ArkUIViewInterop(
        name, modifier, parameter, update, background, onRelease, interactive,
        InteropViewExtraParams(adaptiveParams, tag, stopPropagation)
    )
}

@Composable
fun ForeArkUIView(
    name: String,
    modifier: Modifier,
    parameter: JsObject = js(),
    update: (JsObject) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    background: Color = Color.Unspecified,
    onRelease: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    interactive: Boolean = true,
    adaptiveParams: AdaptiveParams? = null,
    tag: String? = null,
    stopPropagation: Boolean = false
) {
    interopViewStrategy().ArkUIViewInterop(
        name, modifier, parameter, update, background, onRelease, interactive,
        InteropViewExtraParams(adaptiveParams, tag, stopPropagation, container = InteropContainer.FORE)
    )
}

/**
 * A special ArkUI interop view above the compose, which is touchable on the ArkUI side,
 * following the ArkUI framework touch test instead of forwarding via compose.
 *
 * **Keep [TouchableArkUIView] at the top of the compose side to avoid touch event conflicts.*.
 */
@Composable
fun TouchableArkUIView(
    name: String,
    modifier: Modifier,
    parameter: JsObject = js(),
    update: (JsObject) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    background: Color = Color.Unspecified,
    onRelease: (ArkUIView) -> Unit = STUB_CALLBACK_WITH_RECEIVER,
    adaptiveParams: AdaptiveParams? = null,
    tag: String? = null,
) {
    interopViewStrategy().ArkUIViewInterop(
        name, modifier, parameter, update, background, onRelease, true,
        InteropViewExtraParams(adaptiveParams, tag, container = InteropContainer.TOUCHABLE)
    )
}

@Composable
fun ArkUIView(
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
    container: InteropContainer = InteropContainer.BACK
) {
    interopViewStrategy().ArkUIViewInterop(
        name, modifier, parameter, update, background, onRelease, interactive,
        InteropViewExtraParams(adaptiveParams, tag, updater = updater, onCreate = onCreate, container = container)
    )
}

@Composable
private fun Place(key: Int, modifier: Modifier, measurePolicy: MeasurePolicy) {
    key(key) {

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
}

private abstract class EmbeddedInteropComponent(
    val rootView: ArkUIRootView,
    val onRelease: (ArkUIView) -> Unit,
    val composeId: String = "",
    val exportTreeInstanceId: Long = -1L,
) {
    /**
     * Per-instance hole id, used as the [InteropEmbeddedComposeRegistry] hole key of this interop
     * hole inside its parent controller. Ids only need to be unique per parent, and a process-wide
     * counter is enough for that.
     */
    val holeTrackId: Int = nextHoleTrackId.getAndIncrement()

    val container = ArkUIViewContainer()
    lateinit var component: ArkUIView
    lateinit var updater: Updater<ArkUIView>

    private companion object {
        private val nextHoleTrackId = atomic(1)
    }

    fun setBackgroundColor(color: Color) {
        component.backgroundColor = color
    }

    abstract fun addToHierarchy()
    abstract fun removeFromHierarchy()

    protected fun addViewToHierarchy(view: ArkUIView) {
        container.arkUIView = view
        rootView.addInteropView(container)
        registerExportTreeExportedRootAfterAttach()
    }

    private fun registerExportTreeExportedRootAfterAttach() {
        if (exportTreeInstanceId < 0L || composeId.isEmpty()) return
        AccessibilityExportTreeInterop.registerExportedRootFromArkUIView(
            composeId = composeId,
            interopInstanceId = exportTreeInstanceId,
            jsArkUIViewRef = component.jsArkUIViewRef,
        )
    }

    protected fun removeViewFromHierarchy(view: ArkUIView) {
        if (exportTreeInstanceId >= 0L) {
            AccessibilityExportTreeInterop.release(exportTreeInstanceId)
        }
        rootView.removeInteropView(container)
        updater.dispose()
        // Eager child Compose teardown: drop the hole binding and aboutToDisappear the nested
        // controller before onRelease, in case the ArkTS Builder never drives VIEW_REMOVED.
        // Idempotent with the parent disposeAnything sweep (binding already gone -> no-op).
        InteropEmbeddedComposeRegistry.releaseHole(composeId, "s:$holeTrackId")
        onRelease(component)
    }
}

private class EmbeddedInteropView(
    rootView: ArkUIRootView,
    onRelease: (ArkUIView) -> Unit,
    composeId: String = "",
    exportTreeInstanceId: Long = -1L,
    parameter: JsObject,
    tag: String?,
) : EmbeddedInteropComponent(rootView, onRelease, composeId, exportTreeInstanceId) {
    init {
        // Opportunistic: parameter.id / tag names the nested Compose controller the ETS Builder
        // creates for this hole (stressTest / nestedScrollOuterScroll). Released on teardown and
        // again by the parent disposeAnything sweep.
        InteropEmbeddedComposeRegistry.bindIfPresent(
            parentId = composeId,
            holeKey = "s:$holeTrackId",
            parameter = parameter,
            tag = tag,
        )
    }

    override fun addToHierarchy() {
        addViewToHierarchy(component)
        InteropEmbeddedComposeRegistry.clearPendingHole(composeId, "s:$holeTrackId")
    }

    override fun removeFromHierarchy() {
        removeViewFromHierarchy(component)
    }
}

internal class Updater<T : Any>(
    private val component: T,
    update: (T) -> Unit,

    /**
     * Updater will not execute the [update] method by itself, but will pass it to this lambda
     */
    private val deferAction: (() -> Unit) -> Unit,
) {
    private var isDisposed = false
    private val isUpdateScheduled = atomic(false)
    private val snapshotObserver = SnapshotStateObserver { command ->
        command()
    }

    private val scheduleUpdate = { _: T ->
        if (!isUpdateScheduled.getAndSet(true)) {
            deferAction {
                // TODO: check(Thread.isMainThread)

                isUpdateScheduled.value = false
                if (!isDisposed) {
                    performUpdate()
                }
            }
        }
    }

    var update: (T) -> Unit = update
        set(value) {
            if (field != value) {
                field = value
                performUpdate()
            }
        }

    init {
        snapshotObserver.start()
        performUpdate()
    }

    private fun performUpdate() {
        // don't replace scheduleUpdate by lambda reference,
        // scheduleUpdate should always be the same instance
        snapshotObserver.observeReads(component, scheduleUpdate) {
            update(component)
        }
    }

    fun dispose() {
        snapshotObserver.stop()
        snapshotObserver.clear()
        isDisposed = true
    }
}

private fun Int.limitSizeWhenExceeds(limit: Int, target: Int?): Int =
    if (this < limit) this else (target ?: limit)

fun Dp.toPx(density: Float): Int = (this.value * density).toInt()
