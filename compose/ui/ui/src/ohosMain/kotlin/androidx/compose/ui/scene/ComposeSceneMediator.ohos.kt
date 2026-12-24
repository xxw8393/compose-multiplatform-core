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
package androidx.compose.ui.scene

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LocalCmpAnimationMode
import androidx.compose.ui.LocalLinearMotionBackend
import androidx.compose.ui.LocalMotionClock
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.TouchEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.CmpAnimationMode
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.HistoricalChange
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.ArkUIInteropContext
import androidx.compose.ui.interop.ArkUIInteropTransaction
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.interop.performActions
import androidx.compose.ui.platform.OhosLtpoDiagnostics
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.platform.LocalKeyboardAvoidFocusOffset
import androidx.compose.ui.platform.LocalKeyboardOverlapHeight
import androidx.compose.ui.platform.activeLayerMotionStrategy
import androidx.compose.ui.platform.OhosFrameRateSink
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_initHiAppEventXperfBridge
import androidx.compose.ui.platform.OhosNativeDvsync
import androidx.compose.ui.platform.OhosPerformanceTraceHooks
import androidx.compose.ui.platform.OhosPlatformPrefetchScheduler
import androidx.compose.ui.platform.OhosRouteMemoryObserver
import androidx.compose.ui.platform.OhosScrollJankSession
import androidx.compose.ui.platform.OhosScrollTraceReporter
import androidx.compose.ui.platform.OhosLtpoSyncReportingScope
import androidx.compose.ui.platform.InteropTransactionRenderDelegate
import androidx.compose.ui.platform.MediatorRenderDelegate
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformContextImpl
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformDragAndDropManager
import androidx.compose.ui.platform.PlatformSizeChangeDispatcher
import androidx.compose.ui.platform.PlatformTextToolbar
import androidx.compose.ui.platform.ScrollGesturePerformanceHook
import androidx.compose.ui.platform.ScrollJankPageNameRegistry
import androidx.compose.ui.platform.PlatformWindowContext
import androidx.compose.ui.platform.OhosPlatformWindowInsets
import androidx.compose.ui.platform.HarmonyOSDragAndDropManager
import androidx.compose.ui.platform.accessibility.OHOSAccessibilityManager
import androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.platform.textinput.KeyboardVisibilityListenerImpl
import androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
import androidx.compose.ui.platform.textinput.OhosImeVisibilityCoordinator
import androidx.compose.ui.platform.textinput.PhysicalKeyboardState
import androidx.compose.ui.platform.textinput.TextInputService
import androidx.compose.ui.platform.textinput.log
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.isActive
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.res.internal.OhosAssetReader
import androidx.compose.ui.platform.accessibility.AccessibilityProviderHost
import androidx.compose.ui.graphics.layer.OhosOffscreenSnapshotBudget
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration
import kotlin.coroutines.CoroutineContext
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.currentNanoTime
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valuetype
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


