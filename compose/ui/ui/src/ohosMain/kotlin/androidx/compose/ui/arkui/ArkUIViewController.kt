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
@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package androidx.compose.ui.arkui

import androidx.annotation.CallSuper
import androidx.annotation.MainThread
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.annotation.InternalComposeApi
import androidx.compose.ui.arkui.backhandler.OnBackPressedDispatcher
import androidx.compose.ui.arkui.backhandler.OnBackPressedDispatcherOwner
import androidx.compose.ui.arkui.backhandler.PlatformOnBackPressedDispatcher
import androidx.compose.ui.arkui.density.DensityManager
import androidx.compose.ui.arkui.extra.DefaultExtraStorage
import androidx.compose.ui.arkui.extra.ExtraStorage
import androidx.compose.ui.arkui.extra.ExtraStorageOwner
import androidx.compose.ui.arkui.extra.key
import androidx.compose.ui.arkui.frame.FrameController
import androidx.compose.ui.arkui.messenger.MessengerImpl
import androidx.compose.ui.arkui.messenger.MessengerOwner
import androidx.compose.ui.arkui.messenger.RemoteMessengerImpl
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_wrapped
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_bindForGpuTeardown
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_destroyRender
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_finishDraw
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_getActiveRenderCount
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_getRenderCount
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_isEglCurrent
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_isEglReady
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_isRenderDestroyed
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_prepareDraw
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_releaseCurrent
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_releaseEGL
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_unbindController
import androidx.compose.ui.arkui.window.WindowStageEvent
import androidx.compose.ui.arkui.window.WindowStageManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.interop.OhosComposeRuntimeTracerInstaller
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.interop.TraceChainToken
import androidx.compose.ui.layout.RootColumnOverflowReporter
import androidx.compose.ui.napi.DisposableRef
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.platform.AppIconProvider
import androidx.compose.ui.platform.ChoreographerManager
import androidx.compose.ui.platform.ComposeMemoryReclaim
import androidx.compose.ui.platform.Context
import androidx.compose.ui.platform.ContextImpl
import androidx.compose.ui.platform.DefaultArchitectureComponentsOwner
import androidx.compose.ui.platform.FrameDrawSource
import androidx.compose.ui.platform.FramePipelineMetrics
import androidx.compose.ui.platform.FusionRendererNapiBridge
import androidx.compose.ui.platform.IVsyncProxy
import androidx.compose.ui.platform.JsRenderNodeBridge
import androidx.compose.ui.platform.LowMemoryMonitor
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.MemoryReclaimSeverity
import androidx.compose.ui.platform.MemoryReclaimSource
import androidx.compose.ui.platform.OhosNativeDvsync
import androidx.compose.ui.platform.OhosPageLifecycleTrace
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.platform.PlatformArchitectureComponentsOwner
import androidx.compose.ui.platform.SelfRenderBackendHooks
import androidx.compose.ui.platform.UIContext
import androidx.compose.ui.platform.UIContextImpl
import androidx.compose.ui.platform.accessibility.AccessibilityExportTreeBindingManager
import androidx.compose.ui.platform.accessibility.OHNativeXComponent
import androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
import androidx.compose.ui.platform.accessibility.isFocusableForAccessibility
import androidx.compose.ui.platform.isFusionRenderer
import androidx.compose.ui.platform.textinput.PhysicalKeyboardState
import androidx.compose.ui.res.internal.OhosAssetReader
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.text.platform.OhosNapiTextPlatformProvider
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.compose.ui.window.FoldCreaseManager
import androidx.compose.ui.window.clearNapiException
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
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
private const val COMPOSE_RECORD_TRACE = "ArkUIViewController:composeRecord"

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

    fun setSplitModeEnabled(enabled: Boolean)

    // /**
    //  * Restricts this controller's lifecycle without overriding the state requested by its host.
    //  *
    //  * Multiple limits can coexist. The most restrictive active limit wins until its handle is
    //  * disposed. Temporary limits support [Lifecycle.State.CREATED] and [Lifecycle.State.STARTED].
    //  */
    // @MainThread fun acquireLifecycleLimit(maxState: Lifecycle.State): LifecycleLimitHandle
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
    val rawDensity: Float
        get() = density

    val fontScale: Float
    val fontWeightScale: Float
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

    /**
     * XComponent key fields mapped in Kotlin; [modifierKeyStates] is OH bitmask as signed bits (use
     * [toULong]).
     */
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

    fun keyboardInsetWillAnimateToZero() {}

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

private val activeControllerLock = platformLockObject()
private val activeControllerRefs = mutableSetOf<COpaquePointer>()
private val controllerMapLock = platformLockObject()

private fun syncRefreshTraceKey(controllerId: String, refreshId: Int): String =
    "$controllerId#$refreshId"

private fun clearTraceChainsForController(controllerId: String) {
    synchronized(syncRefreshTraceLock) {
        val prefix = "$controllerId#"
        val keysToRemove = syncRefreshTraceChains.keys.filter { it.startsWith(prefix) }
        keysToRemove.forEach { key ->
            syncRefreshTraceChains.remove(key)?.let { OhosTrace.endChain(it) }
        }
        keyboardTraceChains.remove(controllerId)?.let { OhosTrace.endChain(it) }
    }
}

