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
    androidx.compose.ui.InternalComposeUiApi::class,
)

package androidx.compose.ui.scene

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.TouchEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.layer.OhosOffscreenSnapshotBudget
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.HistoricalChange
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.interop.ArkUIInteropContext
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.interop.actionCounts
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.HarmonyOSDragAndDropManager
import androidx.compose.ui.platform.LocalKeyboardAvoidFocusOffset
import androidx.compose.ui.platform.LocalKeyboardOverlapHeight
import androidx.compose.ui.platform.MediatorRenderDelegate
import androidx.compose.ui.platform.OhosFrameRateSink
import androidx.compose.ui.platform.OhosLtpoDiagnostics
import androidx.compose.ui.platform.OhosLtpoSyncReportingScope
import androidx.compose.ui.platform.OhosNativeDvsync
import androidx.compose.ui.platform.OhosPlatformPrefetchScheduler
import androidx.compose.ui.platform.OhosScrollJankSession
import androidx.compose.ui.platform.PlatformClipboardProxy
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformContextImpl
import androidx.compose.ui.platform.PlatformDragAndDropManager
import androidx.compose.ui.platform.PlatformTextToolbar
import androidx.compose.ui.platform.PlatformWindowContext
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.platform.ScrollGesturePerformanceHook
import androidx.compose.ui.platform.ScrollJankPageNameRegistry
import androidx.compose.ui.platform.accessibility.AccessibilityProviderHost
import androidx.compose.ui.platform.accessibility.OHOSAccessibilityManager
import androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.platform.textinput.KeyboardVisibilityListenerImpl
import androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
import androidx.compose.ui.platform.textinput.OhosImeVisibilityCoordinator
import androidx.compose.ui.platform.textinput.PhysicalKeyboardState
import androidx.compose.ui.platform.textinput.TextInputService
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.currentNanoTime
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valuetype

