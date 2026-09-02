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

@file:Suppress("FunctionName")
@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
)

package androidx.compose.ui.arkui

import androidx.annotation.CallSuper
import androidx.annotation.MainThread
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.annotation.InternalComposeApi
import androidx.compose.ui.arkui.backhandler.OnBackPressedDispatcher
import androidx.compose.ui.arkui.backhandler.OnBackPressedDispatcherOwner
import androidx.compose.ui.arkui.backhandler.PlatformOnBackPressedDispatcher
import androidx.compose.ui.arkui.density.DensityManager
import androidx.compose.ui.arkui.extra.DefaultExtraStorage
import androidx.compose.ui.arkui.extra.ExtraStorage
import androidx.compose.ui.arkui.extra.ExtraStorageOwner
import androidx.compose.ui.arkui.frame.FrameController
import androidx.compose.ui.arkui.messenger.MessengerImpl
import androidx.compose.ui.arkui.messenger.MessengerOwner
import androidx.compose.ui.arkui.messenger.RemoteMessengerImpl
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_wrapped
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_finishDraw
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_isEglReady
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_prepareDraw
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_releaseEGL
import androidx.compose.ui.arkui.window.WindowStageEvent
import androidx.compose.ui.arkui.window.WindowStageManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.KLogConfig
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosComposeRuntimeTracerInstaller
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.interop.TraceChainToken
import androidx.compose.ui.napi.DisposableRef
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.platform.AppIconProvider
import androidx.compose.ui.platform.ChoreographerManager
import androidx.compose.ui.platform.Context
import androidx.compose.ui.platform.ContextImpl
import androidx.compose.ui.platform.DefaultArchitectureComponentsOwner
import androidx.compose.ui.platform.FramePipelineMetrics
import androidx.compose.ui.platform.FusionRendererNapiBridge
import androidx.compose.ui.platform.IVsyncProxy
import androidx.compose.ui.platform.JsRenderNodeBridge
import androidx.compose.ui.platform.LowMemoryMonitor
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.OhosNativeDvsync
import androidx.compose.ui.platform.PlatformArchitectureComponentsOwner
import androidx.compose.ui.platform.UIContext
import androidx.compose.ui.platform.UIContextImpl
import androidx.compose.ui.platform.accessibility.OHNativeXComponent
import androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
import androidx.compose.ui.platform.accessibility.isFocusableForAccessibility
import androidx.compose.ui.platform.textinput.PhysicalKeyboardState
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.text.platform.OhosNapiTextPlatformProvider
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.currentNanoTime
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Upper bound for trusting (vsync timestamp → frame work start) delta; larger treated as different
 * clock domain.
 */
private const val FRAME_PIPE_DISPATCH_MAX_NS = 1_000_000_000L

/**
 * ArkUIViewController provides interaction capabilities between Compose and HarmonyOS ArkUI.
 *
 * @author gavinbaoliu
 * @since 2024/5/9
 */
/**
 * A temporary upper bound applied to an [ArkUIViewController]'s lifecycle.
 *
 * [dispose] is idempotent. Disposing the last active limit restores the controller to the state
 * currently requested by its ArkUI host.
 */
public interface LifecycleLimitHandle {
    public fun dispose()
}

sealed interface ArkUIViewController :
    ViewModelStoreOwner, LifecycleOwner, OnBackPressedDispatcherOwner, ExtraStorageOwner {

    /** Return harmony ArkUI Context */
    val context: Context

    /** Return harmony arkUI UIContext */
    val uiContext: UIContext

    /** Return the nano time at which the drawing of the view hierarchy started. */
    val drawingTime: Long

    /** Return the layout direction. */
    val layoutDirection: LayoutDirection

    /**
     * Restricts this controller's lifecycle without overriding the state requested by its host.
     *
     * Multiple limits can coexist. The most restrictive active limit wins until its handle is
     * disposed. Temporary limits support [Lifecycle.State.CREATED] and [Lifecycle.State.STARTED].
     */
    @MainThread fun acquireLifecycleLimit(maxState: Lifecycle.State): LifecycleLimitHandle
}

// ParentScrollBridgeBinderKey + nested-scroll @CName entries live in
// ArkUIViewControllerNestedScrollBridge.kt.

/**
 * InternalArkUIViewController bridges interaction logic between Compose and HarmonyOS ArkUI. These
 * APIs are internal.
 */
internal sealed interface InternalArkUIViewController :
    ArkUIViewController, MessengerOwner, IVsyncProxy {
    val id: String
    val density: Float
    val fontScale: Float
    val fontWeightScale: Float
    val boldTextEnabled: Boolean
    val colorMode: Int
    val architectureComponentsOwner: PlatformArchitectureComponentsOwner

    fun onWindowStageEvent(block: () -> Unit): () -> Unit

    fun isEglReady(): Boolean

    fun aboutToAppear() {}

    fun aboutToDisappear() {}

    fun onPageShow()

    fun onPageHide()

    fun onBackPress(): Boolean = false

    fun onSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {}

    fun onSurfaceChanged(width: Int, height: Int) {}

    fun onSurfaceShow() {}

    fun onSurfaceHide() {}

    fun onSurfaceDestroyed() {}

    fun onFrame(timestamp: Long, targetTimestamp: Long) {}

    fun onIdle(timeLeft: Long) {}

    fun onFocusEvent() {}

    fun onKeyEvent() {}

    fun dispatchComposeKeyEvent(
        keyCode: Long,
        nativeAction: Int,
        modifierKeyStates: Long,
    ): Boolean = false

    fun onConfigurationUpdate() {}

    fun onCoordinateOffsetsChanged(positionInWindow: Offset, positionOnScreen: Offset) {}

    fun onCoordinateOffsetsCleared() {}

    fun dispatchTouchEvent(nativeTouchEvent: napi_value, ignoreInteropView: Boolean) = false

    fun dispatchComposeMouseEvent(nativeMouseEvent: napi_value): Boolean = false

    fun dispatchComposePinchEvent(nativePinchEvent: napi_value): Boolean = false

    fun dispatchMouseEvent() {}

    fun dispatchHoverEvent() {}

    fun keyboardWillShow(keyboardHeight: Float) {}

    fun keyboardWillHide() {}

    fun invalidate() {}

    fun requestSyncRefresh(): Int

    fun cancelSyncRefresh(refreshId: Int)

    fun acquireLifecycleLimitToken(maxState: Lifecycle.State): Long

    fun releaseLifecycleLimitToken(token: Long)

    fun findNodeIdAt(x: Float, y: Float): Int = -1

    fun onDraw(canvas: Canvas?, timestamp: Long, targetTimestamp: Long) {}

    fun onFinalize() {}

    var semanticsOwner: SemanticsOwner?
}

private val syncRefreshTraceLock = platformLockObject()
private val syncRefreshTraceChains = mutableMapOf<String, TraceChainToken>()
private val keyboardTraceChains = mutableMapOf<String, TraceChainToken>()

private fun syncRefreshTraceKey(controllerId: String, refreshId: Int): String =
    "$controllerId#$refreshId"