abstract class BasicArkUIViewController(coroutineContext: CoroutineContext) :
    InternalArkUIViewController {

    companion object {
        private val controllerMap: MutableMap<String, WeakReference<BasicArkUIViewController>> = mutableMapOf()
        private val aliasMap: MutableMap<String, String> = mutableMapOf()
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

        init {
            OhosComposeRuntimeTracerInstaller.ensureInstalled()
            kLog.d("InternalArkUIViewController companion object initialized")
        }

        private fun rebindControllerId(
            oldId: String,
            newId: String,
            controller: BasicArkUIViewController,
        ): String {
            return synchronized(controllerMapLock) {
                purgeDeadControllerEntriesLocked()
                val existing = controllerMap[newId]?.get()
                val fallbackReason =
                    when {
                        !OhosComposeControllerIdContracts.isValidControllerId(newId) -> "invalid"
                        existing != null && existing !== controller -> "duplicate"
                        else -> null
                    }
                val resolvedId =
                    if (fallbackReason == null) {
                        newId
                    } else if (oldId.isNotEmpty()) {
                        kLog.w(
                            "CMP.ControllerRegistry.IdRejected reason=$fallbackReason " +
                                "requestedId=$newId retainedId=$oldId"
                        )
                        oldId
                    } else {
                        allocateAvailableAutoControllerId().also { fallbackId ->
                            kLog.w(
                                "CMP.ControllerRegistry.IdFallback reason=$fallbackReason " +
                                    "requestedId=${newId.ifEmpty { "empty" }} resolvedId=$fallbackId"
                            )
                        }
                    }
                if (resolvedId == oldId && controllerMap[oldId]?.get() === controller)
                    return@synchronized oldId
                if (oldId.isNotEmpty() && controllerMap[oldId]?.get() === controller) {
                    controllerMap.remove(oldId)
                }
                controllerMap[resolvedId] = WeakReference(controller)
                if (newId.isNotEmpty() && newId != resolvedId) {
                    aliasMap[newId] = resolvedId
                }
                kLog.d(
                    "CMP.ControllerRegistry.Register id=$resolvedId " +
                        "previousId=${oldId.ifEmpty { "none" }} count=${controllerMap.size}"
                )
                androidx.compose.ui.interop.InteropEmbeddedComposeRegistry.claimPendingHoleIfEmbedded(resolvedId)
                resolvedId
            }
        }

        private fun allocateAvailableAutoControllerId(): String {
            var candidate = OhosComposeControllerIdAllocator.allocateAutoControllerId()
            while (controllerMap.containsKey(candidate)) {
                candidate = OhosComposeControllerIdAllocator.allocateAutoControllerId()
            }
            return candidate
        }

        fun getController(id: String): BasicArkUIViewController? {
            return synchronized(controllerMapLock) {
                controllerMap[id]?.get() ?: aliasMap[id]?.let { controllerMap[it]?.get() }
            }
        }

        private fun unregisterControllerId(id: String, controller: BasicArkUIViewController) {
            synchronized(controllerMapLock) {
                if (controllerMap[id]?.get() === controller) {
                    controllerMap.remove(id)
                    aliasMap.entries.removeAll { it.value == id }
                    kLog.d("CMP.ControllerRegistry.Unregister id=$id count=${controllerMap.size}")
                }
            }
        }

        private fun purgeDeadControllerEntriesLocked() {
            val deadIds = controllerMap.filterValues { it.get() == null }.keys
            if (deadIds.isNotEmpty()) {
                deadIds.forEach { id ->
                    controllerMap.remove(id)
                    aliasMap.entries.removeAll { it.value == id }
                }
            }
        }

        /**
         * Number of registered controllers; used to reset global state only when last instance
         * disappears.
         */
        internal fun getControllerCount(): Int =
            synchronized(controllerMapLock) {
                purgeDeadControllerEntriesLocked()
                controllerMap.size
            }

        /**
         * Reap controllers whose surface has been destroyed (or non-container controllers that never
         * attached a surface) and have aged past [minAgeMs].
         */
        internal fun reapOrphanControllersWithoutSurface(
            excludeControllerId: String,
            minAgeMs: Long,
        ): Int {
            val nowMs = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
            val orphans =
                synchronized(controllerMapLock) {
                    controllerMap.values.mapNotNull { it.get() }.filter { ctrl ->
                        if (ctrl.id == excludeControllerId) return@filter false
                        if ((nowMs - ctrl.createdAtMonoMs) < minAgeMs) return@filter false
                        if (ctrl is ComposeArkUIViewContainer) {
                            ctrl.surfaceDestroyedCallbackReceived
                        } else {
                            !ctrl.hasEverShownSurface
                        }
                    }
                }
            orphans.forEach { orphan ->
                kLog.w(
                    "CMP.ControllerRegistry.ReapOrphan id=${orphan.id} " +
                        "ageMs=${nowMs - orphan.createdAtMonoMs}"
                )
                orphan.disposeAnything()
            }
            return orphans.size
        }

        /** Conservative experiment gate: at least one Compose page is still visible. */
        internal fun hasVisiblePageForConfigurationRefresh(): Boolean =
            synchronized(controllerMapLock) {
                controllerMap.values.mapNotNull { it.get() }.any {
                    it.isActive() && it.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                }
            }

        /**
         * Active (onPageShow && !onPageHide) controllers; used for multi-surface Vsync retention.
         */
        internal fun getActiveControllerCount(): Int =
            synchronized(controllerMapLock) { controllerMap.values.mapNotNull { it.get() }.count { it.isActive() } }

        /**
         * Diagnostic reconcile of the live controller pool against its render lifecycle state. Maps
         * the pool that C++ `GetActiveRenderCount()` reports onto three buckets so a long soak run can
         * tell lifecycle asymmetry (dead-but-still-holding a render) apart from a clean pool.
         *
         * - active: front/visible surface (keep)
         * - deadWithContext: lifecycleDestroyed / surfaceCallbacksClosed / nativeSurfaceHasBeenDestroyed
         *   but the controller is still in the map (candidate EGL leak from asymmetric teardown)
         * - clean: neither active nor dead (no live render expected)
         */
        internal fun reconcileRenderStateStats(): String =
            synchronized(controllerMapLock) {
                purgeDeadControllerEntriesLocked()
                val cppRenderCount = androidx_compose_ui_arkui_utils_xcomponent_getRenderCount()
                val cppActiveRenders = androidx_compose_ui_arkui_utils_xcomponent_getActiveRenderCount()
                var activeCount = 0
                var deadWithContext = 0
                var cleanCount = 0
                var kotlinLiveRenderCount = 0
                val deadIds = mutableListOf<String>()
                for ((id, ref) in controllerMap) {
                    val ctrl = ref.get() ?: continue
                    val renderLive = ctrl.render?.let {
                        !androidx_compose_ui_arkui_utils_xcomponent_isRenderDestroyed(it)
                    } ?: false
                    if (renderLive) kotlinLiveRenderCount++
                    val surfaceClosed =
                        (ctrl as? androidx.compose.ui.window.ComposeArkUIViewContainer)
                            ?.let { it.surfaceCallbacksClosed || it.nativeSurfaceHasBeenDestroyed }
                            ?: false
                    when {
                        ctrl.lifecycleDestroyed || surfaceClosed -> {
                            deadWithContext++
                            deadIds += id
                        }
                        ctrl.isActive() || ctrl.isPageVisible || ctrl.isSurfaceShown -> activeCount++
                        else -> cleanCount++
                    }
                }
                "reconcileRenderState cppRender=$cppRenderCount cppActive=$cppActiveRenders " +
                    "kotlinLive=$kotlinLiveRenderCount " +
                    "orphanDelta=${cppActiveRenders - kotlinLiveRenderCount} " +
                    "total=${controllerMap.size} active=$activeCount " +
                    "deadWithContext=$deadWithContext clean=$cleanCount " +
                    "deadIds=${deadIds.joinToString(",")}"
            }
    }

    /**
     * Called after [onDraw] completes inside the frame loop.
     *
     * The default implementation calls [finishDraw] to flush the EGL surface. Subclasses whose
     * rendering pipeline does not use EGL (e.g. RenderNode-based backends) should override this to
     * a no-op that returns true.
     *
     * @return false when swap/flush failed (caller keeps invalid and retries after surface show).
     *   no-op implementations must return true to prevent infinite retry loops.
     */
    protected open fun onFrameDrawFinished(): Boolean {
        val ok = finishDraw()
        if (ok) {
            ChoreographerManager.onFrameDrawFinished(FrameDrawSource.Skia, id.hashCode().toLong())
        }
        return ok
    }

    /**
     * Skia DirectContext generation changed; refresh text resolver after frame (see
     * SelfRenderBackendHooks).
     */
    internal open fun refreshTextLayoutAfterSkiaSessionChange() = Unit

    /**
     * Optional GC pause suppress around a Critical text/Skia soft rebuild (Skia Compose container).
     */
    internal open fun startSoftRebuildGcSuppress() = Unit

    internal open fun stopSoftRebuildGcSuppress() = Unit

    private val coroutineScope = CoroutineScope(coroutineContext)
    private val lifecycleRegistry by lazy(LazyThreadSafetyMode.NONE) { LifecycleRegistry(this) }
    private var hostLifecycleState = Lifecycle.State.INITIALIZED
    private val lifecycleLimits = mutableMapOf<Long, Lifecycle.State>()
    private var nextLifecycleLimitToken = 0L
    internal var lifecycleDestroyed = false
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
    private var lastSurfaceHeight = 0
    // The host sends its window origin in pixels, matching accessibility coordinates.
    // Fusion uses the same offset to position native selection overlays.
    internal val fusionWindowOffsetPx = mutableStateOf(IntOffset.Zero)
    /** Compose host position within its ArkUI window, in physical pixels. */
    internal val foldHostOffsetPx = mutableStateOf<IntOffset?>(null)
    /** Last window and display geometry pushed by ArkTS for fold mapping. */
    internal val foldWindowGeometryReply = mutableStateOf<String?>(null)

    @OptIn(InternalComposeUiApi::class)
    override fun setSplitModeEnabled(enabled: Boolean) {
        val wasEnabled = densityManager.isSplitModeEnabled
        val densityChanged = densityManager.setSplitModeEnabledAndReturnDensityChanged(enabled)
        val stateChanged = wasEnabled != enabled
        if (stateChanged) {
            RootColumnOverflowReporter.reset()
        }
        if (densityChanged) {
            onConfigurationUpdate()
            requestSyncRefresh()
        }
    }

    /**
     * True only when onPageShow has been called and onPageHide has NOT been called. Controlled
     * exclusively by onPageShow/onPageHide.
     */
    private var isPageVisible = false
    /**
     * True when the XComponent surface is active (onSurfaceShow fired and onSurfaceHide not yet
     * fired). Protected: [androidx.compose.ui.window.ComposeArkUIViewContainer.onPageHide] gates
     * the hide-time GPU purge on it (read before `super.onPageHide()` clears it).
     */
    protected var isSurfaceShown = false
    /**
     * Combined: the lifecycle should be foreground-eligible only if BOTH page is visible AND
     * surface is ready.
     */
    private val isPageShown
        get() = isPageVisible && isSurfaceShown

    override var semanticsOwner: SemanticsOwner? = null

    private var lastWindowStageEvent: WindowStageEvent? = null
    private var onWindowStageEventDisposable: (() -> Unit)? = null
    internal val windowStageManager by lazy { WindowStageManager(this) }

    /** Ensures [windowStageManager] is initialized so page-level DPI can resolve windowId early. */
    internal fun ensureWindowStageManager() {
        windowStageManager
    }

    override fun onWindowStageEvent(block: () -> Unit): () -> Unit {
        return windowStageManager.onWindowStageEvent { block() }
    }

    // Set frameController to null to disable dynamic frame rate, as current implementations will
    // cause performance cracking
    private var frameController: FrameController? = FrameController { render }

    private var cleanupJob: Job? = null

    /**
     * Usually comes from ArkTS `Compose_${n}` or
     * [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.id]. The first automatic id
     * is defined by [androidx.compose.ui.arkui.OhosComposeControllerIdContracts]. Do not rename it,
     * or it will disagree with [androidx.compose.ui.arkui.frame.FrameController] and the multi-surface accessibility initial-focus heuristic.
     */
    override var id: String = ""
        set(value) {
            if (field != value) {
                check(value.isNotEmpty()) { "ArkUIViewController id must not be empty" }
                val resolvedId = rebindControllerId(field, value, this)
                if (field == resolvedId) return
                field = resolvedId
                kLog.i("ArkUIViewController set id: $resolvedId, creating new FrameController")
                // If frameController already exists, dispose the old one first
                frameController?.dispose()
                frameController = FrameController(resolvedId) { render }
            }
        }

    internal fun unregisterController() {
        if (id.isNotEmpty()) {
            unregisterControllerId(id, this)
        }
    }

    internal var hasEverShownSurface: Boolean = false
    // Set only when ArkUI actually delivered OnSurfaceDestroyedCB (XComponent Detach), not at
    // aboutToDisappear; reapOrphanControllersWithoutSurface must not drop renderMap before this.
    internal var surfaceDestroyedCallbackReceived: Boolean = false
    internal val createdAtMonoMs: Long = org.jetbrains.skiko.currentNanoTime() / 1_000_000L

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

    private var _layoutDirection = LayoutDirection.Ltr
    override val layoutDirection: LayoutDirection
        get() = _layoutDirection

    internal fun updateLayoutDirectionForLocale(locale: androidx.compose.ui.text.intl.Locale) {
        val next = if (locale.platformLocale.isRtl()) LayoutDirection.Rtl else LayoutDirection.Ltr
        if (_layoutDirection != next) {
            _layoutDirection = next
        }
    }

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
                    val offset = IntOffset(x, y)
                    foldHostOffsetPx.value = offset
                    if (fusionWindowOffsetPx.value != offset) {
                        fusionWindowOffsetPx.value = offset
                        kLog.i("FusionInteropWindow: hostOffsetPx=$offset controller=$id")
                    }
                    // Update only the mediator for this specific controller instance.
                    // Critical for Multi-Instance scenarios to avoid coordinate interference
                    // between XComponents.
                    semanticsOwner?.let {
                        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.updateWindowOffset(
                            it,
                            offset,
                        )
                    }
                }
                ""
            }

            onReceive("compose.ui:WindowStage.onWindowRectChange") { message ->
                foldWindowGeometryReply.value = message.takeIf { it.isNotEmpty() }
                ""
            }

            onReceive("compose.ui:CoordinateOffsets.update") { message ->
                // Format: "windowX,windowY,screenX,screenY" in physical pixels.
                val parts = message.split(",")
                val values = parts.mapNotNull { it.toFloatOrNull() }
                if (parts.size == 4 && values.size == 4) {
                    val positionInWindow = Offset(values[0], values[1])
                    val positionOnScreen = Offset(values[2], values[3])
                    val windowOffset = IntOffset(positionInWindow.x.toInt(), positionInWindow.y.toInt())
                    foldHostOffsetPx.value = windowOffset
                    if (fusionWindowOffsetPx.value != windowOffset) {
                        fusionWindowOffsetPx.value = windowOffset
                        kLog.i("FusionInteropWindow: hostOffsetPx=$windowOffset controller=$id")
                    }
                    onCoordinateOffsetsChanged(positionInWindow, positionOnScreen)
                    semanticsOwner?.let {
                        SemanticsOwnerListenerImpl.ArkUIXComponentAccessibility.updateWindowOffset(
                            it,
                            windowOffset,
                        )
                    }
                } else {
                    kLog.w("CoordinateOffsets invalid controller=$id payload=$message")
                }
                ""
            }

            onReceive("compose.ui:CoordinateOffsets.clear") {
                if (fusionWindowOffsetPx.value != IntOffset.Zero) {
                    fusionWindowOffsetPx.value = IntOffset.Zero
                    kLog.i("FusionInteropWindow: hostOffsetPx reset controller=$id")
                }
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
            onReceive(COMPOSE_UI_ACCESSIBILITY_OWNER_FRAME_NODE_READY) { _ ->
                // Owner NodeHandle entered g_nodeHandles; retry ExportTree binds and ensure
                // provider registered.
                if (id.isNotEmpty()) {
                    AccessibilityExportTreeBindingManager.retryPendingBinds(id)
                    SemanticsOwnerListenerImpl.notifyOwnerFrameNodeReady(id)
                    kLog.d("ComposeA11y:", "ExportTree retry after ownerFrameNodeReady id=$id")
                }
                ""
            }
            onReceive("compose.ui:LowMemory.notify") { message ->
                val parts = message.split(',')
                val raw = parts[0].trim().toIntOrNull() ?: 0
                val fg = if (parts.size >= 2) parts[1].trim() == "1" else true
                if (parts[0].trim().toIntOrNull() == null) {
                    kLog.w("LowMemory: Invalid raw level payload, fallback raw=0 message=$message")
                }
                if (parts.size < 2) {
                    kLog.w(
                        "LowMemory: Foreground flag missing, fallback foreground=true message=$message"
                    )
                }
                kLog.i(
                    "LowMemory: Messenger compose.ui:LowMemory.notify received id=$id message=$message parsedRaw=$raw parsedForeground=$fg"
                )
                LowMemoryMonitor.notifyLowMemoryFromHost(raw, fg)
                ""
            }
            onReceive("compose.ui:MemoryReclaim.request") { message ->
                // Host-driven reclaim (aboutToDisappear / backgrounded). Payload
                // `severity,source,fg`:
                // severity 0=Soft 1=Normal 2=Hard; source 0=System 1=Lifecycle 2=Framework
                // 3=Manual.
                val parts = message.split(',')
                val severity = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 1
                val source = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 1
                val fg = parts.getOrNull(2)?.trim()?.let { it == "1" } ?: true
                if (parts.size < 2) {
                    kLog.w(
                        "ComposeMemoryReclaim: source missing, fallback source=Lifecycle message=$message"
                    )
                }
                kLog.i(
                    "ComposeMemoryReclaim: Messenger compose.ui:MemoryReclaim.request received " +
                        "id=$id message=$message parsedSeverity=$severity parsedSource=$source parsedForeground=$fg"
                )
                ComposeMemoryReclaim.request(
                    severity =
                        when (severity) {
                            0 -> MemoryReclaimSeverity.Soft
                            1 -> MemoryReclaimSeverity.Normal
                            else -> MemoryReclaimSeverity.Hard
                        },
                    source =
                        when (source) {
                            0 -> MemoryReclaimSource.System
                            1 -> MemoryReclaimSource.Lifecycle
                            2 -> MemoryReclaimSource.Framework
                            else -> MemoryReclaimSource.Manual
                        },
                    appInForeground = fg,
                )
                ""
            }
            onReceive("compose.ui:PhysicalKeyboard.changed") { message ->
                // Read-only sync for IME focus policy; do not force-hide soft keyboard or clear
                // focus.
                PhysicalKeyboardState.setConnected(message == "1")
                ""
            }
            onReceive("compose.ui:InputDevice.changed") {
                // Unfocused HID add/remove may leave a stale IME client; end it.
                PhysicalKeyboardState.onInputDeviceChanged()
                ""
            }
        }

    override val extras: ExtraStorage by lazy { DefaultExtraStorage() }

    @Volatile internal var presetDensityValue: Float? = null

    override val density: Float
        get() = presetDensityValue ?: densityManager.getDensity()

    /**
     * Clears [presetDensityValue] only when the messenger-backed [densityManager.getDensity] (now
     * authoritative) actually differs from the preset. On a standard device where the preset equals
     * the real density, this is a no-op (no LocalDensity change, no recompose). On a display change
     * / split-screen where they differ, the stale preset is cleared so controller.density returns
     * the real value and the density change is detected.
     *
     * Guard: skip the clear when [densityManager.getDensity] returns <= 1f — that is the default
     * returned when the messenger is not yet wired (PreCompose does not call host.onAppear /
     * msgService.init). Since the preset is only set when ArkTsContext.Ratio > 1f, a real density
     * will also be > 1f once the messenger is ready. This prevents a false "stale" detection at the
     * first deferred apply (where the messenger just became ready and may still return the 1f
     * default), which would clear the preset, drop controller.density from the real preset to 1f,
     * and trigger a spurious root recompose.
     */
    internal fun clearPresetDensityIfStale() {
        val preset = presetDensityValue
        if (preset != null) {
            val real = densityManager.getDensity()
            if (real > 1f && preset != real) {
                presetDensityValue = null
            }
        }
    }

    override val rawDensity: Float
        get() = densityManager.getRawDensity()

    override val fontScale: Float
        get() = densityManager.getFontScale()

    override val fontWeightScale: Float
        get() = densityManager.getFontWeightScale()

    override val colorMode: Int
        get() = densityManager.getColorMode()

    internal fun invalidateColorModeCache() {
        densityManager.invalidateColorModeCache()
    }

    @OptIn(InternalComposeUiApi::class)
    private fun attachRootColumnOverflowReporter() {
        RootColumnOverflowReporter.setCallbacks(
            owner = this,
            onScaleRequest = { scaleFactor ->
                kLog.d("OverflowScale:onScaleRequest")
                if (densityManager.updateDpiScale(scaleFactor)) {
                    kLog.d("OverflowScale:DensityManager update applied")
                    onConfigurationUpdate()
                    requestSyncRefresh()
                }
            },
            onResetRequest = {
                kLog.d("OverflowScale:onResetRequest")
                if (densityManager.updateDpiScale(1f)) {
                    kLog.d("OverflowScale:DensityManager update applied")
                    onConfigurationUpdate()
                    requestSyncRefresh()
                }
            },
        )
        if (lastSurfaceHeight > 0) {
            RootColumnOverflowReporter.updateViewportHeight(lastSurfaceHeight)
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun detachRootColumnOverflowReporter() {
        RootColumnOverflowReporter.clearCallbacks(this)
    }

    @OptIn(InternalComposeUiApi::class)
    protected fun updateRootColumnOverflowViewportHeight(height: Int) {
        RootColumnOverflowReporter.updateViewportHeight(height)
        if (height > 0) {
            lastSurfaceHeight = height
        }
    }

    internal open fun onRenderRequest() = Unit

    internal fun hasPendingRenderRequest(): Boolean = invalid

    override fun invalidate() {
        onRenderRequest()
        invalid = true
        frameController?.requireFrameCallback("invalidate")
    }

    override fun requestSyncRefresh(): Int {
        onRenderRequest()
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

    /**
     * Re-read ArkTS density / font-weight after multitasking (Settings may skip config callback).
     */
    internal fun refreshDensityManagerCacheForForeground() {
        densityManager.resetCache()
    }

    /**
     * Runs [action] after ApplicationContext `environment` delivery (~50–100ms after [onPageShow]).
     * Ability [UIAbilityContext.config] can lag global [Configuration.fontWeightScale] on task
     * switch.
     */
    internal fun scheduleAfterApplicationConfigurationDelivery(action: () -> Unit) {
        coroutineScope.launch {
            delay(100)
            action()
        }
    }

    // @MainThread
    // override fun acquireLifecycleLimit(maxState: Lifecycle.State): LifecycleLimitHandle {
    //     val token = acquireLifecycleLimitToken(maxState)
    //     check(token != InvalidLifecycleLimitToken) {
    //         "Cannot acquire a lifecycle limit after ArkUIViewController is destroyed"
    //     }
    //     return LifecycleLimitHandleImpl { releaseLifecycleLimitToken(token) }
    // }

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
        OhosPageLifecycleTrace.aboutToAppear(id)
        foldHostOffsetPx.value = null
        lifecycle.addObserver(architectureLifecycleObserver)
        architectureComponentsOwner.navigationEventDispatcher.addHandler(fallbackBackHandler)
        hostLifecycleState = Lifecycle.State.CREATED
        updateEffectiveLifecycleState()
        attachRootColumnOverflowReporter()
        onWindowStageEventDisposable =
            windowStageManager.onWindowStageEvent {
                lastWindowStageEvent = it
                notifyLifecycleEvent()
            }
    }

    @CallSuper
    @MainThread
    override fun aboutToDisappear() {
        // Retire routing before lifecycle observers can issue reentrant orientation requests.
        WindowStageManager.clearActiveManager(windowStageManager)
        foldHostOffsetPx.value = null
        foldWindowGeometryReply.value = null
        detachNavigationEventInput()
        fallbackBackHandler.remove()
        onWindowStageEventDisposable?.invoke()
        onWindowStageEventDisposable = null
        detachRootColumnOverflowReporter()
        // Idempotent volatile write; the interop-hole / router-back teardown paths rely on it so a
        // destroyed controller stops counting as an active peer. Reversible: onPageShow /
        // onSurfaceShow set it back to true if the page returns.
        active = false
        lifecycleDestroyed = true
        hostLifecycleState = Lifecycle.State.DESTROYED
        lifecycleLimits.clear()
        updateEffectiveLifecycleState()
        lifecycle.removeObserver(architectureLifecycleObserver)
    }

    /** Surface-backed controllers wait for EGL; other frame strategies can invalidate on show. */
    protected open fun shouldDeferPageShowInvalidate(): Boolean = !isEglReady()

    @CallSuper
    @MainThread
    override fun onPageShow() {
        windowStageManager.setPageVisible(true)
        cleanupJob?.cancel()
        hideCleanupDone = false
        active = true
        OhosPageLifecycleTrace.onPageShow(id, active = true)
        kLog.d("VsyncOnDemand[id=$id] reason=app_to_foreground")
        kLog.i("ArkUIViewController($id) onPageShow active=$active")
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
        // XComponent can rebind EGL after page show. RenderNode frame strategies have no EGL
        // dependency and must request their own frame without waiting for a surface callback.
        if (shouldDeferPageShowInvalidate()) {
            pendingInvalidateOnSurfaceShow = true
        } else {
            pendingInvalidateOnSurfaceShow = false
            invalidate()
        }
    }

    @CallSuper
    @MainThread
    override fun onPageHide() {
        windowStageManager.setPageVisible(false)
        OhosPageLifecycleTrace.onPageHide(id, active = false)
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
        kLog.d("VsyncOnDemand[id=$id] reason=app_to_background")
        kLog.i("ArkUIViewController($id) onPageHide active=$active")
        frameController?.setNativeVsyncSuspended(true)
        frameController?.releaseFrameCallback()
        onHideCleanupOnce()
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
            .also { consumed ->
                if (consumed) {
                    // This callback bypasses ComposeScene, so request a frame to apply state
                    // writes.
                    invalidate()
                }
            }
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
        dispatchFrame(timestamp, targetTimestamp, recordOnly = false)
    }

    @MainThread
    internal fun onFrameRecordOnly(timestamp: Long, targetTimestamp: Long) {
        dispatchFrame(timestamp, targetTimestamp, recordOnly = true)
    }

    private fun dispatchFrame(timestamp: Long, targetTimestamp: Long, recordOnly: Boolean) {
        if (active) {
            val pendingCallbacks = ChoreographerManager.hasPendingCallbacks()
            // Keep Vsync registered while this frame still has compose/choreographer work;
            // releasing
            // early caused require→release ping-pong on multi-instance pages (invalid=true storms).
            if (!invalid && !pendingCallbacks) {
                frameController?.releaseFrameCallback()
            }
        }
        // Even if inactive, deliver vsync to ChoreographerManager when a frame arrives.
        onComposeVsync(timestamp)

        if (active) {
            if (syncInvalid) {
                onFrameInner(timestamp, targetTimestamp, recordOnly)
            } else {
                coroutineScope.launch { onFrameInner(timestamp, targetTimestamp, recordOnly) }
            }
        }
    }

    private fun onComposeVsync(timestamp: Long) {
        OhosTrace.traceSync("ArkUIViewController:onComposeVsync") {
            OhosTrace.traceValue("compose:vsync:timestamp_nanos", timestamp)
            OhosTrace.traceValue("compose:vsync:vsync_id", OhosTrace.globalVsyncId)
            ChoreographerManager.onVsync(timestamp)
        }
    }

    /**
     * Advances Compose frame-clock callbacks without consuming invalidation or recording a frame.
     */
    internal fun dispatchComposeVsyncOnly(timestamp: Long) {
        onComposeVsync(timestamp)
    }

    private fun onFrameInner(timestamp: Long, targetTimestamp: Long, recordOnly: Boolean) {
        if (!active) {
            return
        }
        val frameStartNs = currentNanoTime()
        if (!invalid) {
            return
        }
        if (recordOnly) {
            invalid = false
            drawingTime = timestamp
            OhosTrace.traceSync(COMPOSE_RECORD_TRACE) { onDraw(null, timestamp, targetTimestamp) }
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
        val prevGeneration = SelfRenderBackendHooks.prepareFrameSession?.invoke(id) { isEglReady() }
        SelfRenderBackendHooks.ensureSkiaDirectContextBeforeRefresh?.invoke(id)
        SelfRenderBackendHooks.runPreDrawSkiaGenerationRefreshIfNeeded?.invoke(
            id,
            prevGeneration,
            active,
        )
        val afterPrepareNs = currentNanoTime()
        invalid = false
        drawingTime = timestamp
        OhosAssetReader.withControllerIdOnThread(id) {
            OhosTrace.traceSync("ArkUIViewController:draw") {
                OhosTrace.traceValue("compose:vsync:vsync_id", OhosTrace.globalVsyncId)
                OhosTrace.traceSync(COMPOSE_RECORD_TRACE) {
                    onDraw(null, timestamp, targetTimestamp)
                }
            }
        }
        val afterOnDrawNs = currentNanoTime()
        OhosTrace.traceSync("ArkUIViewController:eglFinishDraw") {
            if (!onFrameDrawFinished()) {
                invalid = true
                syncSkiaSessionEglReadyFromNative()
                return
            }
        }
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
        updateRootColumnOverflowViewportHeight(height)
    }

    override fun onSurfaceChanged(width: Int, height: Int) {
        super.onSurfaceChanged(width, height)
        updateRootColumnOverflowViewportHeight(height)
    }

    override fun onSurfaceShow() {
        OhosPageLifecycleTrace.onSurfaceShow(id)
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

        syncSkiaSessionEglReadyFromNative()
        frameController?.requireFrameCallback("surface_show")
        // Trigger accessibility sync when surface becomes visible
        messenger.send(COMPOSE_UI_ACCESSIBILITY_REQUEST_SYNC, "")
        // Consume any invalidate that was deferred from onPageShow when EGL wasn't ready yet.
        if (pendingInvalidateOnSurfaceShow) {
            pendingInvalidateOnSurfaceShow = false
        }
        invalidate()
    }

    override fun onSurfaceHide() {
        OhosPageLifecycleTrace.onSurfaceHide(id)
        // Update surface visibility flag only; do not touch isPageVisible.
        isSurfaceShown = false
        lastWindowStageEvent = null
        notifyLifecycleEvent()

        frameController?.setNativeVsyncSuspended(true)
        frameController?.releaseFrameCallback()
        active = false
        kLog.d("VsyncOnDemand[id=$id] reason=surface_hide")
        kLog.d("ArkUIViewController($id) onSurfaceHide active=$active, render=$render")
        // Tab/Swiper may hide surface without onPageHide; page-level hide already scheduled
        // cleanup.
        if (isPageVisible) {
            onHideCleanupOnce()
        }
    }

    private var hideCleanupDone = false
    /**
     * Set by onPageShow when EGL was not ready; consumed by onSurfaceShow to re-issue invalidate.
     */
    private var pendingInvalidateOnSurfaceShow = false

    protected fun onHideCleanupOnce() {
        if (hideCleanupDone || cleanupJob?.isActive == true) {
            return
        }
        // Heavy tier (Skia DirectContext + releaseEGL) is deferred; light surface drop is native
        // OnSurfaceHide.
        kLog.d("ArkUIViewController($id) onHideCleanupOnce, starting 2s delay cleanup job")
        @OptIn(kotlin.native.runtime.NativeRuntimeApi::class)
        kotlin.native.runtime.GC.schedule()
        cleanupJob?.cancel()
        cleanupJob =
            coroutineScope.launch {
                delay(2000L)
                if (!active) {
                    // Per-instance heavy cleanup (Skia DirectContext + releaseEGL) is safe while
                    // peers
                    // are alive: releaseHideCleanup only resets peers when releaseEgl() reports the
                    // shared display was actually terminated, otherwise it does a light cache
                    // refresh
                    // (see SkiaRendererBackendHooksRegistration: sharedDisplayTerminated).
                    // Deferring on
                    // getActiveControllerCount() > 0 blocked reclaim for the common 2-Ability case
                    // (a
                    // visible primary + a hidden secondary) and batched N hide cleanups into the
                    // next
                    // peer destroy, where they ran serially on Konan_main and blew the 6s deadline.
                    kLog.d("ArkUIViewController($id) cleanup job triggered after 2s delay")
                    onHideCleanup()
                } else {
                    kLog.d(
                        "ArkUIViewController($id) cleanup job cancelled because page is active again (active=$active)"
                    )
                }
            }
    }

    open fun onHideCleanup() {
        if (active) {
            kLog.d(
                "ArkUIViewController($id) onHideCleanup: aborting cleanup because controller is active again"
            )
            return
        }
        kLog.d("ArkUIViewController($id) onHideCleanup purge-only")
        // Hide-stage cleanup is purge-only: keep the EGL surface/context alive so ArkUI still
        // dispatches OnSurfaceDestroyedCB. The EGL teardown runs from releaseSurfaceTargetsOnly
        // (after OnSurfaceDestroyedCB) or xcomponent_destroyRender (fallback).
        // mode=both Core registers Skia hooks globally, but Fusion runtime has no Skia
        // DirectContext — drainOhosSurfaceBufferReleases during hide cleanup SIGSEGVs.
        val hook = if (isFusionRenderer()) null else SelfRenderBackendHooks.releaseHideCleanup
        try {
            hook?.invoke(id, null)
            hideCleanupDone = true
        } catch (t: Throwable) {
            kLog.e("ArkUIViewController($id) onHideCleanup failed: ${t.message}", t)
        }
    }

    override fun onFinalize() {
        // napi Finalizer without aboutToDisappear / SurfaceDestroyed: still drop renderMap.
        disposeAnything()
        super.onFinalize()
    }

    override fun onSurfaceDestroyed() {
        super.onSurfaceDestroyed()
        surfaceDestroyedCallbackReceived = true
        // A destroyed surface does not mean the page is gone: dropping the XComponent node is how
        // the app asks ArkUI to reclaim its dmabuf buffers on page hide, and the same controller is
        // rebuilt afterwards. Tearing it down here wiped the ViewModel and composition, leaving the
        // rebuilt node with nothing to draw (white screen on back navigation). Only drop the
        // GPU-side targets; the real dispose still runs from aboutToDisappear / onFinalize.
        releaseSurfaceTargetsOnly()
    }

    /**
     * Releases the EGL surface and the Skia surface targets while keeping this controller, its
     * ViewModel store and its composition alive, so a rebuilt XComponent can render again.
     */
    private fun releaseSurfaceTargetsOnly() {
        val releaseEgl: () -> Boolean = {
            render?.let { androidx_compose_ui_arkui_utils_xcomponent_releaseEGL(it) } ?: false
        }
        try {
            // mode=both Core registers Skia hooks globally, but Fusion runtime has no Skia
            // DirectContext — draining OhosSurfaceBuffer there SIGSEGVs (same as onHideCleanup).
            val hook = if (isFusionRenderer()) null else SelfRenderBackendHooks.releaseHideCleanup
            if (hook != null) {
                hook.invoke(id, releaseEgl)
            } else {
                releaseEgl()
            }
            kLog.i(
                "ArkUIViewController($id) onSurfaceDestroyed: surface targets released, controller kept alive"
            )
        } catch (t: Throwable) {
            kLog.e("ArkUIViewController($id) releaseSurfaceTargetsOnly failed: ${t.message}", t)
        }
    }

    override fun requireFrameCallback() {
        frameController?.requireFrameCallback("external")
    }

    override fun isActive(): Boolean = active

    /** True after [disposeKotlinResourcesOnly] runs once. */
    @kotlin.concurrent.Volatile
    protected var kotlinResourcesDisposed = false

    /** True after [disposeAnything] runs once; a repeated onSurfaceDestroyed is a no-op. */
    @kotlin.concurrent.Volatile
    protected var anythingDisposed = false

    /**
     * Hide-side hard reclaim window (ms). > 0: a page hidden longer than this window gets its
     * native XComponentRender destroyed (releasing dmabuf) even without OnSurfaceDestroyedCB;
     * re-show afterwards re-creates via onSurfaceShow. 0 (default) = disabled. Opt-in by demo.
     */
    @Volatile
    var hideHardReclaimMillis: Long = 0L

    internal val isDisposed: Boolean
        get() = anythingDisposed

    /**
     * Drop only the owned native XComponentRender (or unbind the controller entry when
     * OnSurfaceDestroyedCB already claimed the render). Must run either from OnSurfaceDestroyedCB
     * teardown or after the long disappear fallback window so ArkUI can deliver OnSurfaceDestroyedCB.
     */
    @OptIn(ExperimentalForeignApi::class)
    protected fun destroyOwnedXComponentRenderOnDisappear() {
        val owned = render
        render = null
        if (owned != null) {
            // destroyRender also removes the ArkUIViewController(id) entry when Claim succeeds.
            androidx_compose_ui_arkui_utils_xcomponent_destroyRender(owned)
        }
        if (id.isNotEmpty()) {
            // Always ensure native controllerMap drops [id]: OnSurfaceDestroyedCB may have
            // claimed/deleted [owned] before Kotlin nulled [render], skipping destroyRender's unbind.
            memScoped { androidx_compose_ui_arkui_utils_xcomponent_unbindController(id.cstr.ptr) }
        }
        kLog.d("ArkUIViewController($id) destroyOwnedXComponentRenderOnDisappear")
    }

    /**
     * Release Kotlin / Compose / VSync / DVSync resources immediately on detach without deleting the
     * native XComponentRender, so ArkUI can still deliver OnSurfaceDestroyedCB and reclaim surfaces.
     */
    @OptIn(ExperimentalForeignApi::class, androidx.compose.runtime.InternalComposeApi::class)
    protected open fun disposeKotlinResourcesOnly() {
        if (kotlinResourcesDisposed) return
        kotlinResourcesDisposed = true
        kLog.i("CMP.ControllerRegistry.DisposeKotlin id=$id begin")
        // Lean A: parent teardown sweeps hole-bound nested Compose (stress / nested_scroll)
        // if VIEW_REMOVED / onRelease was skipped (BuilderNode). Idempotent with hole release.
        androidx.compose.ui.interop.InteropEmbeddedComposeRegistry.releaseChildrenOf(id)
        detachRootColumnOverflowReporter()
        active = false
        clearTraceChainsForController(this.id)
        nestedScrollInteropRef?.let { JsEnv.deleteReference(it) }
        nestedScrollInteropRef = null
        // Release any nested-scroll resources before tearing down the rest of the controller.
        // Under fusion + parent-scroll-bridge usage, this releases the retained napi_ref to
        // the ArkTS-side Scroller. No-op when the bridge was never created (skia mode or
        // non-nested-scroll fusion).
        extras[ParentScrollBridgeDisposerKey]?.invoke()
        stableViewModelStore.clear()
        cleanupJob?.cancel()
        cleanupJob = null
        frameController?.dispose()
        frameController = null
        OhosNativeDvsync.releaseForRender(render)
        if (id.isNotEmpty()) {
            memScoped {
                AccessibilityExportTreeBindingManager.unbindAllForComposeId(id)
                SemanticsOwnerListenerImpl.onNodeHandleReleased(id)
                androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle(id.cstr.ptr)
            }
        }
        internalContext = null
        internalUiContext = null
        backRootView?.dispose()
        backRootView = null
        foreRootView?.dispose()
        foreRootView = null
        touchableRootView?.dispose()
        touchableRootView = null
        if (!hideCleanupDone) {
            try {
                onHideCleanup()
            } catch (t: Throwable) {
                kLog.e(
                    "ArkUIViewController($id) disposeKotlin sync onHideCleanup failed: ${t.message}",
                    t,
                )
            }
        }
        env = null
        FoldCreaseManager.remove(this)
        // Receivers installed on this controller's messenger capture it, and plugins may keep the
        // messenger alive past dispose; dropping them stops dispatch into a dead instance.
        messenger.clear()
        unregisterController()
        SelfRenderBackendHooks.disposeControllerSession?.invoke(this.id)
        releaseActiveControllerRef(this)
    }

    internal fun disposeOnFinalize() = disposeAnything()

    @OptIn(ExperimentalForeignApi::class)
    protected open fun disposeAnything() {
        if (anythingDisposed) return
        anythingDisposed = true
        kLog.i("CMP.ControllerRegistry.Dispose id=$id begin")
        disposeKotlinResourcesOnly()
        // Close the Skia DirectContext before dropping the native render: dropping the render
        // destroys the EGL context first, and a DirectContext pointing at a dead EGL context
        // leaks its per-instance GPU resources (GrTexture / GrGLProgram / GrStrikeCache).
        disposeMediator()
        // Controller dispose must also drop/unbind the native render: controllerMap holds a strong
        // ref, so the napi finalizer never runs.
        destroyOwnedXComponentRenderOnDisappear()
    }

    /**
     * Hook for subclasses to release the mediator / close the Skia DirectContext before the
     * native render is dropped (eglDestroyContext). No-op by default for non-Skia backends.
     */
    internal open fun disposeMediator() {}

    /**
     * Classic pop: release Kotlin controller and its composition immediately on detach without
     * deleting the native XComponentRender yet, giving ArkUI time to deliver OnSurfaceDestroyedCB.
     */
    open fun disposeOnDetach() {
        kLog.i("CMP.ControllerRegistry.DisposeOnDetach id=$id")
        disposeKotlinResourcesOnly()
        onKotlinResourcesDisposedOnDetach()
    }

    /**
     * Hook after [disposeOnDetach] released the Kotlin controller/composition. Subclasses use it
     * to schedule the native XComponentRender teardown on a bounded window so that a swallowed
     * OnSurfaceDestroyedCB still releases the render + dmabuf. Default no-op.
     */
    protected open fun onKotlinResourcesDisposedOnDetach() {}

    internal fun prepareDraw(): Boolean =
        if (render == null) false
        else androidx_compose_ui_arkui_utils_xcomponent_prepareDraw(render)

    /**
     * Hide/teardown-only EGL bind for GPU unlock purge + DMA drain. [prepareDraw] returns false
     * after [MarkTeardownPendingForHide]; this still makeCurrents (window surface if alive, else
     * surfaceless) without recreating EGL. Do **not** use for frames.
     */
    internal fun prepareDrawForGpuTeardown(): Boolean {
        val handle = render ?: return false
        if (androidx_compose_ui_arkui_utils_xcomponent_isRenderDestroyed(handle)) {
            return false
        }
        return androidx_compose_ui_arkui_utils_xcomponent_bindForGpuTeardown(handle)
    }

    /** True when this controller's EGL context is current on the calling thread. */
    internal fun isEglCurrent(): Boolean =
        render?.let { androidx_compose_ui_arkui_utils_xcomponent_isEglCurrent(it) } == true

    /**
     * Unbind this controller's EGL context if it is current on the calling thread. Serial→parallel
     * resume must call this on Main before the render thread prepareDraw, otherwise eglMakeCurrent
     * fails with EGL_BAD_ACCESS (context still current on Main).
     */
    internal fun releaseEglCurrent() {
        val r = render ?: return
        androidx_compose_ui_arkui_utils_xcomponent_releaseCurrent(r)
    }

    /**
     * Mirrors native [isEglReady] into [OhosSkiaDirectContextRegistry] without waiting for the
     * first invalid draw frame (which previously left registry false and blocked DMA import).
     */
    internal fun syncSkiaSessionEglReadyFromNative() {
        SelfRenderBackendHooks.syncSkiaSessionEglReadyFromNative?.invoke(id) { isEglReady() }
    }

    /**
     * Skia-only: ensures native EGL is current before Skia `makeFromOhosSurfaceBuffer` import. Used
     * by [androidx.compose.ui.platform.SkiaGlImportSession] via [prepareGlForDmaImport].
     *
     * Falls back to [prepareDrawForGpuTeardown] when [allowTeardownBind] and EGL is no longer
     * drawable: the DMA release-queue drain and the deep GPU purge run on the GL owner *after* hide
     * has released the surface, where [prepareDraw] is false by contract — returning false there
     * made every hide-phase drain a no-op (`withGlOwnerForDmaImport ensureReady failed`, 84/84 in
     * the 20261023 capture). The teardown bind makeCurrents without recreating EGL (surfaceless
     * when the window surface is gone), which is what a drain needs. Import callers keep the strict
     * path: this fallback is never valid for a frame.
     */
    internal fun prepareGlForSkiaImport(allowTeardownBind: Boolean = false): Boolean {
        if (render == null) return false
        if (isEglReady() && prepareDraw()) return true
        if (!allowTeardownBind) return false
        return prepareDrawForGpuTeardown()
    }

    internal fun finishDraw(): Boolean =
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
fun _ArkUIViewController_setId(controllerRef: COpaquePointer, id: String) {
    controllerRef.getController()?.id = id
}

@InternalComposeApi
fun _ArkUIViewController_getId(controllerRef: COpaquePointer): String? =
    controllerRef.getController()?.id

@InternalComposeApi
fun _ArkUIViewController_setEnv(controllerRef: COpaquePointer, env: napi_env) {
    JsEnv.init(env)
    controllerRef.getController()?.env = env

    try {
        // LocaleProvider is not registered yet; refresh via invalidate after setLocale.
        OhosTextPlatformProviderRegistry.registerTextPlatformProvider(
            OhosNapiTextPlatformProvider()
        )
    } catch (e: Exception) {
        // fallback in NativePlatformLocale and NativeStringDelegate
    }
}

@InternalComposeApi
fun _ArkUIViewController_setRendererBackendId(controllerRef: COpaquePointer, backendId: Int) {
    // Global per-process value; controllerRef kept for export API symmetry.
    BasicArkUIViewController.setRendererBackendIdFromNative(backendId)
}

@InternalComposeApi
fun _ArkUIViewController_setContext(controllerRef: COpaquePointer, context: napi_value) {
    val controller = controllerRef.getController() ?: return
    val ctx = ContextImpl(context)
    controller.internalContext = ctx
    if (controller.id.isNotEmpty()) {
        OhosAssetReader.setContext(ctx, controller.id)
    }
}

@InternalComposeApi
fun _ArkUIViewController_setUIContext(controllerRef: COpaquePointer, uiContext: napi_value) {
    controllerRef.getController()?.internalUiContext = UIContextImpl(uiContext)
}

@InternalComposeApi
fun _ArkUIViewController_setMessenger(controllerRef: COpaquePointer, messenger: napi_value) {
    val controller = controllerRef.getController()
    kLog.d("FONT _ArkUIViewController_setMessenger called for controller ${controller?.id}")
    controller?.messenger?.bind(RemoteMessengerImpl(messenger))
    controller?.ensureWindowStageManager()
    controller?.let { AppIconProvider.updateMessenger(it.messenger) }
    controller?.onConfigurationUpdate()
}

@InternalComposeApi
fun _ArkUIViewController_setLocaleAndStringProvider(
    controllerRef: COpaquePointer,
    provider: napi_value,
) {
    JsEnv.registerLocaleAndStringProvider(provider)
    OhosTextPlatformProviderRegistry.getTextPlatformProvider()?.invalidatePlatformCaches()
}

@InternalComposeApi
fun _ArkUIViewController_sendMessage(
    controllerRef: COpaquePointer,
    type: String,
    message: String,
): String? =
    try {
        controllerRef.getLiveController()?.messenger?.handle(type, message)
    } finally {
        // JS APIs like getWindowDecorVisible throw on phones; must not leak pending exceptions to
        // ArkTS.
        clearNapiException()
    }

@InternalComposeApi
fun _ArkUIViewController_setXComponentRender(
    controllerRef: COpaquePointer,
    render: COpaquePointer?,
) {
    controllerRef.getController()?.let {
        it.render = render
    }
}

@InternalComposeApi
fun _ArkUIViewController_getXComponentRender(controllerRef: COpaquePointer): COpaquePointer? =
    controllerRef.getController()?.render

@InternalComposeApi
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
fun _ArkUIViewController_aboutToAppear(controllerRef: COpaquePointer) {
    controllerRef.getController()?.aboutToAppear()
}

@InternalComposeApi
fun _ArkUIViewController_aboutToDisappear(controllerRef: COpaquePointer) {
    val controller = controllerRef.getController()
    val container = controller as? androidx.compose.ui.window.ComposeArkUIViewContainer
    controllerRef.getLiveController()?.aboutToDisappear()
    // Host only invokes this on ArkTS component teardown (MI / router.back / remove Compose).
    // Hide remount must NOT enter here: Ability hide → onPageHide (+ optional onSurfaceDestroyed
    // keepForRemount while surfaceCallbacksClosed=false). ComposeArkUIViewContainer.aboutToDisappear
    // sets surfaceCallbacksClosed=true first, so the gate below is always true for Compose after
    // that call — it documents intent / guards non-Compose controllers, not a hide skip path.
    // Waiting solely for onSurfaceDestroyed/onFinalize previously left +1 ctrl StableRef per
    // instance when those CBs were skipped (kn_root_s / sr_live +2/round for A+B).
    // onSurfaceDestroyed/onFinalize still gate on activeControllerRefs (idempotent).
    val fullTeardown = container == null || container.surfaceCallbacksClosed
    if (!fullTeardown) return
    val wasActive =
        synchronized(activeControllerLock) { activeControllerRefs.remove(controllerRef) }
    if (wasActive) {
        controllerRef.asStableRef<DisposableRef<BasicArkUIViewController>>().dispose()
    }
}

@InternalComposeApi
fun _ArkUIViewController_onPageShow(controllerRef: COpaquePointer) {
    controllerRef.getLiveController()?.onPageShow()
}

@InternalComposeApi
fun _ArkUIViewController_onPageHide(controllerRef: COpaquePointer) {
    controllerRef.getLiveController()?.onPageHide()
}

@InternalComposeApi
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
fun _ArkUIViewController_releaseLifecycleLimit(controllerRef: COpaquePointer, token: Long) {
    controllerRef.getController()?.releaseLifecycleLimitToken(token)
}

@InternalComposeApi
fun _ArkUIViewController_onConfigurationUpdate(controllerRef: COpaquePointer) {
    controllerRef.getLiveController()?.onConfigurationUpdate()
}

@InternalComposeApi
fun _ArkUIViewController_onBackPress(controllerRef: COpaquePointer): Boolean =
    controllerRef.getLiveController()?.onBackPress() ?: false

@InternalComposeApi
fun _ArkUIViewController_disposeOnDetach(controllerRef: COpaquePointer) {
    controllerRef.getController()?.disposeOnDetach()
}

@InternalComposeApi
fun _ArkUIViewController_setHideHardReclaimMillis(controllerRef: COpaquePointer, millis: Long) {
    controllerRef.getController()?.hideHardReclaimMillis = millis
}

@InternalComposeApi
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
                val controller = controllerRef.getController() ?: return@launch
                if (controller.isDisposed) return@launch
                if (controller is ComposeArkUIViewContainer && controller.surfaceCallbacksClosed) {
                    return@launch
                }
                if (xcomponentPtr != null) {
                    val currentRender = controller.render
                    if (
                        currentRender == null ||
                            androidx_compose_ui_arkui_utils_xcomponent_isRenderDestroyed(currentRender)
                    ) {
                        kLog.w(
                            "ArkUIViewController(${controller.id}) _ArkUIViewController_onSurfaceCreated " +
                                "skipped: xcomponent render destroyed (hasRender=${currentRender != null})"
                        )
                        return@launch
                    }
                }
                controller.onSurfaceCreated(xcomponentPtr?.reinterpret(), width, height)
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
fun _ArkUIViewController_onSurfaceShow(controllerRef: COpaquePointer) {
    val controller = controllerRef.getActiveController() ?: return
    controller.hasEverShownSurface = true
    controller.onSurfaceShow()
}

@InternalComposeApi
fun _ArkUIViewController_onSurfaceHide(controllerRef: COpaquePointer) {
    controllerRef.getActiveController()?.onSurfaceHide()
}

@InternalComposeApi
fun _ArkUIViewController_onSurfaceDestroyed(controllerRef: COpaquePointer) {
    // Do not bare-read asStableRef: after aboutToDisappear teardown, onFinalize may already
    // have disposed it and a direct read SIGSEGVs (SEGV_ACCERR). getController() checks
    // activeControllerRefs before touching StableRef.
    val controller = controllerRef.getController()
    try {
        controller?.onSurfaceDestroyed()
    } catch (throwable: Throwable) {
        println(
            "ComposeOHOS ArkUIViewController surfaceDestroyed failed message=${throwable.message}"
        )
        throwable.printStackTrace()
    }
    // Native deletes the XComponentRender after this returns. Null the Kotlin pointer first so a
    // later hide-cleanup does not call releaseEGL on the freed address.
    controller?.render = null
    // Page-hide unmount keeps the Skia scene. Dropping the StableRef here made the remounted
    // XComponent unable to find the composition (white screen on back). Real teardown still
    // disposes the ref: aboutToDisappear sets surfaceCallbacksClosed, Fusion disposes the mediator.
    val container = controller as? androidx.compose.ui.window.ComposeArkUIViewContainer
    val keepForRemount =
        container != null && !container.surfaceCallbacksClosed && container.mediator != null
    if (keepForRemount) {
        kLog.i(
            "ArkUIViewController(${container.id}) onSurfaceDestroyed: controller kept for remount"
        )
        return
    }
    try {
        controller?.disposeOnFinalize()
    } finally {
        val wasActive =
            synchronized(activeControllerLock) { activeControllerRefs.remove(controllerRef) }
        if (wasActive) {
            controllerRef.asStableRef<DisposableRef<BasicArkUIViewController>>().dispose()
        }
    }
}

@InternalComposeApi
fun _ArkUIViewController_onFrame(
    controllerRef: COpaquePointer,
    timestamp: Long,
    targetTimestamp: Long,
) {
    OhosTrace.increaseVsyncId()
    val controller = controllerRef.getController()
    OhosTrace.traceSync("ArkUIViewController:onFrame") {
        OhosTrace.traceValue("compose:vsync:timestamp_nanos", timestamp)
        OhosTrace.traceValue("compose:vsync:target_timestamp_nanos", targetTimestamp)
        OhosTrace.traceSync("ArkUIViewController:frameDispatch") {
            controller?.onFrame(timestamp, targetTimestamp)
        }
    }
}

@InternalComposeApi
fun _ArkUIViewController_onIdle(controllerRef: COpaquePointer, timeLeft: Long) {
    OhosTrace.tracePoint("ArkUIViewController:onIdle")
    OhosTrace.traceValue("compose:frame:time_left_nanos", timeLeft)
    controllerRef.getController()?.onIdle(timeLeft)
}

@InternalComposeApi
fun _ArkUIViewController_draw(controllerRef: COpaquePointer, canvas: napi_value) {
    val controller = controllerRef.getController() ?: return
    FusionRendererNapiBridge.draw(controller, canvas)
}

@InternalComposeApi
fun _ArkUIViewController_getJsNode(controllerRef: COpaquePointer): napi_value? {
    val controller = controllerRef.getController() ?: return null
    return FusionRendererNapiBridge.getJsNode(controller)
}

@InternalComposeApi
fun _ArkUIViewController_onFocusEvent(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onFocusEvent()
}

@InternalComposeApi
fun _ArkUIViewController_onKeyEvent(controllerRef: COpaquePointer) {
    controllerRef.getController()?.onKeyEvent()
}

@InternalComposeApi
fun _ArkUIViewController_dispatchComposeKeyEvent(
    controllerRef: COpaquePointer,
    keyCode: Long,
    nativeAction: Int,
    modifierKeyStates: Long,
): Boolean =
    controllerRef.getController()?.dispatchComposeKeyEvent(keyCode, nativeAction, modifierKeyStates)
        ?: false

@InternalComposeApi
fun _ArkUIViewController_dispatchTouchEvent(
    controllerRef: COpaquePointer,
    nativeTouchEvent: napi_value,
    ignoreInteropView: Boolean,
): Boolean =
    OhosTrace.traceSync("ArkUIViewController:dispatchTouchEvent") {
        controllerRef.getRenderController()?.dispatchTouchEvent(nativeTouchEvent, ignoreInteropView) ?: false
    }

@InternalComposeApi
fun _ArkUIViewController_dispatchComposeMouseEvent(
    controllerRef: COpaquePointer,
    nativeMouseEvent: napi_value,
): Boolean =
    controllerRef.getRenderController()?.dispatchComposeMouseEvent(nativeMouseEvent) ?: false

@InternalComposeApi
fun _ArkUIViewController_dispatchComposePinchEvent(
    controllerRef: COpaquePointer,
    nativePinchEvent: napi_value,
): Boolean =
    controllerRef.getRenderController()?.dispatchComposePinchEvent(nativePinchEvent) ?: false

@InternalComposeApi
fun _ArkUIViewController_dispatchMouseEvent(controllerRef: COpaquePointer) {
    controllerRef.getRenderController()?.dispatchMouseEvent()
}

@InternalComposeApi
fun _ArkUIViewController_dispatchHoverEvent(controllerRef: COpaquePointer) {
    controllerRef.getRenderController()?.dispatchHoverEvent()
}

@InternalComposeApi
fun _ArkUIViewController_keyboardWillShow(controllerRef: COpaquePointer, keyboardHeight: Float) {
    val controller = controllerRef.getLiveController() ?: return
    val controllerId = controller.id
    if (controllerId != null) {
        val oldToken =
            synchronized(syncRefreshTraceLock) { keyboardTraceChains.remove(controllerId) }
        if (oldToken != null) {
            OhosTrace.endChain(oldToken)
        }
        val token = OhosTrace.beginChain("compose:text_input:ime_visibility_lifecycle")
        synchronized(syncRefreshTraceLock) { keyboardTraceChains[controllerId] = token }
    }
    OhosTrace.traceValue("compose:text_input:ime_height", keyboardHeight.toLong())
    controller.keyboardWillShow(keyboardHeight)
}

@InternalComposeApi
fun _ArkUIViewController_keyboardWillHide(controllerRef: COpaquePointer) {
    val controller = controllerRef.getLiveController() ?: return
    val controllerId = controller.id
    if (controllerId != null) {
        val token = synchronized(syncRefreshTraceLock) { keyboardTraceChains.remove(controllerId) }
        if (token != null) {
            OhosTrace.endChain(token)
        }
    }
    controller.keyboardWillHide()
}

@InternalComposeApi
fun _ArkUIViewController_requestSyncRefresh(controllerRef: COpaquePointer): Int {
    var refreshId = -1
    OhosTrace.traceSync("ArkUIViewController:requestSyncRefresh") {
        val controller = controllerRef.getController()
        refreshId = controller?.requestSyncRefresh() ?: -1
        val controllerId = controller?.id
        if (refreshId >= 0 && controllerId != null) {
            val token = OhosTrace.beginChain("ArkUIViewController:syncRefreshLifecycle")
            synchronized(syncRefreshTraceLock) {
                syncRefreshTraceChains[syncRefreshTraceKey(controllerId, refreshId)] = token
            }
        }
    }
    return refreshId
}

@InternalComposeApi
fun _ArkUIViewController_cancelSyncRefresh(controllerRef: COpaquePointer, refreshId: Int) {
    OhosTrace.traceSync("ArkUIViewController:cancelSyncRefresh") {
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
fun _ArkUIViewController_onFinalize(controllerRef: COpaquePointer) {
    val controller = controllerRef.getController()
    controller?.onFinalize()
    controller?.unregisterController()
    // Release StableRef's reference to DisposableRef.
    val wasActive =
        synchronized(activeControllerLock) { activeControllerRefs.remove(controllerRef) }
    if (wasActive) {
        controllerRef.asStableRef<DisposableRef<BasicArkUIViewController>>().dispose()
    }
}

/**
 * Provider for the global ArkTS pixel ratio (vp2px(1.0)). Registered by the Fusion source set
 * (FusionRendererRegistration) via `ArkTsContext.Ratio`. Null in Skia-only builds where the Fusion
 * KLIB (which provides ArkTsContext) is not linked — the caller falls back to 1f.
 */
var arkTsRatioProvider: (() -> Float)? = null

/**
 * Called from ArkTS FusionRendererCompose.aboutToAppear() to initialize FusionRenderer-specific
 * resources. Defers renderNode + frameMgr creation to the framework side so the developer doesn't
 * need to pass them.
 */
@InternalComposeApi
fun _ArkUIViewController_initFusionRendererNodeImpl(
    controllerRef: COpaquePointer,
    enableCApi: Boolean,
    rootContent: napi_value?,
    frameMgr: napi_value?,
    isPreCompose: Boolean,
) {
    val controller = controllerRef.getController() ?: return
    (controller as? ComposeArkUIViewContainer)?.let { container ->
        container.initLtpoFrameRateController(frameMgr)
        // skipNextInvalidate suppresses the first setSize/surface invalidate that would otherwise
        // fire when the preheat onSurfaceChanged runs. Scope it to the PreCompose path
        // (isPreCompose=true); normal Fusion mount (isPreCompose=false) must NOT skip, or it
        // loses a needed first-frame refresh.
        if (isPreCompose) {
            container.skipNextInvalidate = true
        }
    }
    // LTPO-only path (rootContent == null, called from SkiaRenderCompose via
    // initLtpoFrameRateController): return early — no preset density needed, and avoids
    // invoking arkTsRatioProvider (which accesses ArkTsContext, a Fusion KLIB type not
    // available in Skia-only builds).
    if (rootContent == null) {
        return
    }
    // Full Fusion path: set preset density from the global ratio.
    val ratio = arkTsRatioProvider?.invoke() ?: 1f
    if (controller.presetDensityValue == null && ratio > 1f) {
        controller.presetDensityValue = ratio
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
fun _InitJsRenderNodeContext(
    env: napi_env,
    nodeConstructor: napi_value,
    statusModifyConstructor: napi_value,
    ratio: Double,
    fixed: Boolean,
) {
    JsRenderNodeBridge.tryInit(env, nodeConstructor, statusModifyConstructor, ratio, fixed)
}

/** Kotlin to ArkTS: ask Accessibility Kit to re-read the extension list
 * and send `compose.ui:Accessibility.setEnabled` back. */
internal const val COMPOSE_UI_ACCESSIBILITY_REQUEST_SYNC = "compose.ui:Accessibility.requestSync"

/** ArkTS to Kotlin: the XComponent or Fusion root FrameNode is the ExportTree bind owner.
 * Retry binds that are still waiting. */
internal const val COMPOSE_UI_ACCESSIBILITY_OWNER_FRAME_NODE_READY =
    "compose.ui:Accessibility.ownerFrameNodeReady"
internal const val COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED =
    "compose.ui:Accessibility.notifyPageChanged"

/** ArkTS to Kotlin: clear focus before the clipboard-read permission dialog,
 * so the IME does not stick after that dialog. */
internal const val COMPOSE_UI_IME_PROACTIVE_CLEAR_FOCUS_BEFORE_PASTEBOARD_PERMISSION =
    "compose.ui:Ime.proactiveClearFocusBeforePasteboardPermission"

/** ArkTS payload: legacy `true`/`false`, or the newer `enabled;extensionCount;source` (source such as appear or foreground). */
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
internal inline fun BasicArkUIViewController.createControllerRef(): COpaquePointer {
    val ref = StableRef.create(DisposableRef(this)).asCPointer()
    synchronized(activeControllerLock) { activeControllerRefs.add(ref) }
    return ref
}

internal inline fun BasicArkUIViewController.createControllerNapiValue(env: napi_env): napi_value =
    androidx_compose_ui_arkui_utils_wrapped(env, createControllerRef()) as napi_value

// Get Controller from Stable<DisposableRef<BasicArkUIViewController>>.
// Internal (not private) so the @CName shim file `ArkUIViewControllerNestedScrollBridge.kt`
// in the same package can also unwrap NAPI controller pointers.
internal fun COpaquePointer.getController(): BasicArkUIViewController? =
    synchronized(activeControllerLock) {
        if (activeControllerRefs.contains(this)) {
            asStableRef<DisposableRef<BasicArkUIViewController>>().get().get()
        } else {
            null
        }
    }

@OptIn(ExperimentalForeignApi::class)
private fun releaseActiveControllerRef(controller: BasicArkUIViewController) {
    val refToDispose = synchronized(activeControllerLock) {
        val it = activeControllerRefs.iterator()
        var found: COpaquePointer? = null
        while (it.hasNext()) {
            val ptr = it.next()
            val target = ptr.asStableRef<DisposableRef<BasicArkUIViewController>>().get().get()
            if (target === controller) {
                it.remove()
                found = ptr
                break
            }
        }
        found
    }
    refToDispose?.asStableRef<DisposableRef<BasicArkUIViewController>>()?.dispose()
}

// Context-only entries (messaging, page lifecycle, keyboard, configuration).
private fun COpaquePointer.getLiveController(): BasicArkUIViewController? =
    getController()?.takeIf { !it.lifecycleDestroyed && it.internalContext != null }

// Render-only entries (input dispatch, hover).
private fun COpaquePointer.getRenderController(): BasicArkUIViewController? =
    getController()?.takeIf { !it.lifecycleDestroyed && it.env != null }

// Entries needing both a live context and a render env (surface show/hide).
private fun COpaquePointer.getActiveController(): BasicArkUIViewController? =
    getController()?.takeIf { !it.lifecycleDestroyed && it.internalContext != null && it.env != null }