@OptIn(InternalComposeUiApi::class, InternalComposeApi::class)
internal class ComposeSceneMediator(
    private val controller: InternalArkUIViewController,
    private val configuration: ComposeArkUIViewControllerConfiguration,
    private val windowContext: PlatformWindowContext,
    private val interopContext: ArkUIInteropContext,
    val coroutineContext: CoroutineContext,
    private val frameRecomposer: FrameRecomposer,
    private val platformWindowInsets: PlatformWindowInsets,
    private val frameRateSink: OhosFrameRateSink? = null,
    accessibilityProviderHost: AccessibilityProviderHost,
    composeSceneFactory:
        (
            invalidate: () -> Unit,
            platformContext: PlatformContext,
            coroutineContext: CoroutineContext,
        ) -> ComposeScene,
    // region Ohos Render Delegate
    private val renderDelegateFactory:
        (
            () -> ComposeScene, FrameRecomposer, SingleComposeSceneRenderingScope,
        ) -> MediatorRenderDelegate,
    // endRegion
) {
    private val keyboardOverlapHeightState: MutableState<Dp> = mutableStateOf(0.dp)
    private val keyboardAvoidFocusOffsetState: MutableState<Dp> = mutableStateOf(0.dp)
    private val accessibilityManager: AccessibilityManager = OHOSAccessibilityManager()

    // region Ohos Render Delegate
    private val semanticsOwnerListener =
        SemanticsOwnerListenerImpl(accessibilityProviderHost, controller, accessibilityManager) {
            targetId ->
            kLog.d(
                "ComposeA11y:",
                "ComposeSceneMediator: onNavigationStable, executing pre-lock for id=$targetId",
            )

            // 1. Reference Flutter logic: Explicitly flush accessibility content when navigation
            // settles
            // CRITICAL: Call pre-lock FIRST to update internal accessibilityFocusedId before ArkUI
            // queries us.
            SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility
                .notifyNavigationFinishedGlobally(targetId)

            // 2. Force accessibility re-sync and layout invalidation to ensure native tree is
            // fresh.
            controller.messenger.send(
                androidx.compose.ui.arkui.COMPOSE_UI_ACCESSIBILITY_REQUEST_SYNC,
                "",
            )
            controller.invalidate()

            // 3. ArkTS notifyPageChanged -> requestFocusForAccessibility: must run AFTER layout +
            // mediator
            // FINAL LANDING. Using 800ms ensures Kotlin-side coordinate sync is ABSOLUTELY
            // finished.
            arkTsA11yPageNotifyJob?.cancel()
            arkTsA11yPageNotifyJob =
                CoroutineScope(coroutineContext).launch {
                    delay(800)
                    if (isDisposed) return@launch
                    controller.invalidate() // Force one last layout-to-semantics sync
                    if (
                        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility
                            .shouldSkipArkTsNotifyPageChangedForStableTarget(targetId)
                    ) {
                        kLog.d(
                            "ComposeA11y:",
                            "ComposeSceneMediator: skip ArkTS notifyPageChanged (accessibility focus already stable on targetId=$targetId)",
                        )
                        return@launch
                    }
                    // Must match ArkTS CMP_ENCODED_ACCESSIBILITY_ID_THRESHOLD
                    // (AccessibilityStateManager.parsePageNotifyPayload).
                    val rf = targetId + 1_000_000_000
                    val payload = "${targetId};rf=$rf"
                    controller.messenger.send(
                        androidx.compose.ui.arkui.COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED,
                        payload,
                    )
                }
        }

    private var isDisposed = false
    /**
     * Deferred to align with [AccessibilityMediator] FINAL LANDING (+layout); early requestFocus
     * draws stale rects.
     */
    private var arkTsA11yPageNotifyJob: Job? = null
    private var bringFocusedIntoViewJob: Job? = null

    // Create a temporary PlatformContext with a temporary dragAndDropManager for scene creation
    // We need to use a real HarmonyOSDragAndDropManager (not Empty) so that
    // isRequestDragAndDropTransferRequired returns true
    // Use a lazy reference to scene that will be initialized later to break the circular dependency
    private var sceneRef: ComposeScene? = null
    private val textInputService = TextInputService()
    private val prefetchSchedulerOwner =
        OhosPlatformPrefetchScheduler.createOwner(controller::invalidate)

    private val tempDragAndDropManager: PlatformDragAndDropManager by lazy {
        HarmonyOSDragAndDropManager(
            viewController = controller,
            getComposeRootDragAndDropNode = {
                sceneRef?.rootDragAndDropNode
                    ?: throw IllegalStateException(
                        "Scene not yet created when accessing rootDragAndDropNode"
                    )
            },
        )
    }

    private val tempPlatformContext: PlatformContext by lazy {
        PlatformContextImpl(
            windowContext,
            textInputService,
            PlatformTextToolbar(controller.messenger, PlatformClipboardProxy(controller.messenger)),
            semanticsOwnerListener,
            densityProvider = { scene.density },
            dragAndDropManager = tempDragAndDropManager, // Use temporary manager instead of Empty
            windowInsets = platformWindowInsets,
            accessibilityManager = accessibilityManager,
            architectureComponentsOwner = controller.architectureComponentsOwner,
            prefetchScheduler = prefetchSchedulerOwner,
        )
    }

    private val sceneRenderingScope = SingleComposeSceneRenderingScope(controller::invalidate)

    internal val scene: ComposeScene by lazy {
        val createdScene =
            composeSceneFactory(
                sceneRenderingScope::onSceneInvalidation,
                tempPlatformContext,
                coroutineContext,
            )
        sceneRef = createdScene
        createdScene
    }

    init {
        // SR002-AR002 (OHOS): Budget is injected and effective only on OHOS. Default 0 produces no
        // behavioral change.
        // Multi-instance scenario: "Last write wins" global budget semantics are used for unified
        // configuration.
        OhosOffscreenSnapshotBudget.maxSizeBytes = configuration.offscreenSnapshotBudgetBytes
        ScrollGesturePerformanceHook.onGestureBlockEntered = { priorityOrd, blockKindOrd ->
            OhosScrollJankSession.onScrollGestureBlockEntered(priorityOrd, blockKindOrd)
            OhosNativeDvsync.onScrollGestureBlock(
                active = true,
                controller = controller,
                scrollPriorityOrdinal = priorityOrd,
                blockKindOrdinal = blockKindOrd,
            )
        }
        ScrollGesturePerformanceHook.onGestureBlockExited = { priorityOrd, blockKindOrd ->
            OhosNativeDvsync.onScrollGestureBlock(
                active = false,
                controller = controller,
                scrollPriorityOrdinal = priorityOrd,
                blockKindOrdinal = blockKindOrd,
            )
            OhosScrollJankSession.onScrollGestureBlockExited(priorityOrd, blockKindOrd)
        }
        ScrollJankPageNameRegistry.controllerId = controller.id
        OhosImeVisibilityCoordinator.bindEnsureListenerInstalled(
            owner = this,
            action = ::ensureKeyboardVisibilityListener,
        )
        PhysicalKeyboardState.bindTextInputFocusedCheck(this) {
            if (isDisposed) false
            else scene.focusManager.hasFocusedTextInput(currentSemanticsOwner())
        }
        OhosImeGeometryReconciler.bindBringFocusedIntoView(this) {
            if (isDisposed) return@bindBringFocusedIntoView
            bringFocusedIntoViewJob?.cancel()
            bringFocusedIntoViewJob =
                CoroutineScope(coroutineContext).launch {
                    withFrameNanos {}
                    withFrameNanos {}
                    if (!isActive || isDisposed) return@launch
                    val focusOwner = scene.focusManager.accessFocusOwner()
                    val node = focusOwner.activeFocusTargetNode
                    if (node == null || !node.isAttached) return@launch
                    val rect = focusOwner.getFocusRect()
                    val viewHeight = getViewHeight().toFloat()
                    val keyboardHeight =
                        with(scene.density) { keyboardOverlapHeightState.value.toPx() }
                    val visibleBottom = (viewHeight - keyboardHeight).coerceAtLeast(0f)
                    val needsBringIntoView =
                        rect == null ||
                            rect.bottom <= 0f ||
                            rect.top >= viewHeight ||
                            rect.top < 0f ||
                            rect.bottom > visibleBottom
                    if (needsBringIntoView) node.bringIntoView()
                }
        }
    }

    private val renderDelegate: MediatorRenderDelegate by lazy {
        renderDelegateFactory({ scene }, frameRecomposer, sceneRenderingScope)
    }
    // endRegion

    private val keyboardVisibilityListenerDelegate = lazy {
        KeyboardVisibilityListenerImpl(
                density = { scene.density },
                keyboardOverlapHeightState = keyboardOverlapHeightState,
                keyboardAvoidFocusOffsetState = keyboardAvoidFocusOffsetState,
                sceneMediatorProvider = { this },
                focusManagerProvider = { scene.focusManager },
                interopWrapping = (controller as ComposeArkUIViewContainer).interopWrapping,
                // Reuse the mediator's coroutineContext (which carries the Compose frame
                // clock) to drive the keyboard inset animation.
                coroutineScope = CoroutineScope(coroutineContext),
            )
            .also(OhosImeVisibilityCoordinator::install)
    }
    private val keyboardVisibilityListener by keyboardVisibilityListenerDelegate

    /** Eager-init before sendKeyboardStatus; the status can arrive before a height callback. */
    private fun ensureKeyboardVisibilityListener() {
        if (!isDisposed) keyboardVisibilityListener
    }

    private val activeChangedPointers = mutableMapOf<PointerId, ComposeScenePointer>()

    /** Ctrl/Shift/Alt held across key streams and merged into pointer/axis events. */
    private val heldPointerKeyboardModifiers = OhosHeldPointerKeyboardModifiers()

    private val pointerInputRouter by lazy {
        OhosComposePointerInputRouter(
            scene = { scene },
            heldModifiers = heldPointerKeyboardModifiers,
            activeChangedPointers = activeChangedPointers,
            suppressGc = ::suppressGCIfNeed,
        )
    }

    private val keyInputRouter by lazy {
        OhosComposeKeyInputRouter(
            textInputService = textInputService,
            scene = { scene },
            heldModifiers = heldPointerKeyboardModifiers,
            pointerInputRouter = pointerInputRouter,
        )
    }

    internal fun currentSemanticsOwner() = semanticsOwnerListener?.currentSemanticsOwner

    // @todo
    fun setSize(width: Int, height: Int) {
        val density = controller.density
        val fontScale = controller.fontScale
        val fontWeightScale = controller.fontWeightScale
        val boldTextEnabled = controller.boldTextEnabled
        androidx.compose.ui.graphics.kLog.d(
            "FONT ComposeSceneMediator:setSize density=$density, fontScale=$fontScale, fontWeightScale=$fontWeightScale, boldTextEnabled=$boldTextEnabled"
        )
        androidx.compose.ui.text.font.OHOSResolveInterceptor.fontWeightScale = fontWeightScale
        androidx.compose.ui.text.font.OHOSResolveInterceptor.boldTextEnabled = boldTextEnabled
        scene.density = Density(density, fontScale)
        val bounds = scene.size
        if (bounds?.width != width || bounds.height != height) {
            // region Ohos Code
            scene.size = IntRect(0, 0, width, height).size
            // endregion
            // region Ohos Render Delegate
            renderDelegate.setRenderSize(width, height)
            // endRegion
        }
    }

    fun onSurfaceShow() {
        // region Ohos Render Delegate
        renderDelegate.resetSurface()
        // endRegion
    }

    internal fun dispatchKeyEvent(event: KeyEvent): Boolean = keyInputRouter.dispatchKeyEvent(event)

    internal fun setKeyEventListener(
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
    ) {
        keyInputRouter.setKeyEventListener(onPreviewKeyEvent, onKeyEvent)
    }

    fun onConfigurationUpdate() {
        // Update font weight configuration to interceptor
        androidx.compose.ui.text.font.OHOSResolveInterceptor.fontWeightScale =
            controller.fontWeightScale
        androidx.compose.ui.text.font.OHOSResolveInterceptor.boldTextEnabled =
            controller.boldTextEnabled

        // Update scene density
        scene.density = Density(controller.density, controller.fontScale)

        androidx.compose.ui.graphics.kLog.d(
            "FONT ComposeSceneMediator onConfigurationUpdate: density=${scene.density.density}, fontScale=${scene.density.fontScale}, fontWeightScale=${controller.fontWeightScale}, boldTextEnabled=${controller.boldTextEnabled}"
        )

        // Force re-render
        controller.invalidate()
    }

    fun setContent(content: @Composable () -> Unit) {
        scene.setContent { ProvideComposeSceneMediatorCompositionLocals(content) }
    }

    fun onDraw(canvas: Canvas?, id: String, timestamp: Long, targetTimestamp: Long) {
        withLtpoSyncReporting {
            // region Ohos Render Delegate
            renderDelegate.draw(canvas, id, timestamp, targetTimestamp)
            // endRegion
            // processInteropActions needs to be placed behind render.draw() to avoid drawing out of
            // sync problems
            processInteropActions()
            val frameTimeNanos = when {
                timestamp > 0L -> timestamp
                targetTimestamp > 0L -> targetTimestamp
                else -> currentNanoTime()
            }
            prefetchSchedulerOwner.onFrame(frameTimeNanos)
        }
    }

    fun onFusionFrameStarted() {
        prefetchSchedulerOwner.useFusionIdleBudget()
    }

    fun onFusionFrameIdle(timeLeftNanos: Long) {
        prefetchSchedulerOwner.onFusionFrameIdle(timeLeftNanos)
    }

    fun onBackgroundFramePulse(timestamp: Long) {
        withLtpoSyncReporting {
            if (hasBackgroundFrameDemand()) {
                frameRecomposer.performFrame(timestamp)
                if (hasBackgroundFrameDemand()) {
                    controller.invalidate()
                }
            }
        }
    }

    fun hasBackgroundFrameDemand(): Boolean {
        if (isDisposed) return false
        return frameRecomposer.hasPendingWork() || scene.hasInvalidations()
    }

    fun onBackgroundIdlePulse() {
        withLtpoSyncReporting { frameRecomposer.performTrampolineDispatch() }
    }

    fun keyboardWillShow(keyboardHeight: Float) {
        if (isDisposed) return
        keyboardVisibilityListener.keyboardWillShow(keyboardHeight)
    }

    fun keyboardWillHide() {
        if (isDisposed) return
        // keyboardHeightChange height=0 is geometry, not proof that the IME was dismissed. While
        // the semantic inputMethod listener is active, sendKeyboardStatus drives the reset.
        if (InputMethodManager.currentListenedToken() != 0L) return
        keyboardVisibilityListener.keyboardInsetWillAnimateToZero()
    }

    fun keyboardInsetWillAnimateToZero() {
        if (isDisposed) return
        keyboardVisibilityListener.keyboardInsetWillAnimateToZero()
    }

    fun onPageShow() {
        // When page returns to foreground, trigger page-show focus refresh.
        // Multi-instance: only the heuristic page owner runs it so embedded surfaces
        // do not contend for default accessibility focus.
        if (
            SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility
                .shouldRunPageShowGlobalFocusClear(controller.id)
        ) {
            SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.refreshPageShowFocusGlobally()
        }
    }

    fun onPageHide() {
        // Currently no-op; visibility state is already handled by render backends.
    }

    fun onCoordinateOffsetsChanged() {
        if (isDisposed) return
        sceneRef?.let {
            it.invalidatePositionInWindow()
            it.invalidatePositionOnScreen()
        }
        controller.invalidate()
    }

    fun dispose() {
        if (isDisposed) return

        // Resources will be released after scene is closed, no need to set scene = null
        isDisposed = true
        OhosImeVisibilityCoordinator.clearEnsureListenerInstalled(this)
        PhysicalKeyboardState.unbindTextInputFocusedCheck(this)
        OhosImeGeometryReconciler.unbindBringFocusedIntoView(this)
        bringFocusedIntoViewJob?.cancel()
        bringFocusedIntoViewJob = null
        // Cancel delayed keyboard work before scene.close() disposes RootNodeOwner. Avoid
        // initializing the lazy listener during teardown when this scene never received an IME
        // callback.
        if (keyboardVisibilityListenerDelegate.isInitialized()) {
            OhosImeVisibilityCoordinator.uninstall(keyboardVisibilityListener)
            keyboardVisibilityListener.dispose()
        }
        arkTsA11yPageNotifyJob?.cancel()
        arkTsA11yPageNotifyJob = null
        prefetchSchedulerOwner.dispose()
        scene.close()
        frameRecomposer.close()
        // region Ohos Render Delegate
        renderDelegate.dispose()
        semanticsOwnerListener?.dispose()
        // endRegion
        // After scene is disposed all ArkUI interop actions can't be deferred to be synchronized
        // with rendering
        // Thus they need to be executed now.
        processInteropActions()
    }

    fun closeRender() {
        // region Ohos Render Delegate
        renderDelegate.close()
        // endRegion
    }

    private fun processInteropActions() {
        val interopTransaction = interopContext.retrieve()
        val actionCounts = interopTransaction.actionCounts()
        OhosTrace.traceSync("ui", "interop_arkui", "process_actions") {
            OhosTrace.traceValue(
                "ui",
                "interop_arkui",
                "action_count",
                interopTransaction.actions.size.toLong(),
                "count",
            )
            OhosTrace.traceValue(
                "ui",
                "interop_arkui",
                "view_added_action_count",
                actionCounts.addedViews.toLong(),
                "count",
            )
            OhosTrace.traceValue(
                "ui",
                "interop_arkui",
                "view_removed_action_count",
                actionCounts.removedViews.toLong(),
                "count",
            )
            OhosTrace.traceValue(
                "ui",
                "interop_arkui",
                "generic_action_count",
                actionCounts.genericActions.toLong(),
                "count",
            )
            interopTransaction.actions.fastForEach { it() }
        }
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class)
    fun sendPointerEvent(env: napi_env, event: napi_value): Boolean {
        return withLtpoSyncReporting { sendPointerEventInner(env, event) }
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class)
    private fun sendPointerEventInner(env: napi_env, event: napi_value): Boolean {
        dispatchAxisEventIfPresent(event)?.let {
            return it
        }

        pointerInputRouter.dispatchScrollIfPresent(
            event = event,
            density = scene.density.density,
            getChangedPointers = { nativeEvent, density ->
                nativeEvent.getChangedPointers(density)
            },
            eventTimestampMillis = { nativeEvent -> nativeEvent.timestamp },
        )?.let { return it }

        // region Ohos Pointer Cancel Handling
        // 3 = Cancel: Invalidate the current touch stream, consistent with Android's ACTION_CANCEL
        if (event.rawTouchType == 3) {
            if (OhosLtpoDiagnostics.LOG_ENABLED) {
                kLog.i(
                    "CMP_LTPO sendPointerEvent cancel",
                    "activePointers=${activeChangedPointers.size}",
                )
            }
            if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                OhosTrace.traceSync("ui", "input_dispatch", "ltpo_cancel") {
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
        // endRegion
        val eventType = event.pointerEventType
        suppressGCIfNeed(eventType)
        when (eventType) {
            PointerEventType.Press,
            PointerEventType.Move -> {
                if (OhosLtpoDiagnostics.LOG_ENABLED) {
                    kLog.i("CMP_LTPO sendPointerEvent type=$eventType", "touchActive=true")
                }
                if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                    OhosTrace.traceSync("ui", "input_dispatch", eventType.toLtpoTraceEvent()) {
                        frameRateSink?.onTouchActive(true)
                    }
                } else {
                    frameRateSink?.onTouchActive(true)
                }
            }
            PointerEventType.Release -> {
                if (OhosLtpoDiagnostics.LOG_ENABLED) {
                    kLog.i("CMP_LTPO sendPointerEvent type=$eventType", "touchActive=false")
                }
                if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                    OhosTrace.traceSync("ui", "input_dispatch", eventType.toLtpoTraceEvent()) {
                        frameRateSink?.onTouchActive(false)
                    }
                } else {
                    frameRateSink?.onTouchActive(false)
                }
            }
            else -> Unit
        }

        val changedPointers = event.getChangedPointers(scene.density.density)
        if (changedPointers.isEmpty()) {
            androidx.compose.ui.graphics.kLog.d(
                "ComposeSceneMediator: sendPointerEvent changedPointers is empty"
            )
            return false
        }

        // remove the inactive touches.
        activeChangedPointers.removeIf { (_, pointer) -> !pointer.pressed }
        // put the changed touches.
        activeChangedPointers.putAll(changedPointers.associateBy { it.id })
        val pointers = activeChangedPointers.values.toList()

        androidx.compose.ui.graphics.kLog.d(
            "ComposeSceneMediator: sendPointerEvent type=$eventType, pointersCount=${pointers.size}"
        )

        val result =
            OhosTrace.withChain("ui", "input_pointer", "dispatch_lifecycle") {
                OhosTrace.traceSync("ui", "input_pointer", "send_pointer_event") {
                    OhosTrace.traceValue(
                        "ui",
                        "input_pointer",
                        "active_pointers",
                        pointers.size.toLong(),
                        "count",
                    )
                    scene.sendPointerEvent(
                        eventType = eventType,
                        pointers = pointers,
                        buttons = pointerInputRouter.aggregateScenePointerButtons(pointers),
                        keyboardModifiers = OhosNapiMultiDeviceInputReader.readKeyboardModifiers(event),
                        scrollDelta = Offset.Zero,
                        timeMillis = event.timestamp,
                        nativeEvent = TouchEvent(event),
                        button =
                            OhosNapiMultiDeviceInputReader.pickChangedButton(
                                changedPointers,
                                eventType,
                            ),
                    )
                }
            }
        val consumed = result.anyChangeConsumed
        OhosTrace.traceValue("ui", "input_pointer", "consumed", if (consumed) 1L else 0L, "bool")
        return consumed
    }

    @OptIn(InternalComposeUiApi::class)
    private fun dispatchAxisEventIfPresent(event: napi_value): Boolean? {
        if (!event.isComposeAxisEvent) return null

        val density = scene.density.density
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
        val position =
            Offset(
                event.readNumber(AXIS_X).toFloat() * density,
                event.readNumber(AXIS_Y).toFloat() * density,
            )

        val result =
            scene.sendPointerEvent(
                eventType = dispatch.eventType,
                position = position,
                scrollDelta = dispatch.scrollDelta,
                panGestureOffset = dispatch.panOffset,
                timeMillis = event.timestamp,
                type = PointerType.Mouse,
                keyboardModifiers =
                    heldPointerKeyboardModifiers.merge(
                        PointerKeyboardModifiers(
                            isCtrlPressed = event.readBoolean(AXIS_CTRL_KEY),
                            isShiftPressed = event.readBoolean(AXIS_SHIFT_KEY),
                            isAltPressed = event.readBoolean(AXIS_ALT_KEY),
                        )
                    ),
                nativeEvent = TouchEvent(event),
            )
        return result.anyChangeConsumed
    }

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class, ExperimentalComposeUiApi::class)
    fun sendComposeMousePointerEvent(event: napi_value): Boolean =
        pointerInputRouter.sendMousePointerEvent(event, scene.density.density)

    @OptIn(InternalComposeApi::class, ExperimentalComposeApi::class, ExperimentalComposeUiApi::class)
    fun sendComposePinchPointerEvent(event: napi_value): Boolean =
        pointerInputRouter.sendPinchPointerEvent(event, scene.density.density)

    private inline fun <R> withLtpoSyncReporting(block: () -> R): R {
        val container = controller as? ComposeArkUIViewContainer ?: return block()
        return OhosLtpoSyncReportingScope.withContext(container.ltpoReportingContext, block)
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
            LocalKeyboardOverlapHeight provides keyboardOverlapHeightState.value,
            LocalKeyboardAvoidFocusOffset provides keyboardAvoidFocusOffsetState.value,
            content = content,
        )
    }

    // @todo
    fun getViewHeight(): Int = scene.size?.height ?: 0

    companion object {
        private const val TYPE = "type"
        private const val TIMESTAMP = "timestamp"
        private const val IS_COMPOSE_AXIS_EVENT = "isComposeAxisEvent"
        private const val AXIS_ACTION = "axisAction"
        private const val AXIS_HORIZONTAL = "axisHorizontal"
        private const val AXIS_VERTICAL = "axisVertical"
        private const val IS_MOUSE_WHEEL = "isMouseWheel"
        private const val AXIS_X = "x"
        private const val AXIS_Y = "y"
        private const val AXIS_CTRL_KEY = "ctrlKey"
        private const val AXIS_SHIFT_KEY = "shiftKey"
        private const val AXIS_ALT_KEY = "altKey"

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

        /**
         * Original touch type: 0=Down, 1=Up, 2=Move, 3=Cancel. Used when Cancel (3) triggers
         * cancelPointerInput instead of Release.
         */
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
                val nanoTime =
                    if (JsEnv.isNumber(prop)) JsEnv.getValueInt64(prop, currentNanoTime())
                    else currentNanoTime()
                return (nanoTime / 1E6).toLong()
            }

        /**
         * Used only for logging/display; type=3 (Cancel) does not use this mapping during dispatch,
         * it directly calls cancelPointerInput()
         */
        private fun Int.asPointerEventType(): PointerEventType =
            when (this) {
                0 -> PointerEventType.Press // TouchType.Down
                1 -> PointerEventType.Release // Up
                2 -> PointerEventType.Move // Move
                3 ->
                    PointerEventType
                        .Release // Cancel (Handled separately during dispatch, does not send
                // Release)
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
            if (
                historicalPointsFun != null &&
                    JsEnv.getType(historicalPointsFun) == napi_valuetype.napi_function
            ) {
                val historicalPointsArray = JsEnv.callFunction(this, historicalPointsFun)
                if (historicalPointsArray != null && JsEnv.isArray(historicalPointsArray)) {
                    historicalPointsArray.forEachArray { historicalPoint ->
                        if (
                            historicalPoint != null &&
                                JsEnv.getType(historicalPoint) == napi_valuetype.napi_object
                        ) {
                            val timestamp = historicalPoint.timestamp
                            // TODO: Gavin 2024/12/24 avoid boxing
                            val xProp = JsEnv.getNamedProperty(historicalPoint, "x")
                            val yProp = JsEnv.getNamedProperty(historicalPoint, "y")
                            val x =
                                if (JsEnv.isNumber(xProp)) JsEnv.getValueDouble(xProp)?.toFloat()
                                else null
                            val y =
                                if (JsEnv.isNumber(yProp)) JsEnv.getValueDouble(yProp)?.toFloat()
                                else null
                            if (x != null && y != null) {
                                historicalPoints.add(
                                    HistoricalChange(
                                        uptimeMillis = timestamp,
                                        position = Offset(x * density, y * density),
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
                    if (
                        touchEvent != null &&
                            JsEnv.getType(touchEvent) == napi_valuetype.napi_object
                    ) {
                        // TODO: Gavin 2024/12/24 avoid boxing
                        val xProp = JsEnv.getNamedProperty(touchEvent, "x")
                        val yProp = JsEnv.getNamedProperty(touchEvent, "y")
                        val typeProp = JsEnv.getNamedProperty(touchEvent, "type")
                        val idProp = JsEnv.getNamedProperty(touchEvent, "id")

                        val x =
                            if (JsEnv.isNumber(xProp)) JsEnv.getValueDouble(xProp)?.toFloat()
                            else null
                        val y =
                            if (JsEnv.isNumber(yProp)) JsEnv.getValueDouble(yProp)?.toFloat()
                            else null
                        val type =
                            if (JsEnv.isNumber(typeProp)) JsEnv.getValueInt32(typeProp) else null
                        val id = if (JsEnv.isNumber(idProp)) JsEnv.getValueInt64(idProp) else null

                        if (x != null && y != null && type != null && id != null) {
                            changedPointers.add(
                                ComposeScenePointer(
                                    id = PointerId(id),
                                    position = Offset(x * density, y * density),
                                    pressed = type.asPointerEventType().isPressed(),
                                    type = PointerType.Touch,
                                    pressure = 1f,
                                    historical = historicalPoints,
                                )
                            )
                        }
                    }
                }
            }
            return changedPointers
        }

        private inline fun napi_value.forEachArray(crossinline block: (napi_value?) -> Unit) {
            val count = JsEnv.getArrayLength(this)
            repeat(count) { block(JsEnv.getElement(this, it)) }
        }
    }
}

/**
 * Maps [PointerEventType] to a stable, lower-snake-case trace event token used as the `event`
 * segment of `ui/input_dispatch/<event>` for SR002 standardized tracing.
 *
 * Keep this in sync with the LTPO touch input trace conventions: tokens must be greppable in
 * Perfetto and consumable by aggregation scripts (no spaces, no enum `toString()` casing drift).
 */
private fun PointerEventType.toLtpoTraceEvent(): String =
    when (this) {
        PointerEventType.Press -> "ltpo_press"
        PointerEventType.Move -> "ltpo_move"
        PointerEventType.Release -> "ltpo_release"
        PointerEventType.Enter -> "ltpo_enter"
        PointerEventType.Exit -> "ltpo_exit"
        PointerEventType.Scroll -> "ltpo_scroll"
        else -> "ltpo_unknown"
    }