abstract class BasicArkUIViewController(coroutineContext: CoroutineContext) :
    InternalArkUIViewController {

    companion object {
        /** 100 * 100ms = stop after 10s of no work. */
        private const val IdleTicksToStop = 100
        /** Short kickstart pulse count when initial frame demand exists. */
        private const val BackgroundKickstartFrames = 12
        /** Consecutive demand threshold to avoid waking on transient spikes. */
        private const val BackgroundDemandStreakThreshold = 3
        /** Use stricter threshold after kickstart to suppress background noise. */
        private const val BackgroundDemandStreakThresholdAfterKickstart = 8
        /** Minimum idle pulse interval to avoid background self-excitation. */
        private const val BackgroundIdlePulseIntervalNanos = 250_000_000L // 250ms
        /** All instances in background longer than this (ns) and still have work → anomaly. */
        private const val BackgroundVsyncAnomalyThresholdNs = 30_000_000_000L // 30s
        /** Throttle: log anomaly stack at most once per this interval (ns). */
        private const val BackgroundVsyncAnomalyLogCooldownNs = 60_000_000_000L // 60s

        private val controllerMap: MutableMap<String, BasicArkUIViewController> = mutableMapOf()

        // Render backend id (set once from native wrapper during controller init):
        // 0 -> skia (self-render), 1 -> fusion-renderer (unified render)
        @Volatile private var rendererBackendId: Int = 1

        // True once setRendererBackendIdFromNative has been called at least once.
        // Prevents premature frameDispatcher lazy-init with the wrong default backend id
        // (e.g. when onPageShow fires before ctrl.init() in a "both" mode klib).
        @Volatile
        internal var rendererBackendIdExplicitlySet: Boolean = false
            private set

        internal fun setRendererBackendIdFromNative(id: Int) {
            rendererBackendId = id
            rendererBackendIdExplicitlySet = true
            androidx.compose.ui.platform.setRendererBackendId(id)
            kLog.d("BasicArkUIViewController rendererBackendId=$id")
        }

        internal fun getRendererBackendIdForNative(): Int = rendererBackendId

        init {
            OhosComposeRuntimeTracerInstaller.ensureInstalled()
            kLog.d("InternalArkUIViewController companion object initialized")
        }

        fun setId(id: String, controller: BasicArkUIViewController) {
            controllerMap[id] = controller
        }

        fun getController(id: String): BasicArkUIViewController? {
            return controllerMap[id]
        }

        fun remove(id: String) {
            controllerMap.remove(id)
        }

        /**
         * Number of registered controllers; used to reset global state only when last instance
         * disappears.
         */
        internal fun getControllerCount(): Int = controllerMap.size

        /** Active controllers used to retain VSync for multi-surface pages. */
        internal fun getActiveControllerCount(): Int = controllerMap.values.count { it.isActive() }

        /**
         * Returns (true, earliestBackgroundEnterTimeNs) when all controllers are in background;
         * null otherwise. Used for S006 anomaly: all instances in background for long time but
         * still holding VSync.
         */
        private fun getBackgroundVsyncAnomalyInfo(): Pair<Boolean, Long>? {
            val map = controllerMap
            if (map.isEmpty()) return null
            val inactive = map.values.filter { !it.isActive() }
            if (inactive.size != map.size) return null
            val minTime = inactive.minOfOrNull { it.backgroundEnterTimeNs } ?: return null
            return Pair(true, minTime)
        }

        @Volatile private var lastBackgroundVsyncAnomalyLogNs = 0L

        /**
         * S006 exception branch: In Debug mode, record stack traces of who is holding VSync while
         * all instances are in background for a long time (e.g. runaway animation or timer).
         */
        private fun logBackgroundVsyncAnomalyStack(triggerController: BasicArkUIViewController) {
            val heartbeatStack = Throwable().stackTraceToString()
            val controllersWithWork =
                controllerMap.values.filter { it.hasBackgroundPulseWork() }.map { it.id }
            kLog.w(
                "[BackgroundVsyncAnomaly] All instances in background for >30s but VSync still held. " +
                    "Controllers with pulse work: $controllersWithWork. " +
                    "PendingChoreographerCallbacks=${ChoreographerManager.hasPendingCallbacks()}. " +
                    "Heartbeat (driver) thread stack:\n$heartbeatStack"
            )
            CoroutineScope(MainDispatcherFactory.getDispatcher() + SupervisorJob()).launch {
                val mainStack = Throwable().stackTraceToString()
                kLog.w("[BackgroundVsyncAnomaly] Main thread (VSync consumer) stack:\n$mainStack")
            }
        }

        /**
         * Call from background heartbeat when hasWork is true: if all instances in background for
         * longer than threshold and Debug mode, record VSync holder stack traces (throttled).
         * Non-Debug: returns immediately so there is zero overhead.
         */
        internal fun tryLogBackgroundVsyncAnomalyStackIfNeeded(
            controller: BasicArkUIViewController
        ) {
            if (KLogConfig.MIN_LOG_LEVEL > 2) return // Debug mode only; no work in non-Debug
            val now = org.jetbrains.skiko.currentNanoTime()
            val anomalyInfo = getBackgroundVsyncAnomalyInfo() ?: return
            if (now - anomalyInfo.second < BackgroundVsyncAnomalyThresholdNs) return
            if (now - lastBackgroundVsyncAnomalyLogNs < BackgroundVsyncAnomalyLogCooldownNs) return
            lastBackgroundVsyncAnomalyLogNs = now
            logBackgroundVsyncAnomalyStack(controller)
        }
    }

    /**
     * Whether this controller should run a background heartbeat to drive ChoreographerManager when
     * the page is inactive.
     *
     * Return `true` (default) if the rendering pipeline relies on native VSync callbacks driven by
     * XComponent — the heartbeat keeps background animations and delayed coroutines running.
     *
     * Return `false` if VSync is externally driven (e.g. ArkTS RenderNode callbacks) and driving
     * ChoreographerManager from the heartbeat thread would be unsafe.
     *
     * Subclasses should override based on their rendering pipeline, NOT by querying a global
     * render-backend ID.
     */
    protected open fun shouldRunBackgroundHeartbeat(): Boolean = true

    /**
     * Called after [onDraw] completes inside the frame loop.
     *
     * The default implementation calls [finishDraw] to flush the EGL surface. Subclasses whose
     * rendering pipeline does not use EGL (e.g. RenderNode-based backends) should override this to
     * a no-op.
     */
    protected open fun onFrameDrawFinished() {
        finishDraw()
    }

    private val coroutineScope = CoroutineScope(coroutineContext)
    private val lifecycleRegistry by lazy(LazyThreadSafetyMode.NONE) { LifecycleRegistry(this) }
    private var hostLifecycleState = Lifecycle.State.INITIALIZED
    private val lifecycleLimits = mutableMapOf<Long, Lifecycle.State>()
    private var nextLifecycleLimitToken = 0L
    private var lifecycleDestroyed = false
    private val stableViewModelStore = ViewModelStore()
    override val architectureComponentsOwner =
        DefaultArchitectureComponentsOwner(viewModelStore = stableViewModelStore)
    private val navigationEventInput = DirectNavigationEventInput()
    private val architectureLifecycleObserver = LifecycleEventObserver { _, _ ->
        architectureComponentsOwner.setLifecycleState(lifecycle.currentState)
    }
    private val fallbackBackHandler =
        object :
            NavigationEventHandler<NavigationEventInfo>(
                initialInfo = NavigationEventInfo.None,
                isBackEnabled = true,
                isForwardEnabled = false,
            ) {
            override fun onBackCompleted() {
                val consumed = onBackPressedDispatcher.onBackPressed()
                if (runningOnBackPress) {
                    onBackPressHandled = consumed
                }
                kLog.d("ComposeOHOS NavigationEvent fallback controller=$id consumed=$consumed")
            }
        }
    private var navigationEventInputAttached = false
    private var runningOnBackPress = false
    private var onBackPressHandled = true

    // Whether the page is active. Recomposition is triggered only when active.
    @Volatile private var active = true
    private var invalid = false
    private var syncInvalid = false
    private var syncRefreshId = 0
    private val syncRefreshList = ArrayList<Int>()
    private val densityManager by lazy { DensityManager(this) }

    /**
     * True only when onPageShow has been called and onPageHide has NOT been called. Controlled
     * exclusively by onPageShow/onPageHide.
     */
    private var isPageVisible = false
    /**
     * True when the XComponent surface is active (onSurfaceShow fired and onSurfaceHide not yet
     * fired).
     */
    private var isSurfaceShown = false
    /**
     * Combined: the lifecycle should be foreground-eligible only if BOTH page is visible AND
     * surface is ready.
     */
    private val isPageShown
        get() = isPageVisible && isSurfaceShown

    /**
     * When this controller entered background (ns); 0 when foreground. Used for S006 anomaly
     * detection.
     */
    internal var backgroundEnterTimeNs = 0L
    override var semanticsOwner: SemanticsOwner? = null

    private var backgroundHeartbeatJob: Job? = null
    private var lastWindowStageEvent: WindowStageEvent? = null
    private var onWindowStageEventDisposable: (() -> Unit)? = null
    internal val windowStageManager by lazy { WindowStageManager(this) }

    override fun onWindowStageEvent(block: () -> Unit): () -> Unit {
        return windowStageManager.onWindowStageEvent { block() }
    }

    // Set frameController to null to disable dynamic frame rate, as current implementations will
    // cause performance cracking
    private var frameController: FrameController? = FrameController { render }

    private var cleanupJob: Job? = null

    /**
     * 通常来自 ArkTS `Compose_${n}` 或
     * [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.id]。 自动 id 首值契约见
     * [androidx.compose.ui.arkui.OhosComposeControllerIdContracts]；勿随意改名以免与
     * [androidx.compose.ui.arkui.frame.FrameController]、多表面无障碍首焦启发式失配。
     */
    override var id: String = ""
        set(value) {
            if (field != value) {
                field = value
                kLog.i("ArkUIViewController set id: $value, creating new FrameController")
                // If frameController already exists, dispose the old one first
                frameController?.dispose()
                frameController = FrameController(value) { render }
            }
        }

    internal var env: napi_env? = null
    internal var internalContext: ContextImpl? = null
    internal var internalUiContext: UIContextImpl? = null
    internal var render: COpaquePointer? = null
    internal var backRootView: ArkUIRootView? = null
    internal var foreRootView: ArkUIRootView? = null
    internal var touchableRootView: ArkUIRootView? = null
    internal var nestedScrollInteropRef: napi_ref? = null

    internal val requiredEnv: napi_env
        get() = env ?: throw IllegalStateException("napi env is not initialized.")

    internal val requiredBackRootView: ArkUIRootView
        get() = backRootView ?: throw IllegalStateException("back root view is not initialized.")

    internal val requiredForeRootView: ArkUIRootView
        get() = foreRootView ?: throw IllegalStateException("fore root view is not initialized.")

    internal val requiredTouchableRootView: ArkUIRootView
        get() =
            touchableRootView
                ?: throw IllegalStateException("touchable root view is not initialized.")

    override val context: Context
        get() = internalContext ?: throw IllegalStateException("context is not initialized.")

    override val uiContext: UIContext
        get() = internalUiContext ?: throw IllegalStateException("ui context is not initialized.")

    override val viewModelStore: ViewModelStore
        get() = stableViewModelStore

    override var drawingTime: Long = 0

    override val layoutDirection: LayoutDirection = LayoutDirection.Ltr

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val onBackPressedDispatcher: OnBackPressedDispatcher by lazy {
        PlatformOnBackPressedDispatcher(this)
    }

    override val messenger: MessengerImpl =
        MessengerImpl().apply {
            onReceive("compose.ui:Density.onConfigurationUpdate") {
                onConfigurationUpdate()
                ""
            }
            onReceive("compose.ui:Accessibility.setEnabled") { message ->
                val payload = parseAccessibilitySetEnabledMessage(message)
                kLog.d(
                    "ComposeA11y:",
                    "Messenger Accessibility.setEnabled",
                    payload.enabled,
                    "extensionCount=",
                    payload.extensionCount,
                    "source=",
                    payload.source,
                    "screenReader=",
                    payload.screenReaderEnabled,
                    "animationReduce=",
                    payload.animationReduceEnabled,
                )
                if (payload.enabled) {
                    SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility
                        .setAccessibilityEnabledGlobally(
                            enabled = true,
                            screenReaderEnabled = payload.screenReaderEnabled,
                            animationReduceEnabled = payload.animationReduceEnabled,
                            touchMode = payload.touchMode,
                            seniorModeEnabled = payload.seniorModeEnabled,
                        )
                } else {
                    if (payload.source == "disappearClosed") {
                        // Prevent mis-disabling other active instances when a specific one is
                        // destroyed.
                        semanticsOwner?.let { owner ->
                            SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility
                                .findMediatorByInstanceId(this@BasicArkUIViewController.id, owner)
                                ?.setAccessibilityEnabled(
                                    enabled = false,
                                    screenReaderEnabled = payload.screenReaderEnabled,
                                    animationReduceEnabled = payload.animationReduceEnabled,
                                    touchMode = payload.touchMode,
                                    seniorModeEnabled = payload.seniorModeEnabled,
                                )
                        }
                    } else {
                        // True global disable (e.g. settings turn off)
                        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility
                            .setAccessibilityEnabledGlobally(
                                enabled = false,
                                screenReaderEnabled = payload.screenReaderEnabled,
                                animationReduceEnabled = payload.animationReduceEnabled,
                                touchMode = payload.touchMode,
                                seniorModeEnabled = payload.seniorModeEnabled,
                            )
                    }
                }
                ""
            }
            onReceive("onAccessibilityBoundaryExit") {
                // Only clear focus for the mediator belonging to this specific controller instance.
                semanticsOwner?.let {
                    SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility
                        .onAccessibilityBoundaryExit(it)
                }
                ""
            }

            onReceive("compose.ui:WindowOffset.update") { message ->
                // Format: "x,y"
                val parts = message.split(",")
                if (parts.size == 2) {
                    val x = parts[0].toIntOrNull() ?: 0
                    val y = parts[1].toIntOrNull() ?: 0
                    // Update only the mediator for this specific controller instance.
                    // Critical for Multi-Instance scenarios to avoid coordinate interference
                    // between XComponents.
                    semanticsOwner?.let {
                        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.updateWindowOffset(
                            it,
                            androidx.compose.ui.unit.IntOffset(x, y),
                        )
                    }
                }
                ""
            }

            onReceive("compose.ui:CoordinateOffsets.update") { message ->
                // Format: "windowX,windowY,screenX,screenY" in physical pixels.
                val parts = message.split(",")
                val values = parts.mapNotNull { it.toFloatOrNull() }
                if (parts.size == 4 && values.size == 4) {
                    val positionInWindow = Offset(values[0], values[1])
                    val positionOnScreen = Offset(values[2], values[3])
                    onCoordinateOffsetsChanged(positionInWindow, positionOnScreen)
                    semanticsOwner?.let {
                        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.updateWindowOffset(
                            it,
                            IntOffset(positionInWindow.x.toInt(), positionInWindow.y.toInt()),
                        )
                    }
                } else {
                    kLog.w("CoordinateOffsets invalid controller=$id payload=$message")
                }
                ""
            }

            onReceive("compose.ui:CoordinateOffsets.clear") {
                onCoordinateOffsetsCleared()
                ""
            }

            onReceive("compose.ui:Accessibility.nativeFocusShift") { message ->
                val active = message == "true"
                kLog.i("ComposeA11y:", "Messenger nativeFocusShift", active, "id=$id")
                semanticsOwner?.let {
                    SemanticsOwnerListenerImpl.findMediatorByInstanceId(id, it)
                        ?.setNativeFocusActive(active)
                }
                ""
            }
            onReceive("compose.ui:LowMemory.notify") { message ->
                val parts = message.split(',')
                val raw = parts[0].trim().toIntOrNull() ?: 0
                val fg = if (parts.size >= 2) parts[1].trim() == "1" else true
                if (parts[0].trim().toIntOrNull() == null) {
                    kLog.w(
                        "LowMemory:",
                        "Invalid raw level payload, fallback raw=0 message=$message",
                    )
                }
                if (parts.size < 2) {
                    kLog.w(
                        "LowMemory:",
                        "Foreground flag missing, fallback foreground=true message=$message",
                    )
                }
                kLog.i(
                    "LowMemory:",
                    "Messenger compose.ui:LowMemory.notify received id=$id message=$message parsedRaw=$raw parsedForeground=$fg",
                )
                LowMemoryMonitor.notifyLowMemoryFromHost(raw, fg)
                ""
            }
            onReceive("compose.ui:PhysicalKeyboard.changed") { message ->
                PhysicalKeyboardState.setConnected(message == "1")
                ""
            }
            onReceive("compose.ui:InputDevice.changed") {
                PhysicalKeyboardState.onInputDeviceChanged()
                ""
            }
        }

    override val extras: ExtraStorage by lazy { DefaultExtraStorage() }

    override val density: Float
        get() = densityManager.getDensity()

    override val fontScale: Float
        get() = densityManager.getFontScale()

    override val fontWeightScale: Float
        get() =
            densityManager.getFontWeightScale().also {
                androidx.compose.ui.text.font.OHOSResolveInterceptor.fontWeightScale = it
            }

    override val boldTextEnabled: Boolean
        get() =
            densityManager.getBoldTextEnabled().also {
                androidx.compose.ui.text.font.OHOSResolveInterceptor.boldTextEnabled = it
            }

    override val colorMode: Int
        get() = densityManager.getColorMode()

    internal fun invalidateColorModeCache() {
        densityManager.invalidateColorModeCache()
    }

    override fun invalidate() {
        invalid = true
        frameController?.requireFrameCallback("invalidate")
    }

    override fun requestSyncRefresh(): Int {
        val id = ++syncRefreshId
        invalid = true
        syncInvalid = true
        syncRefreshList.add(id)
        frameController?.requireFrameCallback("requestSyncRefresh")
        kLog.d("requestSyncRefresh id:" + id + " requestCount:" + syncRefreshList.size)
        return id
    }

    override fun cancelSyncRefresh(refreshId: Int) {
        syncRefreshList.remove(refreshId)
        if (syncRefreshList.isEmpty()) {
            syncInvalid = false
        }
        kLog.d("cancelSyncRefresh id:" + refreshId + " requestCount:" + syncRefreshList.size)
    }

    /**
     * Skia: page/surface visibility → [FrameController] native registration. Invoked only from
     * [androidx.compose.ui.platform.SkiaRendererFrameDispatcher] via lifecycle notify.
     */
    internal fun applyNativeFramePumpPageActive(active: Boolean) {
        if (!active) {
            frameController?.setNativeVsyncSuspended(true)
            frameController?.releaseFrameCallback()
        } else {
            frameController?.setNativeVsyncSuspended(false)
        }
    }

    override fun onConfigurationUpdate() {
        densityManager.resetCache()
        OhosTextPlatformProviderRegistry.getTextPlatformProvider()?.invalidatePlatformCaches()
    }

    @MainThread
    override fun acquireLifecycleLimit(maxState: Lifecycle.State): LifecycleLimitHandle {
        val token = acquireLifecycleLimitToken(maxState)
        check(token != InvalidLifecycleLimitToken) {
            "Cannot acquire a lifecycle limit after ArkUIViewController is destroyed"
        }
        return LifecycleLimitHandleImpl { releaseLifecycleLimitToken(token) }
    }

    @MainThread
    override fun acquireLifecycleLimitToken(maxState: Lifecycle.State): Long {
        require(maxState == Lifecycle.State.CREATED || maxState == Lifecycle.State.STARTED) {
            "Temporary lifecycle limit must be CREATED or STARTED, but was $maxState"
        }
        if (lifecycleDestroyed) return InvalidLifecycleLimitToken

        val token = ++nextLifecycleLimitToken
        lifecycleLimits[token] = maxState
        updateEffectiveLifecycleState()
        return token
    }

    @MainThread
    override fun releaseLifecycleLimitToken(token: Long) {
        lifecycleLimits.remove(token) ?: return
        updateEffectiveLifecycleState()
    }

    @CallSuper
    @MainThread
    override fun aboutToAppear() {
        lifecycle.addObserver(architectureLifecycleObserver)
        architectureComponentsOwner.navigationEventDispatcher.addHandler(fallbackBackHandler)
        hostLifecycleState = Lifecycle.State.CREATED
        updateEffectiveLifecycleState()
        onWindowStageEventDisposable =
            windowStageManager.onWindowStageEvent {
                lastWindowStageEvent = it
                notifyLifecycleEvent()
            }
        ChoreographerManager.setOnNewCallbackListener {
            if (!active) {
                if (!shouldRunBackgroundHeartbeat()) return@setOnNewCallbackListener
                val pulseWork = hasBackgroundPulseWork()
                // Avoid noisy repeated starts; only try when not running and there is actual pulse
                // work.
                if (backgroundHeartbeatJob?.isActive != true && pulseWork) {
                    startBackgroundHeartbeatIfNeed()
                }
            }
        }
    }

    @CallSuper
    @MainThread
    override fun aboutToDisappear() {
        detachNavigationEventInput()
        fallbackBackHandler.remove()
        onWindowStageEventDisposable?.invoke()
        onWindowStageEventDisposable = null
        // Clear the global activeManager reference when this controller is destroyed,
        // but only if it still points to our own instance (guard against multi-page scenarios
        // where a newer controller may have already replaced it).
        WindowStageManager.clearActiveManager(windowStageManager)
        lifecycleDestroyed = true
        hostLifecycleState = Lifecycle.State.DESTROYED
        lifecycleLimits.clear()
        updateEffectiveLifecycleState()
        lifecycle.removeObserver(architectureLifecycleObserver)
    }

    @CallSuper
    @MainThread
    override fun onPageShow() {
        setId(this.id, this)
        backgroundHeartbeatJob?.cancel()
        cleanupJob?.cancel()
        hideCleanupDone = false
        active = true
        backgroundEnterTimeNs = 0L
        kLog.d("VsyncOnDemand[id=$id] reason=app_to_foreground")
        kLog.i("ArkUIViewController($id) onPageShow active=$active")
        // Page show can arrive before XComponent surface show/changed. Only clear the released flag
        // when the surface is already known ready; otherwise a touch-triggered invalidate may draw
        // too early and hit BAD_NATIVE_WINDOW.
        isPageVisible = true
        isSurfaceShown = true
        // Resubscribe to window stage events when coming back to foreground
        if (onWindowStageEventDisposable == null) {
            onWindowStageEventDisposable =
                windowStageManager.onWindowStageEvent {
                    lastWindowStageEvent = it
                    notifyLifecycleEvent()
                }
        }
        notifyLifecycleEvent()
        frameController?.requireFrameCallback("page_show")
        messenger.send(COMPOSE_UI_ACCESSIBILITY_REQUEST_SYNC, "")
        // Force an invalidation when returning to foreground to ensure the rendering loop resumes
        // even if it was interrupted by background exceptions.
        invalidate()
    }

    @CallSuper
    @MainThread
    override fun onPageHide() {
        detachNavigationEventInput()
        isPageVisible = false
        isSurfaceShown = false
        lastWindowStageEvent = null
        // Unsubscribe during background to avoid stale window stage callbacks bouncing the
        // lifecycle.
        onWindowStageEventDisposable?.invoke()
        onWindowStageEventDisposable = null
        notifyLifecycleEvent()
        active = false
        backgroundEnterTimeNs = org.jetbrains.skiko.currentNanoTime()
        kLog.d("VsyncOnDemand[id=$id] reason=app_to_background")
        kLog.i("ArkUIViewController($id) onPageHide active=$active")
        // We are leaving foreground rendering; release callback once to avoid
        // repeated release/re-register churn while running background heartbeat.
        frameController?.releaseFrameCallback()
        onHideCleanupOnce()
        // No need to launch via main dispatcher
        startBackgroundHeartbeatIfNeed()
    }

    private val heartbeatScope =
        CoroutineScope(kotlinx.coroutines.Dispatchers.Default + SupervisorJob())

    /** Unconditional pulses for the first N background frames to avoid race misses. */
    private var kickstartRemain = 0
    /** Consecutive idle ticks; stop heartbeat after threshold is reached. */
    private var idleTicks = 0
    private var backgroundPulseDemandStreak = 0
    private var lastBackgroundIdlePulseTs = 0L

    private fun startBackgroundHeartbeatIfNeed() {
        if (active) return
        if (backgroundHeartbeatJob?.isActive == true) return
        if (!shouldRunBackgroundHeartbeat()) return

        val dispatcher =
            MainDispatcherFactory.getDispatcher() as? androidx.compose.ui.platform.OhosUiDispatcher
        fun hasWork() = hasBackgroundPulseWork()

        kLog.d(
            "VsyncOnDemand[id=$id] reason=background_heartbeat_start " +
                "pendingCallbacks=${ChoreographerManager.hasPendingCallbacks()} " +
                "dispatcherPending=${dispatcher?.hasPendingTasks() == true} " +
                "backgroundPulseWork=${hasBackgroundPulseWork()}"
        )
        val initialPulseWork = hasBackgroundPulseWork()
        kickstartRemain = if (initialPulseWork) BackgroundKickstartFrames else 0
        idleTicks = 0
        backgroundPulseDemandStreak = 0
        backgroundHeartbeatJob =
            heartbeatScope.launch {
                // Delay about 100ms after background transition to let tasks register.
                delay(100L)
                if (active) return@launch
                while (!active) {
                    val inKickstart = kickstartRemain > 0
                    val pulseWork = hasWork()
                    backgroundPulseDemandStreak =
                        if (pulseWork) backgroundPulseDemandStreak + 1 else 0
                    val requiredStreak =
                        if (inKickstart) {
                            BackgroundDemandStreakThreshold
                        } else {
                            BackgroundDemandStreakThresholdAfterKickstart
                        }
                    val hasWork = inKickstart || backgroundPulseDemandStreak >= requiredStreak
                    if (hasWork) {
                        if (inKickstart) kickstartRemain--
                        if (hasWork) idleTicks = 0
                        BasicArkUIViewController.tryLogBackgroundVsyncAnomalyStackIfNeeded(
                            this@BasicArkUIViewController
                        )
                        delay(16L)
                        if (!active) {
                            // ChoreographerManager.onVsync must run on main thread (see
                            // ChoreographerManager.kt).
                            // Post to main to avoid driving fusion renderer/Compose/StableRef from
                            // background thread (SIGSEGV).
                            val ts = currentNanoTime()
                            CoroutineScope(MainDispatcherFactory.getDispatcher() + SupervisorJob())
                                .launch { onComposeVsync(ts) }
                            yield()
                        }
                    } else {
                        var waited = 0
                        var wokeDueToWork = false
                        while (waited < 100 && !active) {
                            delay(10L)
                            waited += 10
                            val idlePulseWork = hasWork()
                            backgroundPulseDemandStreak =
                                if (idlePulseWork) backgroundPulseDemandStreak + 1 else 0
                            val idleRequiredStreak =
                                if (kickstartRemain > 0) {
                                    BackgroundDemandStreakThreshold
                                } else {
                                    BackgroundDemandStreakThresholdAfterKickstart
                                }
                            if (backgroundPulseDemandStreak >= idleRequiredStreak) {
                                idleTicks = 0
                                wokeDueToWork = true
                                break
                            }
                        }
                        if (!wokeDueToWork) {
                            val now = currentNanoTime()
                            val dispatcherHasPending = dispatcher?.hasPendingTasks() == true
                            // Avoid self-excited callback noise: only pulse idle effects when
                            // dispatcher actually has work,
                            // and do not pulse too frequently.
                            if (
                                !active &&
                                    dispatcherHasPending &&
                                    now - lastBackgroundIdlePulseTs >=
                                        BackgroundIdlePulseIntervalNanos
                            ) {
                                onBackgroundIdlePulse()
                                lastBackgroundIdlePulseTs = now
                            }
                            idleTicks++
                            if (idleTicks >= IdleTicksToStop) {
                                kLog.d(
                                    "VsyncOnDemand[id=$id] reason=background_heartbeat_stopped idleTicks=$idleTicks"
                                )
                                break
                            }
                        }
                    }
                }
            }
    }

    override fun onBackPress(): Boolean {
        if (!isPageVisible || lifecycle.currentState != Lifecycle.State.RESUMED) {
            kLog.d(
                "ComposeOHOS NavigationEvent ignored controller=$id " +
                    "reason=not_resumed state=${lifecycle.currentState}"
            )
            return false
        }
        return dispatchSystemBack(
            consumeImeBack = {
                consumeSystemBackBeforeDispatch().also { consumed ->
                    if (consumed) {
                        kLog.d(
                            "ComposeOHOS NavigationEvent consumed controller=$id " +
                                "reason=software_keyboard_visible"
                        )
                    }
                }
            },
            navigationEventInputAttached = navigationEventInputAttached,
            dispatchNavigationEvent = {
                runningOnBackPress = true
                onBackPressHandled = true
                try {
                    navigationEventInput.backCompleted()
                } finally {
                    runningOnBackPress = false
                }
                kLog.d(
                    "ComposeOHOS NavigationEvent completed controller=$id " +
                        "consumed=$onBackPressHandled"
                )
                onBackPressHandled
            },
            dispatchLegacyBack = {
                onBackPressedDispatcher.onBackPressed().also { consumed ->
                    kLog.d(
                        "ComposeOHOS NavigationEvent legacy-only controller=$id " +
                            "consumed=$consumed"
                    )
                }
            },
        )
    }

    /** Gives the active surface first chance to consume a system Back before Compose navigation. */
    protected open fun consumeSystemBackBeforeDispatch(): Boolean = false

    private fun attachNavigationEventInput() {
        if (navigationEventInputAttached) return
        architectureComponentsOwner.navigationEventDispatcher.addInput(navigationEventInput)
        navigationEventInputAttached = true
        kLog.d("ComposeOHOS NavigationEvent input attached controller=$id")
    }

    private fun detachNavigationEventInput() {
        if (!navigationEventInputAttached) return
        architectureComponentsOwner.navigationEventDispatcher.removeInput(navigationEventInput)
        navigationEventInputAttached = false
        kLog.d("ComposeOHOS NavigationEvent input detached controller=$id")
    }

    /**
     * Hit-tests semantics at [x],[y] in **Compose root / boundsInRoot** space (physical px), i.e.
     * same coordinates as [androidx.compose.ui.semantics.SemanticsNode.boundsInRoot]. Callers must
     * not pass window-space points; subtract the surface origin if needed (see Ohos hover path).
     *
     * If the only resolved target is the composition [rootSemanticsNode] (typical for padding /
     * empty chrome under a merge root), returns **-1** so exploration does not anchor on the
     * whole-tree root or bounce to the native shell as a false positive “rootview”.
     */
    override fun findNodeIdAt(x: Float, y: Float): Int {
        kLog.i("ComposeA11y findNodeIdAt starting at x=$x, y=$y")
        val owner =
            semanticsOwner
                ?: run {
                    kLog.w("ComposeA11y findNodeIdAt: semanticsOwner is null")
                    return -1
                }
        val root =
            try {
                owner.rootSemanticsNode
            } catch (e: Throwable) {
                kLog.e("ComposeA11y findNodeIdAt: failed to get rootSemanticsNode: ${e.message}")
                return -1
            }
        val rootId = root.id
        val resolved = findHitSemanticsNode(root, x, y, 0)?.id ?: -1
        val hit =
            if (resolved == rootId) {
                kLog.i(
                    "ComposeA11y findNodeIdAt: root-only hit suppressed id=$rootId (empty padding / chrome)"
                )
                -1
            } else {
                resolved
            }
        kLog.i("ComposeA11y findNodeIdAt result: $hit")
        return hit
    }

    private fun findHitSemanticsNode(
        node: androidx.compose.ui.semantics.SemanticsNode,
        x: Float,
        y: Float,
        depth: Int,
    ): androidx.compose.ui.semantics.SemanticsNode? {
        // 1. Depth guard
        if (depth > 50) {
            kLog.w("ComposeA11y findHitSemanticsNode: max depth reached at node ${node.id}")
            return null
        }

        // 2. Attached/Placed guards. Accessing layoutNode properties can crash if detached.
        try {
            if (!node.layoutNode.isPlaced || !node.layoutNode.isAttached) return null
        } catch (e: Throwable) {
            return null
        }

        // 3. Bounds check
        val bounds =
            try {
                node.boundsInRoot
            } catch (e: Throwable) {
                null
            } ?: return null
        if (!bounds.contains(androidx.compose.ui.geometry.Offset(x, y))) {
            return null
        }

        val nodeName =
            try {
                node.config
                    .getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Role) {
                        null
                    }
                    ?.toString() ?: "Node"
            } catch (e: Throwable) {
                "Node"
            }

        kLog.i(
            "ComposeA11y findHitSemanticsNode testing child ${node.id} ($nodeName) bounds=$bounds"
        )

        // 4. Safe iteration over children.
        // Copying children to a local list prevents ConcurrentModificationException/SIGSEGV
        // if the tree is being mutated on the main thread.
        val children =
            try {
                node.children.toList()
            } catch (e: Throwable) {
                emptyList()
            }
        for (i in children.indices.reversed()) {
            val hit = findHitSemanticsNode(children[i], x, y, depth + 1)
            if (hit != null) return hit
        }

        // 5. Fallback to this node if it handles semantics for children or is interactive
        val isValid =
            try {
                node.config.isMergingSemanticsOfDescendants || node.isFocusableForAccessibility
            } catch (e: Throwable) {
                false
            }

        return if (isValid) node else null
    }

    override fun isEglReady(): Boolean =
        if (render == null) false else androidx_compose_ui_arkui_utils_xcomponent_isEglReady(render)

    @CallSuper
    @MainThread
    override fun onFrame(timestamp: Long, targetTimestamp: Long) {
        if (active) {
            val pendingCallbacks = ChoreographerManager.hasPendingCallbacks()
            val pendingBackgroundPulseWork = hasBackgroundPulseWork()
            kLog.d(
                "VsyncOnDemand[id=$id] reason=on_frame action=release " +
                    "invalid=$invalid pendingCallbacks=$pendingCallbacks " +
                    "hasBackgroundPulseWork=$pendingBackgroundPulseWork"
            )
            if (!invalid && !pendingCallbacks && !pendingBackgroundPulseWork) {
                frameController?.releaseFrameCallback()
            }
        }
        // Even if in background (active = false), if ChoreographerManager has callbacks (e.g.
        // background tasks),
        // onComposeVsync must be executed here to drive the next frame.
        onComposeVsync(timestamp)

        if (active) {
            if (syncInvalid) {
                onFrameInner(timestamp, targetTimestamp)
            } else {
                coroutineScope.launch { onFrameInner(timestamp, targetTimestamp) }
            }
        } else {
            // If we are in background and a frame arrives, it might have registered new callbacks.
            // Launch the check directly.
            startBackgroundHeartbeatIfNeed()
        }
    }

    private fun onComposeVsync(timestamp: Long) {
        OhosTrace.traceSync("ui", "vsync", "compose_vsync") {
            ChoreographerManager.onVsync(timestamp)
        }
        if (!active) {
            onBackgroundVsyncPulse(timestamp)
        }
    }

    /**
     * Background-only frame pulse hook. Subclasses can feed additional frame clocks (e.g.
     * ComposeScene BroadcastFrameClock).
     */
    protected open fun onBackgroundVsyncPulse(timestamp: Long) = Unit

    /** Additional background pulse demand from subclass-specific frame clocks. */
    protected open fun hasBackgroundPulseWork(): Boolean = false

    /** Background idle hook (default no-op). Called about every 100ms when no frame demand. */
    protected open fun onBackgroundIdlePulse() = Unit

    private fun onFrameInner(timestamp: Long, targetTimestamp: Long) {
        val frameStartNs = currentNanoTime()
        if (!invalid) {
            return
        }
        val dispatchNs =
            when {
                timestamp <= 0L -> -1L
                else -> {
                    val d = frameStartNs - timestamp
                    if (d in 0L until FRAME_PIPE_DISPATCH_MAX_NS) d else -1L
                }
            }
        val beforePrepareNs = currentNanoTime()
        if (!prepareDraw()) {
            return
        }
        val afterPrepareNs = currentNanoTime()
        invalid = false
        drawingTime = timestamp
        OhosTrace.traceSync("ui", "frame", "compose_record") {
            onDraw(null, timestamp, targetTimestamp)
        }
        val afterOnDrawNs = currentNanoTime()
        OhosTrace.traceSync("ui", "frame", "egl_finish_draw") { onFrameDrawFinished() }
        val afterFinishNs = currentNanoTime()
        FramePipelineMetrics.recordEglFrame(
            controllerId = id,
            dispatchNs = dispatchNs,
            eglPrepareNs = afterPrepareNs - beforePrepareNs,
            composeRecordNs = afterOnDrawNs - afterPrepareNs,
            surfaceFlushNs = afterFinishNs - afterOnDrawNs,
        )
    }

    override fun onSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {
        super.onSurfaceCreated(component, width, height)
    }

    override fun onSurfaceChanged(width: Int, height: Int) {
        super.onSurfaceChanged(width, height)
    }

    override fun onSurfaceShow() {
        cleanupJob?.cancel()
        active = true
        hideCleanupDone = false
        kLog.d("VsyncOnDemand[id=$id] reason=surface_show")
        kLog.d("ArkUIViewController($id) onSurfaceShow active=$active, render=$render")

        // Update surface visibility flag.
        // Do NOT override isPageVisible here — that is controlled exclusively by
        // onPageShow/onPageHide.
        // In Tab/Swiper scenarios where onPageShow may not fire, isPageVisible is already true;
        // in a background scenario onPageHide already set isPageVisible=false so lifecycle stays
        // stopped.
        isSurfaceShown = true
        notifyLifecycleEvent()

        frameController?.requireFrameCallback("surface_show")
        // Trigger accessibility sync when surface becomes visible
        messenger.send(COMPOSE_UI_ACCESSIBILITY_REQUEST_SYNC, "")
        invalidate()
    }

    override fun onSurfaceHide() {
        // Update surface visibility flag only; do not touch isPageVisible.
        isSurfaceShown = false
        lastWindowStageEvent = null
        notifyLifecycleEvent()

        active = false
        kLog.d("VsyncOnDemand[id=$id] reason=surface_hide")
        kLog.d("ArkUIViewController($id) onSurfaceHide active=$active, render=$render")
        onHideCleanupOnce()
    }

    private var hideCleanupDone = false

    protected fun onHideCleanupOnce() {
        kLog.i(
            "ArkUIViewController($id) onHideCleanupOnce entered, hideCleanupDone=$hideCleanupDone"
        )
        if (hideCleanupDone) {
            return
        }
        kLog.d("ArkUIViewController($id) onHideCleanupOnce, starting 2s delay cleanup job")
        cleanupJob?.cancel()
        cleanupJob =
            coroutineScope.launch {
                delay(2000L)
                if (!active) {
                    kLog.d("ArkUIViewController($id) cleanup job triggered after 2s delay")
                    hideCleanupDone = true
                    onHideCleanup()
                } else {
                    kLog.d(
                        "ArkUIViewController($id) cleanup job cancelled because page is active again (active=$active)"
                    )
                }
            }
    }

    open fun onHideCleanup() {
        kLog.d("ArkUIViewController($id) onHideCleanupReleaseEGL")
        render?.let { androidx_compose_ui_arkui_utils_xcomponent_releaseEGL(it) }
    }

    override fun onSurfaceDestroyed() {
        super.onSurfaceDestroyed()
        disposeAnything()
    }

    override fun requireFrameCallback() {
        frameController?.requireFrameCallback("external")
    }

    override fun isActive(): Boolean = active

    private fun disposeAnything() {
        nestedScrollInteropRef?.let { JsEnv.deleteReference(it) }
        nestedScrollInteropRef = null
        // Release any nested-scroll resources before tearing down the rest of the controller.
        // Under fusion + parent-scroll-bridge usage, this releases the retained napi_ref to
        // the ArkTS-side Scroller. No-op when the bridge was never created (skia mode or
        // non-nested-scroll fusion).
        extras[ParentScrollBridgeDisposerKey]?.invoke()
        ChoreographerManager.setOnNewCallbackListener(null)
        stableViewModelStore.clear()
        cleanupJob?.cancel()
        cleanupJob = null
        backgroundHeartbeatJob?.cancel()
        backgroundHeartbeatJob = null
        heartbeatScope.cancel()
        if (id.isNotEmpty()) {
            androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle(id)
        }
        internalContext = null
        internalUiContext = null
        backRootView?.dispose()
        backRootView = null
        foreRootView?.dispose()
        foreRootView = null
        touchableRootView?.dispose()
        touchableRootView = null
        render?.let { OhosNativeDvsync.releaseForRender(it) }
        frameController?.dispose()
        frameController = null
        render = null
        env = null
        remove(this.id)
    }

    private fun prepareDraw(): Boolean =
        if (render == null) false
        else androidx_compose_ui_arkui_utils_xcomponent_prepareDraw(render)

    private fun finishDraw(): Boolean =
        if (render == null) false else androidx_compose_ui_arkui_utils_xcomponent_finishDraw(render)

    private fun notifyLifecycleEvent() {
        val windowStageEvent = lastWindowStageEvent
        hostLifecycleState =
            when {
                !isPageShown -> Lifecycle.State.CREATED
                windowStageEvent == null -> Lifecycle.State.RESUMED
                windowStageEvent == WindowStageEvent.SHOWN ||
                    windowStageEvent == WindowStageEvent.RESUMED ||
                    windowStageEvent == WindowStageEvent.ACTIVE -> Lifecycle.State.RESUMED
                windowStageEvent == WindowStageEvent.INACTIVE ||
                    windowStageEvent == WindowStageEvent.PAUSED -> Lifecycle.State.STARTED
                else -> Lifecycle.State.CREATED
            }
        updateEffectiveLifecycleState()
    }

    private fun updateEffectiveLifecycleState() {
        val limitState = lifecycleLimits.values.minOrNull() ?: Lifecycle.State.RESUMED
        val effectiveState =
            if (lifecycleDestroyed) {
                Lifecycle.State.DESTROYED
            } else {
                minOf(hostLifecycleState, limitState)
            }
        if (lifecycle.currentState != effectiveState) {
            lifecycleRegistry.currentState = effectiveState
        }
        updateNavigationEventInput(effectiveState)
    }

    private fun updateNavigationEventInput(effectiveState: Lifecycle.State) {
        if (isPageVisible && effectiveState == Lifecycle.State.RESUMED) {
            attachNavigationEventInput()
        } else {
            detachNavigationEventInput()
        }
    }
}