@OptIn(InternalComposeUiApi::class, InternalComposeApi::class)
internal class ComposeSceneMediator(
    private val controller: InternalArkUIViewController,
    private val configuration: ComposeArkUIViewControllerConfiguration,
    private val windowContext: PlatformWindowContext,
    private val interopContext: ArkUIInteropContext,
    val coroutineContext: CoroutineContext,
    private val frameRateSink: OhosFrameRateSink? = null,
    accessibilityProviderHost: AccessibilityProviderHost,
    composeSceneFactory: (
        invalidate: () -> Unit,
        platformContext: PlatformContext,
        coroutineContext: CoroutineContext,
        frameRecomposer: FrameRecomposer,
    ) -> ComposeScene,
    //region Ohos Render Delegate
    private val renderDelegateFactory: (() -> ComposeScene) -> MediatorRenderDelegate
    //endRegion
) {
    private val keyboardOverlapHeightPx: Float
        get() = (controller as ComposeArkUIViewContainer).insetsHolder.keyboardOverlapHeightPx
    private val keyboardAvoidFocusOffsetState: MutableState<Dp> = mutableStateOf(0.dp)
    private val accessibilityManager: AccessibilityManager = OHOSAccessibilityManager()
    private var bringFocusedIntoViewJob: Job? = null

    //region Ohos Render Delegate
    private val semanticsOwnerListener = SemanticsOwnerListenerImpl(
        accessibilityProviderHost,
        WeakReference(controller),
        accessibilityManager
    ) { targetId ->
        kLog.d("ComposeA11y:", "ComposeSceneMediator: onNavigationStable, executing pre-lock for id=$targetId")

        // 1. Reference Flutter logic: Explicitly flush accessibility content when navigation settles
        // CRITICAL: Call pre-lock FIRST to update internal accessibilityFocusedId before ArkUI queries us.
        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.notifyNavigationFinishedGlobally(targetId)

        // 2. Force accessibility re-sync and layout invalidation to ensure native tree is fresh.
        controller.messenger.send(androidx.compose.ui.arkui.COMPOSE_UI_ACCESSIBILITY_REQUEST_SYNC, "")
        controller.invalidate()

        // 3. ArkTS notifyPageChanged -> requestFocusForAccessibility: must run AFTER layout + mediator
        // FINAL LANDING. Using 800ms ensures Kotlin-side coordinate sync is ABSOLUTELY finished.
        arkTsA11yPageNotifyJob?.cancel()
        arkTsA11yPageNotifyJob = CoroutineScope(coroutineContext).launch {
            delay(800)
            if (dispose) return@launch
            controller.invalidate() // Force one last layout-to-semantics sync
            if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldSkipArkTsNotifyPageChangedForStableTarget(targetId)) {
                kLog.d(
                    "ComposeA11y:",
                    "ComposeSceneMediator: skip ArkTS notifyPageChanged (accessibility focus already stable on targetId=$targetId)",
                )
                return@launch
            }
            // Must match ArkTS CMP_ENCODED_ACCESSIBILITY_ID_THRESHOLD (AccessibilityStateManager.parsePageNotifyPayload).
            val rf = targetId + 1_000_000_000
            val payload = "${targetId};rf=$rf"
            controller.messenger.send(androidx.compose.ui.arkui.COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED, payload)
        }
    }

    private var dispose = false
    // Deferred-dispose guard: a dispose() request arriving while a pointer event is mid-dispatch
    // is parked (pendingDispose) and runs when the dispatch depth drops to zero, so the event
    // handler never observes native/scene resources released underneath it.
    private var disposeCompleted = false
    private var pendingDispose = false
    private var pointerDispatchDepth = 0
    /** Deferred to align with [AccessibilityMediator] FINAL LANDING (+layout); early requestFocus draws stale rects. */
    private var arkTsA11yPageNotifyJob: Job? = null

    // Create a temporary PlatformContext with a temporary dragAndDropManager for scene creation
    // We need to use a real HarmonyOSDragAndDropManager (not Empty) so that isRequestDragAndDropTransferRequired returns true
    // Use a lazy reference to scene that will be initialized later to break the circular dependency
    private var sceneRef: ComposeScene? = null
    private val prefetchSchedulerOwner = OhosPlatformPrefetchScheduler.createOwner(controller::invalidate)

    /** Single instance shared with [tempPlatformContext] so key preview matches the active scene. */
    private val textInputService: TextInputService = TextInputService(
        focusedLayer = { scene.focusManager.accessFocusOwner() },
        sendImeKeyEvent = { scene.sendKeyEvent(it) },
    )

    private val tempDragAndDropManager: PlatformDragAndDropManager by lazy {
        HarmonyOSDragAndDropManager(
            viewController = controller,
            getComposeRootDragAndDropNode = {
                sceneRef?.rootDragAndDropNode ?: throw IllegalStateException("Scene not yet created when accessing rootDragAndDropNode")
            }
        )
    }

    private val tempPlatformContext: PlatformContext by lazy {
        PlatformContextImpl(
            windowContext,
            textInputService,
            PlatformTextToolbar(controller.messenger),
            semanticsOwnerListener,
            densityProvider = { scene.density },
            dragAndDropManager = tempDragAndDropManager, // Use temporary manager instead of Empty
            accessibilityManager = accessibilityManager,
            architectureComponentsOwner = controller.architectureComponentsOwner,
            windowInsets = OhosPlatformWindowInsets(
                (controller as ComposeArkUIViewContainer).insetsHolder
            ),
            offscreenLayerSnapshotCacheEnabled = configuration.offscreenCacheEnabled,
            prefetchScheduler = prefetchSchedulerOwner,
            sendImeKeyEvent = { scene.sendKeyEvent(it) },
            imageController = controller,
        )
    }

    private val layerMotion =
        if (configuration.animationMode == CmpAnimationMode.Official) null
        else activeLayerMotionStrategy()
    private val animationMode =
        if (layerMotion != null) configuration.animationMode else CmpAnimationMode.Official
    private val motionClock =
        if (animationMode == CmpAnimationMode.ShortPath) {
            BroadcastFrameClock(controller::invalidate)
        } else null
    private val nativeMotionBackend =
        if (animationMode == CmpAnimationMode.ArkUINative) layerMotion else null

    internal fun dispatchMotionFrame(timestamp: Long) {
        val clock = motionClock ?: return
        if (clock.hasAwaiters) clock.sendFrame(timestamp)
    }

    private val frameRecomposer = FrameRecomposer(coroutineContext, controller::invalidate)
    private val sceneRenderingScope = SingleComposeSceneRenderingScope(
        scheduleFrame = controller::invalidate,
        // region ohos
        enableContinuousMotionMeasureLayoutOptimization = true,
        // endregion
    )

    internal val scene: ComposeScene by lazy {
        val createdScene = composeSceneFactory(
            // region OHOS
            // Coalesce scene invalidations through the rendering scope while a frame is rendering.
            sceneRenderingScope::onSceneInvalidation,
            // endregion
            tempPlatformContext,
            coroutineContext,
            frameRecomposer,
        )
        sceneRef = createdScene
        createdScene
    }

    private val dragAndDropManager: PlatformDragAndDropManager by lazy {
        // Reuse tempDragAndDropManager since it already uses scene.rootDragAndDropNode via sceneRef
        tempDragAndDropManager
    }

    private val onGestureBlockEntered: (Int, Int) -> Unit = { priorityOrd, blockKindOrd ->

            OhosScrollJankSession.onScrollGestureBlockEntered(priorityOrd, blockKindOrd)
            OhosScrollTraceReporter.onGestureBlockEntered(priorityOrd, blockKindOrd)
            OhosNativeDvsync.onScrollGestureBlock(
                active = true,
                controller = controller,
                scrollPriorityOrdinal = priorityOrd,
                blockKindOrdinal = blockKindOrd,
            )
        }
    private val onGestureBlockExited: (Int, Int) -> Unit = { priorityOrd, blockKindOrd ->
            OhosNativeDvsync.onScrollGestureBlock(
                active = false,
                controller = controller,
                scrollPriorityOrdinal = priorityOrd,
                blockKindOrdinal = blockKindOrd,
            )
            OhosScrollJankSession.onScrollGestureBlockExited(priorityOrd, blockKindOrd)
            OhosScrollTraceReporter.onGestureBlockExited(priorityOrd, blockKindOrd)
        }

    init {
        OhosPerformanceTraceHooks.installIfNeeded()
        androidx_compose_ui_arkui_utils_initHiAppEventXperfBridge()
        // SR002-AR002 (OHOS): apply budget only when offscreen cache is enabled; do not reset to 0 after container install.
        if (configuration.offscreenCacheEnabled) {
            OhosOffscreenSnapshotBudget.maxSizeBytes = configuration.resolvedOffscreenSnapshotBudgetBytes()
        }
        ScrollGesturePerformanceHook.onGestureBlockEntered = onGestureBlockEntered
        ScrollGesturePerformanceHook.onGestureBlockExited = onGestureBlockExited
        ScrollJankPageNameRegistry.controllerId = controller.id
        (scene as? BaseComposeScene)?.let { baseScene ->
            MotionFrameRuntime.registerControllerScene(controller.id, baseScene)
        }
        OhosImeVisibilityCoordinator.bindEnsureListenerInstalled(
            owner = this,
            action = ::ensureKeyboardVisibilityListener,
        )
        PhysicalKeyboardState.bindTextInputFocusedCheck(this) {
            if (dispose) false else scene.focusManager.hasFocusedTextInput(currentSemanticsOwner())
        }
        OhosImeGeometryReconciler.bindBringFocusedIntoView(this) {
            if (dispose) return@bindBringFocusedIntoView
            bringFocusedIntoViewJob?.cancel()
            bringFocusedIntoViewJob = CoroutineScope(coroutineContext).launch {
                // Wait for setSize / relayout after rotation or fold.
                withFrameNanos { }
                withFrameNanos { }
                if (!isActive || dispose) return@launch
                val focusOwner = scene.focusManager.accessFocusOwner()
                val node = focusOwner.activeFocusTargetNode
                if (node == null || !node.isAttached) return@launch
                val rect = focusOwner.getFocusRect()
                val viewH = getViewHeight().toFloat()
                val kbPx = keyboardOverlapHeightPx
                val visibleBottom = (viewH - kbPx).coerceAtLeast(0f)
                val needs = rect == null ||
                    rect.bottom <= 0f ||
                    rect.top >= viewH ||
                    rect.top < 0f ||
                    rect.bottom > visibleBottom
                if (needs) {
                    node.bringIntoView()
                }
            }
        }
    }

    /** Eager-init IME visibility listener before sendKeyboardStatus; may initialize [scene]. */
    private fun ensureKeyboardVisibilityListener() {
        if (!dispose) keyboardVisibilityListener
    }

    private val renderDelegate: MediatorRenderDelegate by lazy {
        renderDelegateFactory { scene }
    }
    private val interopTransactionRenderDelegate: InteropTransactionRenderDelegate? by lazy {
        renderDelegate as? InteropTransactionRenderDelegate
    }
    //endRegion

    private val keyboardVisibilityListenerDelegate = lazy {
        KeyboardVisibilityListenerImpl(
            density = { scene.density },
            keyboardAvoidFocusOffsetState = keyboardAvoidFocusOffsetState,
            sceneMediatorProvider = { this },
            focusManagerProvider = { scene.focusManager },
            interopWrapping = (controller as ComposeArkUIViewContainer).interopWrapping,
        ).also { OhosImeVisibilityCoordinator.install(it) }
    }
    private val keyboardVisibilityListener by keyboardVisibilityListenerDelegate

    private val activeChangedPointers = mutableMapOf<PointerId, ComposeScenePointer>()

    /** Ctrl/Shift/Alt held across key stream — merged into axis scroll for Ctrl+wheel zoom (MOUSE-09). */
    private val heldPointerKeyboardModifiers = OhosHeldPointerKeyboardModifiers()

    private val pointerInputRouter by lazy {
        OhosComposePointerInputRouter(
            scene = { scene },
            inputModeManager = tempPlatformContext.inputModeManager,
            heldModifiers = heldPointerKeyboardModifiers,
            activeChangedPointers = activeChangedPointers,
            suppressGc = ::suppressGCIfNeed,
        )
    }

    private val keyInputRouter by lazy {
        OhosComposeKeyInputRouter(
            textInputService = textInputService,
            inputModeManager = tempPlatformContext.inputModeManager,
            scene = { scene },
            heldModifiers = heldPointerKeyboardModifiers,
            pointerInputRouter = pointerInputRouter,
        )
    }

    internal fun currentSemanticsOwner() = semanticsOwnerListener?.currentSemanticsOwner

    internal fun setAccessibilityProviderUnregistered(unregistered: Boolean) {
        val id = "CMP_${semanticsOwnerListener?.hashCode() ?: return}"
        androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
            .AccessibilityMediatorsByInstance[id]?.forEach { it.providerUnregistered = unregistered }
    }

    // @todo
    fun setSize(width: Int, height: Int) {
        val density = controller.density
        val fontScale = controller.fontScale
        val fontWeightScale = controller.fontWeightScale
        val previousDensity = scene.density
        val newDensity = Density(density, fontScale)
        val densityChanged = previousDensity.density != newDensity.density ||
            previousDensity.fontScale != newDensity.fontScale
        androidx.compose.ui.graphics.kLog.i("FONT ComposeSceneMediator:setSize[v2] density=$density, fontScale=$fontScale, fontWeightScale=$fontWeightScale, size=${width}x$height")
        androidx.compose.ui.ohos.OhosFontWeightScaleBridge.update(fontWeightScale)
        scene.density = newDensity
        (controller as? ComposeArkUIViewContainer)?.syncComposeDensityState()
        val bounds = scene.size
        val sizeChanged = bounds?.width != width || bounds?.height != height
        if (sizeChanged) {
            //region Ohos Code
            scene.size = IntRect(0, 0, width, height).size
            //endregion
            //region Ohos Render Delegate
            renderDelegate.setRenderSize(width, height)
            //endRegion
            androidx.compose.ui.window.rotationA11yDiagLog {
                "setSize id=${controller.id} new=${width}x$height prev=${bounds?.width}x${bounds?.height} " +
                    "rootBounds=${semanticsOwnerListener?.currentSemanticsOwner?.rootSemanticsNode?.boundsInWindow}"
            }
            semanticsOwnerListener?.currentSemanticsOwner?.let { owner ->
                semanticsOwnerListener.onSemanticsChange(owner)
                if (androidx.compose.ui.window.OHOS_ROTATION_A11Y_DIAG_ENABLED) {
                    val rb = owner.rootSemanticsNode.boundsInWindow
                    val rw = (rb.right - rb.left).toInt()
                    val rh = (rb.bottom - rb.top).toInt()
                    if (rw > 0 && rh > 0 && (kotlin.math.abs(rw - width) > 8 || kotlin.math.abs(rh - height) > 8)) {
                        androidx.compose.ui.window.rotationA11yDiagWarn {
                            "sizeMismatch id=${controller.id} scene=${width}x$height rootBounds=${rw}x$rh"
                        }
                    }
                }
            }
        }
        if (densityChanged || (sizeChanged && renderDelegate.shouldInvalidateLayoutOnSurfaceResize())) {
            (scene as BaseComposeScene).invalidateLayoutAfterDensityChange()
        }
        val container = controller as? ComposeArkUIViewContainer
        if (container?.skipNextInvalidate != true) {
            controller.requestSyncRefresh()
            controller.invalidate()
        }
    }

    fun onSurfaceShow() {
        //region Ohos Render Delegate
        renderDelegate.resetSurface()
        //endRegion
    }

    fun prepareGpuForNativeSurfaceHide() {
        renderDelegate.prepareGpuForNativeSurfaceHide()
    }

    fun ensureSurface() {
        renderDelegate.ensureSurface()
    }

    fun resetSkiaGpuSessionForPeerDisruption() {
        renderDelegate.resetSurface()
    }

    fun ensureGpuSessionReadyForDma(prepareGl: () -> Boolean) {
        renderDelegate.ensureGpuSessionReadyForDma(prepareGl)
    }

    fun onConfigurationUpdate() {
        val previousDensity = scene.density
        val newDensity = Density(controller.density, controller.fontScale)
        val densityChanged = previousDensity.density != newDensity.density ||
            previousDensity.fontScale != newDensity.fontScale
        val container = controller as? ComposeArkUIViewContainer
        val fontWeightScaleChanged =
            container?.fontWeightScaleState?.value != controller.fontWeightScale

        androidx.compose.ui.ohos.OhosFontWeightScaleBridge.update(
            controller.id,
            controller.fontWeightScale,
            refreshTextLayout = fontWeightScaleChanged,
        )

        androidx.compose.ui.graphics.kLog.d(
            "FONT ComposeSceneMediator onConfigurationUpdate: density=${newDensity.density}, " +
                "fontScale=${newDensity.fontScale}, fontWeightScale=${controller.fontWeightScale}, " +
                "fontWeightScaleChanged=$fontWeightScaleChanged"
        )

        if (densityChanged) {
            // Backend owns native density sync + whether cached px size should drive setSize.
            val surfaceSize = container?.surfaceHandler?.syncAfterDensityConfigurationChange()
            if (surfaceSize != null) {
                // setSize updates scene.density and remeasures only when density actually changed.
                setSize(surfaceSize.width, surfaceSize.height)
            } else {
                scene.density = newDensity
                container?.syncComposeDensityState()
                (scene as BaseComposeScene).invalidateLayoutAfterDensityChange()
            }
        } else {
            scene.density = newDensity
            container?.syncComposeDensityState()
        }

        val nextLayoutDirection = controller.layoutDirection
        if (scene.layoutDirection != nextLayoutDirection) {
            scene.layoutDirection = nextLayoutDirection
            (scene as BaseComposeScene).invalidateLayoutAfterDensityChange()
        }

        // Avoid registering frameClock awaiters while inactive (native vsync suspended).
        if (!controller.isActive()) return
        if (densityChanged || fontWeightScaleChanged) {
            controller.invalidate()
        }
    }

    fun setContent(content: @Composable () -> Unit) {
        scene.setContent {
            if (animationMode == CmpAnimationMode.Official) {
                ProvideComposeSceneMediatorCompositionLocals(content)
            } else {
                CompositionLocalProvider(
                    LocalCmpAnimationMode provides animationMode,
                    LocalMotionClock provides motionClock,
                    LocalLinearMotionBackend provides nativeMotionBackend,
                ) {
                    ProvideComposeSceneMediatorCompositionLocals(content)
                }
            }
        }
    }

    fun onDraw(
        canvas: Canvas?,
        id: String,
        timestamp: Long,
        targetTimestamp: Long,
        prefetchFrameTimeNanos: Long = timestamp,
    ) {
        OhosAssetReader.withControllerIdOnThread(controller.id) {
            withLtpoSyncReporting {
                //region Ohos Render Delegate
                val interopHandledByRenderDelegate = interopTransactionRenderDelegate?.let {
                    it.drawWithInteropTransaction(
                        canvas = canvas,
                        id = id,
                        timestamp = timestamp,
                        targetTimestamp = targetTimestamp,
                        retrieveInteropTransaction = ::retrieveInteropTransaction,
                    )
                } ?: run {
                    renderDelegate.draw(canvas, id, timestamp, targetTimestamp)
                    false
                }
                //endRegion
                // processInteropActions needs to be placed behind render.draw() to avoid drawing out of sync problems
                if (!interopHandledByRenderDelegate) {
                    processInteropActions()
                }
                // Always-on route observer: at most once per drawn frame, debounced inside, and not
                // wired from per-node semantics callbacks (those fire O(n) times on large trees).
                OhosRouteMemoryObserver.onFrameTick(controller.id, currentSemanticsOwner())
                // Multiple Fusion containers share the raw VSync ID even when drawing timestamps
                // are normalized separately. Keep the shared prefetch queue at one run per frame.
                val frameTimeNanos = when {
                    prefetchFrameTimeNanos > 0L -> prefetchFrameTimeNanos
                    targetTimestamp > 0L -> targetTimestamp
                    else -> currentNanoTime()
                }
                prefetchSchedulerOwner.onFrame(frameTimeNanos)
            }
        }
    }

    fun onFusionFrameStarted() {
        prefetchSchedulerOwner.useFusionIdleBudget()
    }

    fun onFusionFrameIdle(timeLeftNanos: Long) {
        prefetchSchedulerOwner.onFusionFrameIdle(timeLeftNanos)
    }

    internal fun render(canvas: androidx.compose.ui.graphics.Canvas, timestamp: Long) {
        with(sceneRenderingScope) {
            scene.render(frameRecomposer, canvas, timestamp)
        }
    }

    fun keyboardWillShow(keyboardHeight: Float) {
        if (dispose) return
        ensureKeyboardVisibilityListener()
        keyboardVisibilityListener.keyboardWillShow(keyboardHeight)
    }

    /** JNI [onKeyboardHide] from [keyboardHeightChange] height=0; inset-only, no focus clear. */
    fun keyboardWillHide() {
        if (dispose) return
        if (InputMethodManager.currentListenedToken() != 0L) {
            return
        }
        ensureKeyboardVisibilityListener()
        keyboardVisibilityListener.keyboardInsetWillAnimateToZero()
    }

    fun keyboardInsetWillAnimateToZero() {
        if (dispose) return
        ensureKeyboardVisibilityListener()
        keyboardVisibilityListener.keyboardInsetWillAnimateToZero()
    }

    fun onPageShow() {
        // When page returns to foreground, trigger page-show focus refresh.
        // Multi-instance: only the heuristic page owner runs it so embedded surfaces
        // do not contend for default accessibility focus.
        if (SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.shouldRunPageShowGlobalFocusClear(controller.id)) {
            SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.refreshPageShowFocusGlobally()
        }
    }

    fun onPageHide() {
        // Currently no-op; visibility state is already handled by render backends.
    }

    fun onCoordinateOffsetsChanged() {
        if (dispose) return
        sceneRef?.let {
            it.invalidatePositionInWindow()
            it.invalidatePositionOnScreen()
        }
        controller.invalidate()
    }

    fun dispose() {
        if (disposeCompleted) return
        // Resources will be released after scene is closed, no need to set scene = null
        dispose = true
        if (pointerDispatchDepth > 0) {
            pendingDispose = true
            return
        }
        disposeNow()
    }

    private fun disposeNow() {
        if (disposeCompleted) return
        disposeCompleted = true
        pendingDispose = false
        OhosImeVisibilityCoordinator.clearEnsureListenerInstalled(this)
        PhysicalKeyboardState.unbindTextInputFocusedCheck(this)
        OhosImeGeometryReconciler.unbindBringFocusedIntoView(this)
        bringFocusedIntoViewJob?.cancel()
        bringFocusedIntoViewJob = null
        if (keyboardVisibilityListenerDelegate.isInitialized()) {
            OhosImeVisibilityCoordinator.uninstall(keyboardVisibilityListener)
            keyboardVisibilityListener.dispose()
        }
        MotionFrameRuntime.unregisterControllerScene(controller.id)
        if (ScrollGesturePerformanceHook.onGestureBlockEntered === onGestureBlockEntered) {
            ScrollGesturePerformanceHook.onGestureBlockEntered = { _, _ -> }
        }
        if (ScrollGesturePerformanceHook.onGestureBlockExited === onGestureBlockExited) {
            ScrollGesturePerformanceHook.onGestureBlockExited = { _, _ -> }
        }
        if (ScrollJankPageNameRegistry.controllerId == controller.id) {
            ScrollJankPageNameRegistry.controllerId = ""
        }
        pointerInputRouter.resetMouseButtonHeldBits()
        arkTsA11yPageNotifyJob?.cancel()
        arkTsA11yPageNotifyJob = null
        prefetchSchedulerOwner.dispose()
        scene.close()
        frameRecomposer.close()
        //region Ohos Render Delegate
        renderDelegate.dispose()
        semanticsOwnerListener?.dispose()
        //endRegion
        // After scene is disposed all ArkUI interop actions can't be deferred to be synchronized with rendering
        // Thus they need to be executed now.
        processAllInteropActions()
    }

    fun closeRender() {
        //region Ohos Render Delegate
        renderDelegate.close()
        //endRegion
    }

    private fun processInteropActions() {
        retrieveInteropTransaction().performActions()
    }

    private fun processAllInteropActions() {
        interopContext.retrieveAll().forEach { it.performActions() }
    }

    private fun retrieveInteropTransaction(): ArkUIInteropTransaction =
        interopContext.retrieve()

    /** Mouse device hot-unplugged; clears hover via a synthesized "cursor left the window" move. */
    fun onMouseDeviceRemoved() {
        pointerInputRouter.sendMouseRemoved()
    }

    /** Mouse presence returned (re-plug); stop dropping mouse events. */
    fun onMouseDeviceRestored() {
        pointerInputRouter.onMouseDeviceRestored()
    }

    /** True when native touch/axis JSON carries non-zero scroll delta (BUG-SC-01 diagnostics). */
    internal fun touchEventHasScrollDelta(event: napi_value): Boolean {
        val density = controller.rawDensity
        return OhosNapiMultiDeviceInputReader.readScrollDeltaPixels(event, density) != Offset.Zero
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class, ExperimentalComposeUiApi::class)
    fun sendPointerEvent(env: napi_env, event: napi_value): Boolean {
        pointerDispatchDepth++
        try {
            return withLtpoSyncReporting {
                sendPointerEventInner(env, event)
            }
        } finally {
            pointerDispatchDepth--
            if (pointerDispatchDepth == 0 && pendingDispose) {
                disposeNow()
            }
        }
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class)
    private fun sendPointerEventInner(env: napi_env, event: napi_value): Boolean {
        if (dispose) {
            return false
        }
        dispatchAxisEventIfPresent(event)?.let {
            return it
        }

        // region Ohos Pointer Cancel Handling
        // 3 = Cancel: Invalidate the current touch stream, consistent with Android's ACTION_CANCEL
        if (event.rawTouchType == 3) {
            if (OhosLtpoDiagnostics.LOG_ENABLED) {
                kLog.i(
                    "CMP_LTPO sendPointerEvent cancel",
                    "activePointers=${activeChangedPointers.size}"
                )
            }
            if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                OhosTrace.traceSync("compose:ltpo:input:ltpo_cancel") {
                    frameRateSink?.onTouchActive(false)
                }
            } else {
                frameRateSink?.onTouchActive(false)
            }
            activeChangedPointers.clear()
            pointerInputRouter.resetMouseButtonHeldBits()
            scene.cancelPointerInput()
            return true
        }
        //endRegion
        val density = controller.rawDensity
        pointerInputRouter.dispatchScrollIfPresent(
            event = event,
            density = density,
            getChangedPointers = { e, d -> e.getChangedPointers(d) },
            eventTimestampMillis = { e -> e.timestamp },
        )?.let { return it }

        val eventType = event.pointerEventType
        suppressGCIfNeed(eventType)
        val changedPointers = event.getChangedPointers(density)
        if (changedPointers.isEmpty()) {
            return false
        }
        if (eventType == PointerEventType.Press) {
            tempPlatformContext.inputModeManager.requestInputMode(InputMode.Touch)
        }

        // remove the inactive touches.
        activeChangedPointers.removeIf { (_, pointer) -> !pointer.pressed }
        // put the changed touches.
        activeChangedPointers.putAll(changedPointers.associateBy { it.id })
        val pointers = activeChangedPointers.values.toList()
        // A released pointer must not end a different finger's touch window.
        val touchActive = pointers.any { it.pressed }
        if (OhosLtpoDiagnostics.TRACE_ENABLED) {
            OhosTrace.traceSync("compose:ltpo:input:${eventType.toLtpoTraceEvent()}") {
                frameRateSink?.onTouchActive(touchActive)
            }
        } else {
            frameRateSink?.onTouchActive(touchActive)
        }

        androidx.compose.ui.graphics.kLog.d("ComposeSceneMediator: sendPointerEvent type=$eventType, pointersCount=${pointers.size}")

        val result = OhosTrace.withChain("ComposeSceneMediator:dispatchPointerLifecycle") {
            OhosTrace.traceSync("ComposeSceneMediator:sendPointerEvent") {
                OhosTrace.traceValue("compose:input:active_pointers", pointers.size.toLong())
                scene.sendPointerEvent(
                    eventType = eventType,
                    pointers = pointers,
                    buttons = pointerInputRouter.aggregateScenePointerButtons(pointers),
                    keyboardModifiers = OhosNapiMultiDeviceInputReader.readKeyboardModifiers(event),
                    scrollDelta = Offset.Zero,
                    timeMillis = event.timestamp,
                    nativeEvent = TouchEvent(event),
                    button = OhosNapiMultiDeviceInputReader.pickChangedButton(changedPointers, eventType),
                )
            }
        }
        val consumed = result.anyChangeConsumed
        OhosTrace.traceValue(
            "compose:input:consumed",
            if (consumed) 1L else 0L,
        )
        return consumed
    }

    @OptIn(InternalComposeUiApi::class)
    private fun dispatchAxisEventIfPresent(event: napi_value): Boolean? {
        if (!event.isComposeAxisEvent) return null

        val density = controller.rawDensity
        val eventModifiers = OhosNapiMultiDeviceInputReader.readKeyboardModifiers(event)
        val delta =
            Offset(
                event.readNumber(AXIS_HORIZONTAL).toFloat() * density,
                event.readNumber(AXIS_VERTICAL).toFloat() * density,
            )
        val dispatch =
            resolveOhosAxisDispatch(
                actionValue = event.readInt(AXIS_ACTION),
                isMouseWheel = event.readBoolean(IS_MOUSE_WHEEL),
                delta = delta,
            ) ?: return false
        val scrollDelta = if (dispatch.eventType == PointerEventType.Scroll) {
            val (x, y) = OhosNapiMultiDeviceInputReader.remapScrollAxesForShiftWheel(
                dispatch.scrollDelta.x.toDouble(),
                dispatch.scrollDelta.y.toDouble(),
                event.readBoolean(AXIS_SHIFT_KEY),
            )
            Offset(x.toFloat(), y.toFloat())
        } else {
            dispatch.scrollDelta
        }
        val position =
            Offset(
                event.readNumber(AXIS_X).toFloat() * density,
                event.readNumber(AXIS_Y).toFloat() * density,
            )

        if (
            dispatch.eventType == PointerEventType.Scroll ||
                dispatch.eventType == PointerEventType.PanStart
        ) {
            tempPlatformContext.inputModeManager.requestInputMode(InputMode.Touch)
        }
        val result =
            scene.sendPointerEvent(
                eventType = dispatch.eventType,
                position = position,
                scrollDelta = scrollDelta,
                panGestureOffset = dispatch.panOffset,
                timeMillis = event.timestamp,
                type = PointerType.Mouse,
                keyboardModifiers = heldPointerKeyboardModifiers.merge(eventModifiers),
                nativeEvent = TouchEvent(event),
            )
        return result.anyChangeConsumed
    }

    private inline fun <R> withLtpoSyncReporting(block: () -> R): R {
        val container = controller as? ComposeArkUIViewContainer
            ?: return block()
        return OhosLtpoSyncReportingScope.withContext(container.ltpoReportingContext, block)
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class, ExperimentalComposeUiApi::class)
    fun sendComposeMousePointerEvent(event: napi_value): Boolean {
        return pointerInputRouter.sendMousePointerEvent(event, controller.rawDensity)
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class, ExperimentalComposeUiApi::class)
    fun sendComposePinchPointerEvent(event: napi_value): Boolean {
        return pointerInputRouter.sendPinchPointerEvent(event, controller.rawDensity)
    }

    internal fun dispatchKeyEvent(event: KeyEvent): Boolean = keyInputRouter.dispatchKeyEvent(event)

    internal fun setKeyEventListener(
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
    ) {
        keyInputRouter.setKeyEventListener(onPreviewKeyEvent, onKeyEvent)
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class)
    private fun suppressGCIfNeed(eventType: PointerEventType) {
        when (eventType) {
            PointerEventType.Move -> {
                // Do nothing when move.
            }

            PointerEventType.Press -> configuration.internalStartGCSuppressor()

            else -> configuration.internalStopGCSuppressor()
        }
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeUiApi::class)
    @Composable
    private fun ProvideComposeSceneMediatorCompositionLocals(content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalKeyboardOverlapHeight providesComputed {
                with(scene.density) { keyboardOverlapHeightPx.toDp() }
            },
            LocalKeyboardAvoidFocusOffset provides keyboardAvoidFocusOffsetState.value,
            content = content
        )
    }

    // @todo
    fun getViewHeight():Int = scene.size?.height ?: 0

    companion object {
        internal fun nextNestedScrollWheelSeq(): Long =
            OhosNapiMultiDeviceInputReader.nextNestedScrollWheelSeq()

        private const val TYPE = "type"
        private const val TIMESTAMP = "timestamp"
        private const val IS_COMPOSE_AXIS_EVENT = "isComposeAxisEvent"
        private const val AXIS_ACTION = "axisAction"
        private const val AXIS_HORIZONTAL = "axisHorizontal"
        private const val AXIS_VERTICAL = "axisVertical"
        private const val IS_MOUSE_WHEEL = "isMouseWheel"
        private const val AXIS_X = "x"
        private const val AXIS_Y = "y"
        private const val AXIS_SHIFT_KEY = "shiftKey"

        private val napi_value.isComposeAxisEvent: Boolean
            get() = readBoolean(IS_COMPOSE_AXIS_EVENT)

        private fun napi_value.readBoolean(name: String): Boolean {
            val prop = JsEnv.getNamedProperty(this, name) ?: return false
            return JsEnv.getType(prop) == napi_valuetype.napi_boolean &&
                JsEnv.getValueBool(prop) == true
        }

        private fun napi_value.readInt(name: String): Int {
            val prop = JsEnv.getNamedProperty(this, name) ?: return 0
            return if (JsEnv.isNumber(prop)) JsEnv.getValueInt32(prop, 0) else 0
        }

        private fun napi_value.readNumber(name: String): Double {
            val prop = JsEnv.getNamedProperty(this, name) ?: return 0.0
            return if (JsEnv.isNumber(prop)) JsEnv.getValueDouble(prop) ?: 0.0 else 0.0
        }

        /** Original touch type: 0=Down, 1=Up, 2=Move, 3=Cancel. Used when Cancel (3) triggers cancelPointerInput instead of Release. */
        private val napi_value.rawTouchType: Int
            get() {
                val prop = JsEnv.getNamedProperty(this, TYPE)
                return if (JsEnv.isNumber(prop)) JsEnv.getValueInt32(prop, -1) else -1
            }

        private val napi_value.pointerEventType: PointerEventType
            get() = rawTouchType.asPointerEventType()

        private val napi_value.timestamp: Long
            get() {
                val prop = JsEnv.getNamedProperty(this, TIMESTAMP)
                val nanoTime = if (JsEnv.isNumber(prop)) JsEnv.getValueInt64(prop, currentNanoTime()) else currentNanoTime()
                return (nanoTime / 1E6).toLong()
            }

        /** Used only for logging/display; type=3 (Cancel) does not use this mapping during dispatch, it directly calls cancelPointerInput() */
        private fun Int.asPointerEventType(): PointerEventType = when (this) {
            0 -> PointerEventType.Press // TouchType.Down
            1 -> PointerEventType.Release // Up
            2 -> PointerEventType.Move // Move
            3 -> PointerEventType.Release  // Cancel (Handled separately during dispatch, does not send Release)
            else -> PointerEventType.Unknown
        }

        private fun PointerEventType.isPressed(): Boolean =
            this == PointerEventType.Press || this == PointerEventType.Move

        private fun <K, V> MutableMap<K, V>.removeIf(predicate: (Map.Entry<K, V>) -> Boolean) {
            val iterator = iterator()
            while (iterator.hasNext()) {
                if (predicate(iterator.next())) {
                    iterator.remove()
                }
            }
        }

        private fun napi_value.getChangedPointers(density: Float): List<ComposeScenePointer> {
            val historicalPoints = mutableListOf<HistoricalChange>()
            val historicalPointsFun = JsEnv.getNamedProperty(this, "getHistoricalPoints")
            if (historicalPointsFun != null && JsEnv.getType(historicalPointsFun) == napi_valuetype.napi_function) {
                val historicalPointsArray = JsEnv.callFunction(this, historicalPointsFun)
                if (historicalPointsArray != null && JsEnv.isArray(historicalPointsArray)) {
                    historicalPointsArray.forEachArray { historicalPoint ->
                    if (historicalPoint != null && JsEnv.getType(historicalPoint) == napi_valuetype.napi_object) {
                        val timestamp = historicalPoint.timestamp
                        // TODO: Gavin 2024/12/24 avoid boxing
                        val xProp = JsEnv.getNamedProperty(historicalPoint, "x")
                        val yProp = JsEnv.getNamedProperty(historicalPoint, "y")
                        val x = if (JsEnv.isNumber(xProp)) JsEnv.getValueDouble(xProp)?.toFloat() else null
                        val y = if (JsEnv.isNumber(yProp)) JsEnv.getValueDouble(yProp)?.toFloat() else null
                        if (x != null && y != null) {
                            historicalPoints.add(
                                HistoricalChange(
                                    uptimeMillis = timestamp,
                                    position = Offset(x * density, y * density)
                                )
                            )
                        }
                    }
                }
            }
        }

            val changedPointers = mutableListOf<ComposeScenePointer>()
            val changedTouches = JsEnv.getNamedProperty(this, "changedTouches")
            if (changedTouches != null && JsEnv.isArray(changedTouches)) {
                changedTouches.forEachArray { touchEvent ->
                    if (touchEvent != null && JsEnv.getType(touchEvent) == napi_valuetype.napi_object) {
                        // TODO: Gavin 2024/12/24 avoid boxing
                        val xProp = JsEnv.getNamedProperty(touchEvent, "x")
                        val yProp = JsEnv.getNamedProperty(touchEvent, "y")
                        val typeProp = JsEnv.getNamedProperty(touchEvent, "type")
                        val idProp = JsEnv.getNamedProperty(touchEvent, "id")

                        val x = if (JsEnv.isNumber(xProp)) JsEnv.getValueDouble(xProp)?.toFloat() else null
                        val y = if (JsEnv.isNumber(yProp)) JsEnv.getValueDouble(yProp)?.toFloat() else null
                        val type = if (JsEnv.isNumber(typeProp)) JsEnv.getValueInt32(typeProp) else null
                        val id = if (JsEnv.isNumber(idProp)) JsEnv.getValueInt64(idProp) else null

                        if (x != null && y != null && type != null && id != null) {
                            val pointerType =
                                OhosNapiMultiDeviceInputReader.parsePointerType(touchEvent, PointerType.Touch)
                            changedPointers.add(
                                ComposeScenePointer(
                                    id = PointerId(id),
                                    position = Offset(x * density, y * density),
                                    pressed = type.asPointerEventType().isPressed(),
                                    type = pointerType,
                                    pressure = OhosNapiMultiDeviceInputReader.readPressure(touchEvent, 1f),
                                    historical = historicalPoints
                                )
                            )
                        }
                    }
                }
            }
            return changedPointers
        }

        private inline fun napi_value.forEachArray(
            crossinline block: (napi_value?) -> Unit
        ) {
            val count = JsEnv.getArrayLength(this)
            repeat(count) {
                block(JsEnv.getElement(this, it))
            }
        }
    }
}

/**
 * Maps [PointerEventType] to a stable, lower-snake-case trace event token used as the
 * `compose:ltpo:input:<event>` for SR002 standardized tracing.
 *
 * Keep this in sync with the LTPO touch input trace conventions: tokens must be greppable in
 * Perfetto and consumable by aggregation scripts (no spaces, no enum `toString()` casing drift).
 */
private fun PointerEventType.toLtpoTraceEvent(): String = when (this) {
    PointerEventType.Press -> "ltpo_press"
    PointerEventType.Move -> "ltpo_move"
    PointerEventType.Release -> "ltpo_release"
    PointerEventType.Enter -> "ltpo_enter"
    PointerEventType.Exit -> "ltpo_exit"
    PointerEventType.Scroll -> "ltpo_scroll"
    else -> "ltpo_unknown"
}