private const val InvalidLifecycleLimitToken = 0L

private class LifecycleLimitHandleImpl(private var disposeAction: (() -> Unit)?) :
    LifecycleLimitHandle {
    override fun dispose() {
        val action = disposeAction ?: return
        disposeAction = null
        action()
    }
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setId")
fun _ArkUIViewController_setId(controllerRef: COpaquePointer, id: String) {
    controllerRef.getController()?.id = id
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_getId")
fun _ArkUIViewController_getId(controllerRef: COpaquePointer): String? =
    controllerRef.getController()?.id

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setEnv")
fun _ArkUIViewController_setEnv(controllerRef: COpaquePointer, env: napi_env) {
    JsEnv.init(env)
    controllerRef.getController()?.env = env
    OhosNapiTextPlatformProvider.markEnvironmentSnapshotDirty()

    try {
        val provider = OhosNapiTextPlatformProvider()
        OhosTextPlatformProviderRegistry.registerTextPlatformProvider(provider)
        provider.refreshEnvironmentSnapshot()
    } catch (e: Exception) {
        // fallback in NativePlatformLocale and NativeStringDelegate
    }
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setRendererBackendId")
fun _ArkUIViewController_setRendererBackendId(controllerRef: COpaquePointer, backendId: Int) {
    // Global per-process value; controllerRef kept for export API symmetry.
    BasicArkUIViewController.setRendererBackendIdFromNative(backendId)
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_getRendererTypeId")
fun _ArkUIViewController_getRendererTypeId(): Int =
    BasicArkUIViewController.getRendererBackendIdForNative()

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setContext")
fun _ArkUIViewController_setContext(controllerRef: COpaquePointer, context: napi_value) {
    controllerRef.getController()?.internalContext = ContextImpl(context)
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setUIContext")
fun _ArkUIViewController_setUIContext(controllerRef: COpaquePointer, uiContext: napi_value) {
    controllerRef.getController()?.internalUiContext = UIContextImpl(uiContext)
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setMessenger")
fun _ArkUIViewController_setMessenger(controllerRef: COpaquePointer, messenger: napi_value) {
    val controller = controllerRef.getController()
    kLog.d("FONT _ArkUIViewController_setMessenger called for controller ${controller?.id}")
    controller?.messenger?.bind(RemoteMessengerImpl(messenger))
    controller?.let { AppIconProvider.updateMessenger(it.messenger) }
    controller?.onConfigurationUpdate()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setLocaleAndStringProvider")
fun _ArkUIViewController_setLocaleAndStringProvider(
    controllerRef: COpaquePointer,
    provider: napi_value,
) {
    JsEnv.registerLocaleAndStringProvider(provider)
    (OhosTextPlatformProviderRegistry.getTextPlatformProvider() as? OhosNapiTextPlatformProvider)
        ?.refreshEnvironmentSnapshot()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_sendMessage")
fun _ArkUIViewController_sendMessage(
    controllerRef: COpaquePointer,
    type: String,
    message: String,
): String? = controllerRef.getController()?.messenger?.handle(type, message)

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setXComponentRender")
fun _ArkUIViewController_setXComponentRender(
    controllerRef: COpaquePointer,
    render: COpaquePointer,
) {
    controllerRef.getController()?.render = render
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_getXComponentRender")
fun _ArkUIViewController_getXComponentRender(controllerRef: COpaquePointer): COpaquePointer? =
    controllerRef.getController()?.render

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setRootView")
fun _ArkUIViewController_setRootView(
    controllerRef: COpaquePointer,
    backRootView: napi_value,
    foreRootView: napi_value,
    touchableRootView: napi_value,
) {
    controllerRef.getController()?.backRootView = ArkUIRootView(backRootView)
    controllerRef.getController()?.foreRootView = ArkUIRootView(foreRootView)
    controllerRef.getController()?.touchableRootView = ArkUIRootView(touchableRootView)
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_aboutToAppear")
fun _ArkUIViewController_aboutToAppear(controllerRef: COpaquePointer) {
    controllerRef.getController()?.aboutToAppear()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_aboutToDisappear")
fun _ArkUIViewController_aboutToDisappear(controllerRef: COpaquePointer) {
    controllerRef.getController()?.aboutToDisappear()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onPageShow")
fun _ArkUIViewController_onPageShow(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onPageShow()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onPageHide")
fun _ArkUIViewController_onPageHide(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onPageHide()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_acquireLifecycleLimit")
fun _ArkUIViewController_acquireLifecycleLimit(
    controllerRef: COpaquePointer,
    maxStateOrdinal: Int,
): Long {
    val maxState =
        when (maxStateOrdinal) {
            2 -> Lifecycle.State.CREATED
            3 -> Lifecycle.State.STARTED
            else -> return InvalidLifecycleLimitToken
        }
    return controllerRef.getController()?.acquireLifecycleLimitToken(maxState)
        ?: InvalidLifecycleLimitToken
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_releaseLifecycleLimit")
fun _ArkUIViewController_releaseLifecycleLimit(controllerRef: COpaquePointer, token: Long) {
    controllerRef.getController()?.releaseLifecycleLimitToken(token)
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onConfigurationUpdate")
fun _ArkUIViewController_onConfigurationUpdate(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onConfigurationUpdate()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onBackPress")
fun _ArkUIViewController_onBackPress(controllerRef: COpaquePointer): Boolean =
    controllerRef.getController()?.onBackPress() ?: false

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceCreated")
fun _ArkUIViewController_onSurfaceCreated(
    controllerRef: COpaquePointer,
    xcomponentPtr: COpaquePointer?,
    width: Int,
    height: Int,
) {
    // Unified render path (RenderNode) invokes onSurfaceCreated from ArkTS without a real
    // XComponent pointer (nullptr).
    // Self-render path (XComponent/GL) provides a valid native XComponent pointer.
    // Ace may invoke this from PostSyncTask (non-main thread). StableRef/Compose must run on main.
    // Post to main and return immediately to avoid SIGSEGV from cross-thread access.
    try {
        val mainDispatcher = MainDispatcherFactory.getDispatcher()
        CoroutineScope(mainDispatcher + SupervisorJob()).launch {
            try {
                controllerRef.getController()?.let { controller ->
                    controller.onSurfaceCreated(xcomponentPtr?.reinterpret(), width, height)
                }
            } catch (e: Throwable) {
                kLog.e("_ArkUIViewController_onSurfaceCreated CRASH: ${e.message}")
                e.printStackTrace()
            }
        }
    } catch (e: Throwable) {
        kLog.e("_ArkUIViewController_onSurfaceCreated launch CRASH: ${e.message}")
        e.printStackTrace()
    }
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceChanged")
fun _ArkUIViewController_onSurfaceChanged(
    controllerRef: COpaquePointer,
    width: Int,
    height: Int,
): Int {
    if (width <= 0 || height <= 0) return SurfaceChangeInvalidSize
    val controller = controllerRef.getController() ?: return SurfaceChangeDisposed
    if (
        controller is ComposeArkUIViewContainer &&
            (controller.surfaceCallbacksClosed || controller.nativeSurfaceHasBeenDestroyed)
    )
        return SurfaceChangeDisposed
    return try {
        controller.onSurfaceChanged(width, height)
        SurfaceChangeSuccess
    } catch (throwable: Throwable) {
        println(
            "ComposeOHOS ArkUIViewController surfaceChanged failed " +
                "id=${controller.id} size=${width}x$height message=${throwable.message}"
        )
        throwable.printStackTrace()
        SurfaceChangeFailed
    }
}

private const val SurfaceChangeSuccess = 0
private const val SurfaceChangeInvalidSize = 1
private const val SurfaceChangeDisposed = 2
private const val SurfaceChangeFailed = 3

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceShow")
fun _ArkUIViewController_onSurfaceShow(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onSurfaceShow()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceHide")
fun _ArkUIViewController_onSurfaceHide(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onSurfaceHide()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onSurfaceDestroyed")
fun _ArkUIViewController_onSurfaceDestroyed(controllerRef: COpaquePointer) {
    val disposableRef = controllerRef.asStableRef<DisposableRef<BasicArkUIViewController>>().get()
    try {
        disposableRef.get()?.onSurfaceDestroyed()
    } catch (throwable: Throwable) {
        println(
            "ComposeOHOS ArkUIViewController surfaceDestroyed failed message=${throwable.message}"
        )
        throwable.printStackTrace()
    } finally {
        // Release DisposableRef's reference even when native surface cleanup fails.
        disposableRef.dispose()
    }
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onFrame")
fun _ArkUIViewController_onFrame(
    controllerRef: COpaquePointer,
    timestamp: Long,
    targetTimestamp: Long,
) {
    OhosTrace.increaseVsyncId()
    OhosTrace.traceSync("ui", "vsync", "frame_dispatch") {
        controllerRef.getController()?.onFrame(timestamp, targetTimestamp)
    }
}

@InternalComposeApi
@CName("AndroidXComposeUIArkUIArkUIViewControllerOnIdle")
fun _ArkUIViewController_onIdle(controllerRef: COpaquePointer, timeLeft: Long) {
    controllerRef.getController()?.onIdle(timeLeft)
}

@InternalComposeApi
@CName("AndroidxComposeUiArkuiArkUiViewControllerDraw")
fun _ArkUIViewController_draw(controllerRef: COpaquePointer, canvas: napi_value) {
    val controller = controllerRef.getController() ?: return
    FusionRendererNapiBridge.draw(controller, canvas)
}

@InternalComposeApi
@CName("AndroidxComposeUiArkuiArkUiViewControllerGetJsNode")
fun _ArkUIViewController_getJsNode(controllerRef: COpaquePointer): napi_value? {
    val controller = controllerRef.getController() ?: return null
    return FusionRendererNapiBridge.getJsNode(controller)
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onFocusEvent")
fun _ArkUIViewController_onFocusEvent(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onFocusEvent()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onKeyEvent")
fun _ArkUIViewController_onKeyEvent(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onKeyEvent()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchComposeKeyEvent")
fun _ArkUIViewController_dispatchComposeKeyEvent(
    controllerRef: COpaquePointer,
    keyCode: Long,
    nativeAction: Int,
    modifierKeyStates: Long,
): Boolean =
    controllerRef.getController()?.dispatchComposeKeyEvent(keyCode, nativeAction, modifierKeyStates)
        ?: false

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchTouchEvent")
fun _ArkUIViewController_dispatchTouchEvent(
    controllerRef: COpaquePointer,
    nativeTouchEvent: napi_value,
    ignoreInteropView: Boolean,
): Boolean =
    controllerRef.getController()?.dispatchTouchEvent(nativeTouchEvent, ignoreInteropView) ?: false

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchComposeMouseEvent")
fun _ArkUIViewController_dispatchComposeMouseEvent(
    controllerRef: COpaquePointer,
    nativeMouseEvent: napi_value,
): Boolean = controllerRef.getController()?.dispatchComposeMouseEvent(nativeMouseEvent) ?: false

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchComposePinchEvent")
fun _ArkUIViewController_dispatchComposePinchEvent(
    controllerRef: COpaquePointer,
    nativePinchEvent: napi_value,
): Boolean = controllerRef.getController()?.dispatchComposePinchEvent(nativePinchEvent) ?: false

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchMouseEvent")
fun _ArkUIViewController_dispatchMouseEvent(controllerRef: COpaquePointer) {
    controllerRef.getController()?.dispatchMouseEvent()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_dispatchHoverEvent")
fun _ArkUIViewController_dispatchHoverEvent(controllerRef: COpaquePointer) {
    controllerRef.getController()?.dispatchHoverEvent()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_keyboardWillShow")
fun _ArkUIViewController_keyboardWillShow(controllerRef: COpaquePointer, keyboardHeight: Float) {
    val controller = controllerRef.getController()
    val controllerId = controller?.id
    if (controllerId != null) {
        val oldToken =
            synchronized(syncRefreshTraceLock) { keyboardTraceChains.remove(controllerId) }
        if (oldToken != null) {
            OhosTrace.endChain(oldToken)
        }
        val token = OhosTrace.beginChain("ui", "text_input", "ime_visibility_lifecycle")
        synchronized(syncRefreshTraceLock) { keyboardTraceChains[controllerId] = token }
    }
    OhosTrace.traceValue("ui", "text_input", "ime_height", keyboardHeight.toLong(), "px")
    controller?.keyboardWillShow(keyboardHeight)
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_keyboardWillHide")
fun _ArkUIViewController_keyboardWillHide(controllerRef: COpaquePointer) {
    val controller = controllerRef.getController()
    val controllerId = controller?.id
    if (controllerId != null) {
        val token = synchronized(syncRefreshTraceLock) { keyboardTraceChains.remove(controllerId) }
        if (token != null) {
            OhosTrace.endChain(token)
        }
    }
    controller?.keyboardWillHide()
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_requestSyncRefresh")
fun _ArkUIViewController_requestSyncRefresh(controllerRef: COpaquePointer): Int {
    var refreshId = -1
    OhosTrace.traceSync("ui", "refresh", "request_sync_refresh") {
        val controller = controllerRef.getController()
        refreshId = controller?.requestSyncRefresh() ?: -1
        val controllerId = controller?.id
        if (refreshId >= 0 && controllerId != null) {
            val token = OhosTrace.beginChain("ui", "refresh", "sync_refresh_lifecycle")
            synchronized(syncRefreshTraceLock) {
                syncRefreshTraceChains[syncRefreshTraceKey(controllerId, refreshId)] = token
            }
        }
    }
    return refreshId
}

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_cancelSyncRefresh")
fun _ArkUIViewController_cancelSyncRefresh(controllerRef: COpaquePointer, refreshId: Int) {
    OhosTrace.traceSync("ui", "refresh", "cancel_sync_refresh") {
        val controller = controllerRef.getController()
        val controllerId = controller?.id
        if (refreshId >= 0 && controllerId != null) {
            val traceKey = syncRefreshTraceKey(controllerId, refreshId)
            val token =
                synchronized(syncRefreshTraceLock) { syncRefreshTraceChains.remove(traceKey) }
            if (token != null) {
                OhosTrace.endChain(token)
            }
        }
        controller?.cancelSyncRefresh(refreshId)
    }
}

@InternalComposeApi
@OptIn(ExperimentalNativeApi::class)
@CName("androidx_compose_ui_arkui_ArkUIViewController_findNodeIdAt")
fun _ArkUIViewController_findNodeIdAt(controllerRef: COpaquePointer, x: Float, y: Float): Int {
    val controller = controllerRef.getController() ?: return -1
    // Accessibility hover events (like onAccessibilityHover) arrive on the JS thread.
    // Reading Semantics bounds is safe without dispatching.
    return try {
        val controller = controllerRef.getController()
        if (controller == null) {
            kLog.w("_ArkUIViewController_findNodeIdAt: controller is null for ref $controllerRef")
            return -1
        }
        controller.findNodeIdAt(x, y)
    } catch (e: Throwable) {
        kLog.e("_ArkUIViewController_findNodeIdAt exception: ${e.message}")
        -1
    }
}

// _ArkUIViewController_setParentScrollBridge / _consumeOuterScroll / _childScrollBridge live in
// ArkUIViewControllerNestedScrollBridge.kt. External callers that previously used the standalone
// `_ArkUIViewController_density` helper should read density via
// `ArkUIChildScrollBridge.density` (the bridge captures the controller's density provider).

@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_onFinalize")
fun _ArkUIViewController_onFinalize(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onFinalize()
    // Release StableRef's reference to DisposableRef.
    controllerRef.asStableRef<DisposableRef<BasicArkUIViewController>>().dispose()
}

/**
 * Called from ArkTS FusionRendererCompose.aboutToAppear() to initialize FusionRenderer-specific
 * resources. Defers renderNode + frameMgr creation to the framework side so the developer doesn't
 * need to pass them.
 */
@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_initFusionRendererNode")
fun _ArkUIViewController_initFusionRendererNode(
    controllerRef: COpaquePointer,
    enableCApi: Boolean,
    rootContent: napi_value?,
    frameMgr: napi_value?,
) {
    val controller = controllerRef.getController() ?: return
    (controller as? ComposeArkUIViewContainer)?.initLtpoFrameRateController(frameMgr)
    if (rootContent == null) {
        return
    }
    FusionRendererNapiBridge.initNode(controller, enableCApi, rootContent, frameMgr)
}

@InternalComposeApi
fun _ArkUIViewController_setFusionRendererRootNode(
    controllerRef: COpaquePointer,
    rootFrameNode: napi_value,
    uiContext: napi_value,
) {
    val controller = controllerRef.getController() ?: return
    FusionRendererNapiBridge.setRootFrameNode(controller, rootFrameNode, uiContext)
}

/**
 * Called from ArkTS FusionRendererCompose.aboutToAppear() to initialize FusionRenderer context
 * (global, idempotent). Registers JS class constructors, vp2px ratio, and CAPIFixed flag for
 * RenderNode creation.
 */
@InternalComposeApi
@CName("InitJsRenderNodeContext")
fun _InitJsRenderNodeContext(
    env: napi_env,
    nodeConstructor: napi_value,
    statusModifyConstructor: napi_value,
    ratio: Double,
    fixed: Boolean,
) {
    JsRenderNodeBridge.tryInit(env, nodeConstructor, statusModifyConstructor, ratio, fixed)
}

/** Kotlin → ArkTS：请求按 AccessibilityKit 重查扩展列表并回推 `compose.ui:Accessibility.setEnabled`。 */
internal const val COMPOSE_UI_ACCESSIBILITY_REQUEST_SYNC = "compose.ui:Accessibility.requestSync"
internal const val COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED =
    "compose.ui:Accessibility.notifyPageChanged"

/** ArkTS 载荷：旧版 `true`/`false`，或新版 `enabled;extensionCount;source`（source 如 appear、foreground）。 */
internal data class AccessibilityEnabledPayload(
    val enabled: Boolean,
    val extensionCount: Int,
    val source: String,
    val screenReaderEnabled: Boolean = false,
    val animationReduceEnabled: Boolean = false,
    val touchMode: Int = 0,
    val seniorModeEnabled: Boolean = false,
)

private fun parseAccessibilitySetEnabledMessage(message: String): AccessibilityEnabledPayload {
    if (';' !in message) {
        return AccessibilityEnabledPayload(message == "true", -1, "legacy")
    }
    val parts = message.split(';')
    val enabled = parts.getOrNull(0) == "true"
    val extensionCount = parts.getOrNull(1)?.toIntOrNull() ?: -1
    val source = parts.getOrNull(2) ?: "unknown"
    val screenReader = parts.getOrNull(3) == "true"
    val animationReduce = parts.getOrNull(4) == "true"
    val touchMode = parts.getOrNull(5)?.toIntOrNull() ?: 0
    val seniorMode = parts.getOrNull(6) == "true"
    return AccessibilityEnabledPayload(
        enabled,
        extensionCount,
        source,
        screenReader,
        animationReduce,
        touchMode,
        seniorMode,
    )
}

// Create a StableRef<DisposableRef<BasicArkUIViewController>> opaque pointer.
internal inline fun BasicArkUIViewController.createControllerRef(): COpaquePointer =
    StableRef.create(DisposableRef(this)).asCPointer()

internal inline fun BasicArkUIViewController.createControllerNapiValue(env: napi_env): napi_value =
    androidx_compose_ui_arkui_utils_wrapped(env, createControllerRef()) as napi_value

// Get Controller from Stable<DisposableRef<BasicArkUIViewController>>.
// Internal (not private) so the @CName shim file `ArkUIViewControllerNestedScrollBridge.kt`
// in the same package can also unwrap NAPI controller pointers.
internal inline fun COpaquePointer.getController(): BasicArkUIViewController? =
    asStableRef<DisposableRef<BasicArkUIViewController>>().get().get()
