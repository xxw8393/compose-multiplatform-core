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
    androidx.compose.ui.ExperimentalTencentComposeUiApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
)

package androidx.compose.ui.window

import kotlinx.coroutines.launch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LocalBusinessFrameRateVoteController
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.COMPOSE_UI_IME_PROACTIVE_CLEAR_FOCUS_BEFORE_PASTEBOARD_PERMISSION
import androidx.compose.ui.arkui.OhosComposeControllerIdAllocator
import androidx.compose.ui.arkui.backhandler.OhosBackHandlerDispatcherProviderImpl
import androidx.compose.ui.arkui.density.DensityManager
import androidx.compose.ui.arkui.device.DeviceInfoManager
import androidx.compose.ui.arkui.device.LocalDeviceInfoManager
import androidx.compose.ui.arkui.mediaquery.LocalMediaQueryManager
import androidx.compose.ui.arkui.mediaquery.MediaQueryManager
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_getHarmonyApiVersion
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_isRenderDestroyed
import androidx.compose.ui.asComposeSystemTheme
import androidx.compose.ui.backhandler.PlatformBackHandlerDispatcherProviderRegistry
import androidx.compose.ui.extention.DelicateComposeApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosLayerSnapshotCache
import androidx.compose.ui.graphics.layer.OhosOffscreenGlobalCache
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HarmonyOSHapticFeedback
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.ohosNativeKeyParamsToComposeKeyEvent
import androidx.compose.ui.input.pointer.OhosInputCoexistence
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputCoexistenceFlags
import androidx.compose.ui.interop.ArkUIInteropContext
import androidx.compose.ui.interop.LocalArkUIInteropContext
import androidx.compose.ui.interop.LocalBackInteropContainer
import androidx.compose.ui.interop.LocalForeInteropContainer
import androidx.compose.ui.interop.LocalTouchableInteropContainer
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.node.TrackInteropContainer
import androidx.compose.ui.ohos.OhosFontWeightScaleBridge
import androidx.compose.ui.platform.ChoreographerManager
import androidx.compose.ui.platform.ContentBindingStrategy
import androidx.compose.ui.platform.DrawPipeline
import androidx.compose.ui.platform.FrameDispatcher
import androidx.compose.ui.platform.FrameMetricsTraceEffect
import androidx.compose.ui.platform.FramePipelineMetrics
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.InputStrategy
import androidx.compose.ui.platform.InterfaceOrientation
import androidx.compose.ui.platform.InteropContentWrappingDelegate
import androidx.compose.ui.platform.LocalApiVersion
import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInterfaceOrientation
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLayoutMargins
import androidx.compose.ui.platform.LocalNapiEnv
import androidx.compose.ui.platform.OhosDisposableCoordinator
import androidx.compose.ui.platform.TeardownOrder
import androidx.compose.ui.platform.LocalOhosComposeControllerId
import androidx.compose.ui.platform.LocalOhosSkiaDirectContext
import androidx.compose.ui.platform.LocalOhosSkiaDirectContextGeneration
import androidx.compose.ui.platform.LocalPlatformInsetsHolder
import androidx.compose.ui.platform.LocalSafeArea
import androidx.compose.ui.platform.LocalSemanticsOwner
import androidx.compose.ui.platform.LocalUIContext
import androidx.compose.ui.platform.LocalViewModelStoreOwner
import androidx.compose.ui.platform.LtpoControllerRegistry
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.OhosBusinessFrameRateVoteController
import androidx.compose.ui.platform.OhosFontGlyphPrewarm
import androidx.compose.ui.platform.OhosFrameRateSink
import androidx.compose.ui.platform.OhosImageMemoryPolicy
import androidx.compose.ui.platform.OhosLtpoAnimationAggregator
import androidx.compose.ui.platform.OhosLtpoDiagnostics
import androidx.compose.ui.platform.OhosLtpoFrameRateController
import androidx.compose.ui.platform.OhosLtpoReportingContext
import androidx.compose.ui.platform.OhosMemoryBudget
import androidx.compose.ui.platform.OhosRouteMemoryObserver
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.platform.OhosSkiaMemoryTrim
import androidx.compose.ui.platform.OhosTextSkiaReloadScheduler
import androidx.compose.ui.platform.OhosTouchFrameRateVoteController
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformInsetsHolder
import androidx.compose.ui.platform.PlatformWindowContext
import androidx.compose.ui.platform.ProvideRendererLocals
import androidx.compose.ui.platform.SelfRenderBackendHooks
import androidx.compose.ui.platform.SurfaceLifecycleHandler
import androidx.compose.ui.platform.accessibility.AccessibilityExportTreeBindingManager
import androidx.compose.ui.platform.accessibility.FrameNodeAccessibilityProviderHost
import androidx.compose.ui.platform.accessibility.OHNativeXComponent
import androidx.compose.ui.platform.accessibility.XComponentAccessibilityProviderHost
import androidx.compose.ui.platform.asOhosLtpoFrameRateController
import androidx.compose.ui.platform.createContentBindingStrategy
import androidx.compose.ui.platform.createDrawPipeline
import androidx.compose.ui.platform.createFrameDispatcher
import androidx.compose.ui.platform.createInputStrategy
import androidx.compose.ui.platform.createInteropContentWrappingDelegate
import androidx.compose.ui.platform.createMediatorRenderDelegateFactory
import androidx.compose.ui.platform.createSurfaceLifecycleHandler
import androidx.compose.ui.platform.ensureStrategiesInitialized
import androidx.compose.ui.platform.installOhosLtpoHybridRouting
import androidx.compose.ui.platform.shouldScheduleTextSkiaReloadAfterConfigurationSoftClear
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.platform.textinput.SystemBackImeInterceptor
import androidx.compose.ui.res.OhosDeferredNoCopySkiaImageRelease
import androidx.compose.ui.res.internal.OhosAssetReader
import androidx.compose.ui.scene.BaseComposeScene
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.scene.ComposeSceneLayer
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.scene.hasInvalidations
import androidx.compose.ui.scene.PlatformLayersComposeScene
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.platform.OhosAppLocaleHolder
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.round
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.coroutines.CoroutineContext
import kotlinx.cinterop.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.SystemTheme as SkikoSystemTheme
import org.jetbrains.skiko.currentNanoTime
import org.jetbrains.skiko.currentSystemTheme
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkUI.OH_DisplayManager.DISPLAY_MANAGER_OK
import platform.ArkUI.OH_DisplayManager.OH_NativeDisplayManager_GetDefaultDisplayOrientation

/** Compile-time switch for rotation/a11y-bounds diagnostics under tag `CMP.RotateA11y`. */
internal const val OHOS_ROTATION_A11Y_DIAG_ENABLED: Boolean = false

internal inline fun rotationA11yDiagLog(message: () -> String) {
    if (OHOS_ROTATION_A11Y_DIAG_ENABLED) {
        androidx.compose.ui.graphics.kLog.d("CMP.RotateA11y", message())
    }
}

internal inline fun rotationA11yDiagWarn(message: () -> String) {
    if (OHOS_ROTATION_A11Y_DIAG_ENABLED) {
        androidx.compose.ui.graphics.kLog.w("CMP.RotateA11y", message())
    }
}

private val coroutineDispatcher = Dispatchers.Main

@OptIn(InternalComposeApi::class, InternalComposeUiApi::class, ExperimentalComposeApi::class)
internal class ComposeArkUIViewContainer(
    private val configuration: ComposeArkUIViewControllerConfiguration,
    private val content: @Composable () -> Unit,
) : BasicArkUIViewController(coroutineDispatcher) {

    init {
        // Multi-input coexistence (mouse hover alive during touch) is a platform opt-in: the
        // framework default is off (upstream behavior on every platform), OHOS turns it on here
        // at container init, before any pointer event can be dispatched. Apps can flip the
        // default via OhosInputCoexistence before creating the first view; not a runtime toggle.
        PointerInputCoexistenceFlags.isHoverTouchCoexistenceEnabled =
            OhosInputCoexistence.isHoverTouchCoexistenceEnabled
        messenger.onReceive(COMPOSE_UI_IME_PROACTIVE_CLEAR_FOCUS_BEFORE_PASTEBOARD_PERMISSION) { _
            ->
            val focusManager = mediator?.scene?.focusManager
            if (focusManager != null) {
                focusManager.clearFocus(force = true)
            } else {
                androidx.compose.ui.graphics.kLog.w(
                    "ComposeArkUIViewContainer",
                    "proactiveClearFocus: mediator not ready id=$id",
                )
            }
            ""
        }
        // Mouse hot-unplug: no OS pointer event exists for a disappearing cursor, so hovered
        // nodes would stay stuck; synthesize a "cursor left the window" move to reset hover.
        // '0' = mouse gone; '1' = re-plug, stop dropping mouse events.
        messenger.onReceive("compose.ui:Mouse.presence") { message ->
            when (message) {
                "0" -> mediator?.onMouseDeviceRemoved()
                "1" -> mediator?.onMouseDeviceRestored()
            }
            ""
        }
    }

    private val systemBackImeInterceptor =
        SystemBackImeInterceptor(
            hasActiveSession = InputMethodManager::hasActiveSession,
            hideSoftKeyboard = InputMethodManager::hideSoftKeyboard,
        )

    internal val harmonyApiVersion: Int = androidx_compose_ui_arkui_utils_getHarmonyApiVersion()

    // Render Backend Isolation State
    // Backend-specific context shared by strategies belonging to the active renderer backend.
    // Accessed from backend source sets through typed casts.
    internal var rendererBackendContext: Any? = null
    internal var fusionRendererInvalid = false
    internal var fusionRendererPendingOnIdle = false
    internal var fusionRendererVsyncTimeStamp: Long = 0L
    internal var fusionRendererRawVsyncTimeStamp: Long = 0L
    internal var skipNextInvalidate: Boolean = false

    private fun resetFusionRendererFrameState(reason: String) {
        if (fusionRendererInvalid || fusionRendererPendingOnIdle) {
            androidx.compose.ui.graphics.kLog.d(
                "FusionRendererFrameState reset reason=$reason " +
                    "invalid=$fusionRendererInvalid pendingOnIdle=$fusionRendererPendingOnIdle"
            )
        }
        fusionRendererInvalid = false
        fusionRendererPendingOnIdle = false
    }

    private var ltpoFrameRateController: OhosLtpoFrameRateController? = null
    private var ltpoPageVisible = true
    private var ltpoSurfaceVisible = true
    private var ltpoDisposed = false
    private val ltpoScope = CoroutineScope(SupervisorJob() + MainDispatcherFactory.getDispatcher())
    private val touchFrameRateVoteController = OhosTouchFrameRateVoteController(
        nowMillis = { currentNanoTime() / 1_000_000L },
        schedule = { delayMillis, callback ->
            val job = ltpoScope.launch { delay(delayMillis); callback() }
            val cancel: () -> Unit = { job.cancel() }
            cancel
        },
        onVoteChanged = { ltpoFrameRateController?.voteTouchFrameRate(it) },
    )

    internal override fun onRenderRequest() {
        touchFrameRateVoteController.onRenderRequest()
    }

    private fun hasPendingLtpoRenderRequest(): Boolean {
        val pendingFrame =
            if (rendererBackendIdExplicitlySet) {
                frameDispatcher.hasPendingRenderRequest()
            } else {
                hasPendingRenderRequest()
            }
        // Pending backend requests include invalidations from animations awaiting the next frame.
        if (OhosLtpoDiagnostics.TRACE_ENABLED) {
            OhosTrace.traceValue("compose:ltpo:pending_frame", if (pendingFrame) 1L else 0L)
            OhosTrace.traceValue(
                "compose:ltpo:pending_scene_work",
                if (mediator?.scene?.hasInvalidations() == true) 1L else 0L,
            )
        }
        return pendingFrame
    }

    private fun updateLtpoHostActive() {
        val active = ltpoPageVisible && ltpoSurfaceVisible && !ltpoDisposed
        // Close the submission gate before clearing individual votes.
        if (!active) ltpoFrameRateController?.setHostActive(false)
        touchFrameRateVoteController.setHostActive(active)
        businessFrameRateVoteController.setActive(active)
        if (active) ltpoFrameRateController?.setHostActive(true)
    }
    private val frameRateSink =
        object : OhosFrameRateSink {
            override fun onTouchActive(active: Boolean) {
                touchFrameRateVoteController.onTouchActive(active, hasPendingLtpoRenderRequest())
            }

            override fun onTranslateVelocity(pxPerSecond: Float, densityScale: Float) {
                val frameRateController = ltpoFrameRateController
                if (!rendererBackendIdExplicitlySet || frameRateController == null) {
                    return
                }
                if (OhosLtpoDiagnostics.LOG_ENABLED) {
                    androidx.compose.ui.graphics.kLog.i(
                        "CMP_LTPO frameRateSink.onTranslateVelocity pxPerSecond=$pxPerSecond",
                        "densityScale=$densityScale id=$id",
                    )
                }
                if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                    OhosTrace.traceSync("compose:ltpo:translate_vote") {
                        OhosTrace.traceValue("compose:ltpo:px_per_second", pxPerSecond.toLong())
                        OhosTrace.traceValue(
                            "compose:ltpo:density_scale_permille",
                            (densityScale * 1000f).toLong(),
                        )
                        frameRateController.voteTranslateVelocity(pxPerSecond, densityScale)
                    }
                } else {
                    frameRateController.voteTranslateVelocity(pxPerSecond, densityScale)
                }
            }

            override fun onAnimateFrameRate(frameRate: Int) {
                val frameRateController = ltpoFrameRateController
                if (!rendererBackendIdExplicitlySet || frameRateController == null) {
                    return
                }
                if (OhosLtpoDiagnostics.LOG_ENABLED) {
                    androidx.compose.ui.graphics.kLog.i(
                        "CMP_LTPO_ANIM frameRateSink.onAnimateFrameRate fps=$frameRate",
                        "id=$id",
                    )
                }
                if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                    OhosTrace.traceSync("compose:ltpo:animate_vote") {
                        OhosTrace.traceValue("compose:ltpo:frame_rate_fps", frameRate.toLong())
                        frameRateController.voteAnimateFrameRate(frameRate)
                    }
                } else {
                    frameRateController.voteAnimateFrameRate(frameRate)
                }
            }

            override fun onBusinessFrameRate(frameRate: Int) {
                val frameRateController = ltpoFrameRateController
                if (!rendererBackendIdExplicitlySet || frameRateController == null) return
                frameRateController.voteBusinessFrameRate(frameRate)
            }
        }

    internal val businessFrameRateVoteController = OhosBusinessFrameRateVoteController(
        onFrameRateChanged = frameRateSink::onBusinessFrameRate,
    )

    private var onRotationChangedDisposable: (() -> Unit)? = null
    private var onFoldDisplayModeChangedDisposable: (() -> Unit)? = null
    private var onWindowStageEventDisposable: (() -> Unit)? = null

    internal lateinit var ltpoReportingContext: OhosLtpoReportingContext
        private set

    init {
        val requestedControllerId =
            configuration.id.ifBlank {
                OhosComposeControllerIdAllocator.allocateAutoControllerId().also { allocatedId ->
                    androidx.compose.ui.graphics.kLog.d(
                        "ComposeArkUIViewContainer: auto-allocated controller id=$allocatedId"
                    )
                }
            }
        id = requestedControllerId
        configuration.id = id
        ltpoReportingContext =
            OhosLtpoReportingContext(
                controllerId = id,
                onTranslateVelocity = frameRateSink::onTranslateVelocity,
                densityScale = { density },
                animationAggregator =
                    OhosLtpoAnimationAggregator(
                        onAnimateFrameRate = frameRateSink::onAnimateFrameRate,
                        densityScale = { density },
                    ),
            )
        registerLtpoHybridRouting()
        onRotationChangedDisposable =
            windowStageManager.onRotationChanged { orientation ->
                updateInterfaceOrientationState()
                frameDispatcher.onInterfaceOrientationChanged()
                // Lightweight: only refresh accessibility focus coordinates after rotation
                // This avoids the heavy onConfigurationUpdate() flow which clears all caches
                androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
                    .ArkUIXComponentAccessibility
                    .onOrientationChangedGlobally(orientation)
                androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
                    .onDisplayGeometryChanged("rotation:$orientation")
            }
        onFoldDisplayModeChangedDisposable =
            windowStageManager.onFoldDisplayModeChanged {
                updateInterfaceOrientationState()
                androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
                    .onDisplayGeometryChanged("foldDisplayMode")
            }
        // Lock-screen / background return: attach only after ACTIVE (onPageShow is too early →
        // 12800003).
        onWindowStageEventDisposable =
            windowStageManager.onWindowStageEvent { event ->
                if (event == androidx.compose.ui.arkui.window.WindowStageEvent.ACTIVE) {
                    androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
                        .onDisplayGeometryChanged("windowStage:ACTIVE")
                }
            }
        ensureOffscreenLayerCacheInstalled()
    }

    /**
     * (Re)install after [aboutToDisappear] release or when skia hook was not ready at first init.
     */
    private fun ensureOffscreenLayerCacheInstalled() {
        ensureStrategiesInitialized()
        val hook = SelfRenderBackendHooks.installOffscreenLayerCacheIfNeeded
        if (hook != null) {
            hook(
                configuration.offscreenCacheEnabled,
                configuration.resolvedOffscreenSnapshotBudgetBytes(),
            )
        } else if (configuration.offscreenCacheEnabled) {
            androidx.compose.ui.graphics.kLog.w(
                "LayerSnapshotCache:",
                "install skipped (no skia backend hook; rebuild libkn with skia backend)",
            )
        }
    }

    internal var nativeSurfaceHasBeenDestroyed = false
    internal var surfaceCallbacksClosed = false

    internal val frameMetricsAutoTraceEnabled: Boolean
        get() = configuration.enableFrameMetricsAutoTrace

    internal val skiaParallelRendering: Boolean
        get() = configuration.skiaParallelRendering

    internal val frameMetricsUploader
        get() = configuration.frameMetricsUploader

    internal val frameMetricsSampling
        get() = configuration.frameMetricsSampling

    internal val frameMetricsSlowFrameThresholdMode
        get() = configuration.frameMetricsSlowFrameThresholdMode

    internal val frameMetricsTraceName: String
        get() = "${configuration.frameMetricsTraceNamePrefix}:${id.ifBlank { "unknown" }}"

    internal val frameMetricsCustomAttributes: Map<String, String>
        get() = configuration.frameMetricsCustomAttributesProvider()

    internal val frameMetricsPerformanceRadarOnDropped: Boolean
        get() = configuration.enableFrameMetricsPerformanceRadarOnDropped

    internal val frameMetricsComposePhaseWithAutoTrace: Boolean
        get() = configuration.enableComposePhaseMetricsWithAutoTrace

    internal val windowContext = PlatformWindowContext().apply { setWindowFocused(true) }
    internal val popupHostBoundsInWindow: IntRect?
        get() = if (configuration.platformLayers) null else windowContext.hostBoundsInWindow

    init {
        messenger.onReceive("compose.ui:WindowSize.update") { message ->
            val dimensions = message.split(",")
            val width = dimensions.getOrNull(0)?.toIntOrNull()
            val height = dimensions.getOrNull(1)?.toIntOrNull()
            if (
                !surfaceCallbacksClosed &&
                    dimensions.size == 2 &&
                    width != null &&
                    height != null &&
                    width > 0 &&
                    height > 0
            ) {
                windowContext.windowSize = IntSize(width, height)
            }
            ""
        }
    }

    internal val interopContext: ArkUIInteropContext by lazy {
        ArkUIInteropContext(requestRedraw = { invalidate() })
    }

    internal var mediator: ComposeSceneMediator? = null
    internal val surfaceHandler: SurfaceLifecycleHandler by lazy {
        createSurfaceLifecycleHandler(this)
    }
    internal val frameDispatcher: FrameDispatcher by lazy { createFrameDispatcher(this) }
    internal val drawPipeline: DrawPipeline by lazy { createDrawPipeline(this) }
    internal val inputStrategy: InputStrategy by lazy { createInputStrategy(this) }
    internal val contentBinding: ContentBindingStrategy by lazy { createContentBindingStrategy() }
    internal val interopWrapping: InteropContentWrappingDelegate by lazy {
        createInteropContentWrappingDelegate(this)
    }

    internal val interfaceOrientationState: MutableState<InterfaceOrientation> =
        mutableStateOf(currentInterfaceOrientation ?: InterfaceOrientation.Portrait)
    internal val systemThemeState: MutableState<SkikoSystemTheme> =
        mutableStateOf(SkikoSystemTheme.UNKNOWN)
    internal val fontWeightScaleState: MutableState<Float> = mutableStateOf(1.0f)
    /** Drives [LocalDensity] recomposition when display size / font scale changes at runtime. */
    internal val composeDensityState: MutableState<Density> = mutableStateOf(Density(1f, 1f))

    internal fun syncComposeDensityState() {
        val newDensity = Density(density, fontScale)
        if (composeDensityState.value != newDensity) {
            composeDensityState.value = newDensity
            androidx.compose.ui.graphics.kLog.d(
                "FONT ComposeArkUIViewContainer syncComposeDensityState density=${newDensity.density}, fontScale=${newDensity.fontScale}"
            )
        }
        mediator?.scene?.density = newDensity
    }

    internal val hapticFeedback: HapticFeedback by lazy { HarmonyOSHapticFeedback(messenger) }

    // Instance-based font settings for multi-window isolation

    internal fun currentSemanticsOwner() = mediator?.currentSemanticsOwner()

    // One private FontCache/Resolver per controller. Config / TextSkiaReload / epoch clear layout
    // only — never createFontFamilyResolver again (M×C). Dispose closes FontCollection.
    internal var fontFamilyResolver: FontFamily.Resolver by
        mutableStateOf(createFontFamilyResolver())
        private set

    /**
     * Rare replace (tests / non-Skia). Skia [ProvideSkiaCompositionLocals] only **reads** this
     * field and must not allocate a second FontCache on epoch/locale/weight.
     */
    internal fun adoptSkiaFontFamilyResolver(resolver: FontFamily.Resolver) {
        fontFamilyResolver = resolver
    }

    /** True when Skia [ProvideSkiaCompositionLocals] overrides [LocalFontFamilyResolver]. */
    private fun skiaOwnsFontFamilyResolver(): Boolean = frameDispatcher.requiresPostDrawFlush()

    /**
     * Config arrived while page inactive; apply visuals on next [onPageShow] instead of
     * invalidating in background.
     */
    private var configurationUpdateDeferred = false

    override fun onConfigurationUpdate() {
        super.onConfigurationUpdate()
        androidx.compose.ui.graphics.kLog.d(
            "ComposeA11y ComposeArkUIViewContainer onConfigurationUpdate"
        )
        if (internalContext == null || internalUiContext == null) {
            configurationUpdateDeferred = true
            androidx.compose.ui.graphics.kLog.d(
                "ComposeArkUIViewContainer onConfigurationUpdate deferred (context not initialized id=$id)"
            )
            return
        }
        if (!isActive()) {
            configurationUpdateDeferred = true
            androidx.compose.ui.graphics.kLog.d(
                "ComposeArkUIViewContainer onConfigurationUpdate deferred (inactive id=$id)"
            )
            // Refresh Kotlin density cache only; SurfaceLifecycleHandler applies native sync
            // when the page becomes active (applyPending / onConfigurationUpdate).
            syncComposeDensityState()
            // Only an actual color change grants the Fusion strategy a bounded render request.
            // Keep the page inactive and keep deferred recovery for page show / failed draws.
            val themeChanged = syncSystemThemeState()
            if (
                themeChanged &&
                    rendererBackendIdExplicitlySet &&
                    frameDispatcher.requestHiddenConfigurationRefresh()
            ) {
                applyConfigurationUpdateVisuals()
            }
            return
        }
        if (shouldDeferConfigurationUntilSkiaGpuReady()) {
            configurationUpdateDeferred = true
            androidx.compose.ui.graphics.kLog.d(
                "ComposeArkUIViewContainer onConfigurationUpdate deferred (skia gpu not ready id=$id)"
            )
            return
        }
        applyConfigurationUpdateVisuals()
    }

    override fun onCoordinateOffsetsChanged(positionInWindow: Offset, positionOnScreen: Offset) {
        if (surfaceCallbacksClosed) return
        if (windowContext.setCoordinateOffsets(positionInWindow, positionOnScreen)) {
            mediator?.onCoordinateOffsetsChanged()
        }
    }

    override fun onCoordinateOffsetsCleared() {
        if (windowContext.clearCoordinateOffsets()) {
            mediator?.onCoordinateOffsetsChanged()
        }
    }

    private fun refreshWindowInsetsAfterDensityChange() {
        if (internalContext == null || internalUiContext == null) {
            androidx.compose.ui.graphics.kLog.d(
                "ComposeArkUIViewContainer refreshWindowInsetsAfterDensityChange skipped (context not initialized id=$id)"
            )
            return
        }
        insetsHolder.refreshAfterDensityChange()
        windowDecorManager.refreshCurrentWindowState()
    }

    private fun clearLayerSnapshotCacheForDensityChange() {
        (LayerSnapshotCacheHolder.cache as? OhosLayerSnapshotCache)?.clearAll()
    }

    private fun applyConfigurationUpdateVisuals() {
        // Clear the preheat preset only if the real (messenger-backed) density now differs from
        // it. On a standard device (preset == real) this is a no-op -> no density change -> no
        // recompose. On a display change / split-screen (preset != real) the stale preset is
        // cleared so controller.density returns the real value and the density change is detected.
        clearPresetDensityIfStale()

        val prevDensity = composeDensityState.value
        val newDensity = Density(this.density, this.fontScale)
        val densityChanged = prevDensity != newDensity

        val prevFontWeightScale = fontWeightScaleState.value
        val newFontWeightScale = this.fontWeightScale
        val fontWeightScaleChanged = prevFontWeightScale != newFontWeightScale

        clearLayerSnapshotCacheForDensityChange()
        syncComposeDensityState()
        // VP-based window values need a new pixel conversion only when physical density changes.
        if (prevDensity.density != newDensity.density) {
            refreshWindowInsetsAfterDensityChange()
        }
        surfaceHandler.applyPendingSurfaceChangeIfNeeded()

        // Per-field independent detection: density, font-weight, locale, theme are each judged on
        // its own — none gated on another. A locale-only or theme-only or font-weight-only change
        // (density / fontScale unchanged) still propagates instead of being suppressed by a shared
        // densityChanged switch.
        if (fontWeightScaleChanged) {
            fontWeightScaleState.value = newFontWeightScale
            OhosFontWeightScaleBridge.update(id, newFontWeightScale, refreshTextLayout = true)
        }
        val prevLayoutDirection = layoutDirection
        val localeChanged = syncLocaleState()
        val directionChanged = layoutDirection != prevLayoutDirection
        val themeChanged = syncSystemThemeState()
        // Density / font-weight / locale: invalidate layout caches only — keep the private
        // FontCache/Resolver for this controller (do not createFontFamilyResolver).
        if (densityChanged || fontWeightScaleChanged || localeChanged) {
            val skiaOwnsResolver = skiaOwnsFontFamilyResolver()
            if (skiaOwnsResolver) {
                // Weight already bumps epoch via OhosFontWeightScaleBridge; density/locale need
                // one.
                if (densityChanged || localeChanged) {
                    OhosSkiaDirectContextRegistry.sessionFor(id).bumpTextLayoutRefreshEpoch()
                }
            }
            // Soft clear only (no @gen bump). Skia: epoch clears layout — do not also schedule
            // Normal TextSkiaReload (~300ms) that would bump epoch again.
            OhosImageMemoryPolicy.softClearOnConfigurationChanged(
                controllerId = id,
                densityOrFontChanged = densityChanged || fontWeightScaleChanged,
                localeChanged = localeChanged,
                scheduleTextSkiaReload =
                    shouldScheduleTextSkiaReloadAfterConfigurationSoftClear(skiaOwnsResolver),
            )
        }
        if (fontWeightScaleChanged) {
            (mediator?.scene as? BaseComposeScene)?.invalidateLayoutAfterDensityChange()
        }

        // Backend SurfaceLifecycleHandler owns native density sync (Fusion) or no-op (Skia).
        mediator?.onConfigurationUpdate()
        if (
            densityChanged ||
                fontWeightScaleChanged ||
                localeChanged ||
                themeChanged ||
                directionChanged
        ) {
            requestSyncRefresh()
            when {
                fontWeightScaleChanged && isActive() -> invalidate()
                !frameDispatcher.requiresPostDrawFlush() -> invalidate()
            }
        }
    }

    override fun refreshTextLayoutAfterSkiaSessionChange() {
        // Keep private FontCache shell; clear layout nets + invalidate (no
        // createFontFamilyResolver).
        OhosSkiaDirectContextRegistry.sessionFor(id).bumpTextLayoutRefreshEpoch()
        OhosImageMemoryPolicy.softClearOnConfigurationChanged(
            controllerId = id,
            densityOrFontChanged = true,
            localeChanged = false,
            scheduleTextSkiaReload = false,
        )
        (mediator?.scene as? BaseComposeScene)?.invalidateLayoutAfterDensityChange()
        requestSyncRefresh()
        if (isActive()) invalidate()
    }

    private fun applyDeferredConfigurationUpdateIfNeeded() {
        if (!configurationUpdateDeferred || !isActive()) return
        if (shouldDeferConfigurationUntilSkiaGpuReady()) return
        configurationUpdateDeferred = false
        applyConfigurationUpdateVisuals()
    }

    /**
     * Task switcher path: user changes Accessibility → font thickness in Settings while our page is
     * inactive. chrome (Index bottom [Button]s) picks up [Configuration] on show; Compose may miss
     * [onConfigurationUpdate] so [DensityManager]'s cache and [fontWeightScaleState] stay stale.
     */
    private fun resyncFontWeightScaleAfterForegroundIfStale() {
        refreshDensityManagerCacheForForeground()
        val newScale = fontWeightScale
        val prevScale = fontWeightScaleState.value
        if (prevScale == newScale) return
        androidx.compose.ui.graphics.kLog.i(
            "FONT ComposeArkUIViewContainer resyncFontWeightScaleAfterForeground " +
                "prev=$prevScale new=$newScale id=$id"
        )
        fontWeightScaleState.value = newScale
        OhosFontWeightScaleBridge.update(id, newScale, refreshTextLayout = true)
        OhosImageMemoryPolicy.softClearOnConfigurationChanged(
            controllerId = id,
            densityOrFontChanged = true,
            localeChanged = false,
            scheduleTextSkiaReload = false,
        )
        (mediator?.scene as? BaseComposeScene)?.invalidateLayoutAfterDensityChange()
        requestSyncRefresh()
        if (isActive()) invalidate()
    }

    private fun shouldDeferConfigurationUntilSkiaGpuReady(): Boolean {
        if (!frameDispatcher.requiresPostDrawFlush()) return false
        return SelfRenderBackendHooks.isSkiaDirectContextReadyForComposition?.invoke(id) != true
    }

    /**
     * Fusion: when [onConfigurationUpdate] did not run (no deferred config), re-read OS locale on
     * foreground and refresh only if [syncLocaleState] reports a change.
     */
    private fun resyncLocaleForFusionAfterForeground() {
        if (frameDispatcher.requiresPostDrawFlush()) return
        OhosTextPlatformProviderRegistry.getTextPlatformProvider()?.invalidatePlatformCaches()
        if (!syncLocaleState()) return
        OhosImageMemoryPolicy.softClearOnConfigurationChanged(
            controllerId = id,
            densityOrFontChanged = false,
            localeChanged = true,
            scheduleTextSkiaReload = false,
        )
        requestSyncRefresh()
        invalidate()
    }

    /**
     * Updates [OhosAppLocaleHolder.localeState] and [layoutDirection] from the refreshed platform
     * locale. Returns true if the locale actually changed (caller may use this to gate resolver
     * rebuild / refresh).
     *
     * Layout direction must be updated even when the locale changes: [setApplicationLanguageTag]
     * delivers [onConfigurationUpdate] synchronously before [OhosAppLocaleHolder] is rewritten, so
     * skipping the direction update on that path leaves RTL/LTR stale until a later no-op sync.
     */
    internal fun syncLocaleState(): Boolean {
        try {
            OhosTextPlatformProviderRegistry.getTextPlatformProvider()?.invalidatePlatformCaches()
            val fresh = Locale.current
            val changed = OhosAppLocaleHolder.localeState.value != fresh
            if (changed) {
                androidx.compose.ui.graphics.kLog.d(
                    "syncLocaleState: ${OhosAppLocaleHolder.localeState.value.toLanguageTag()} -> ${fresh.toLanguageTag()}"
                )
                OhosAppLocaleHolder.localeState.value = fresh
            }
            updateLayoutDirectionForLocale(fresh)
            return changed
        } catch (e: Exception) {
            androidx.compose.ui.graphics.kLog.e("syncLocaleState failed: ${e.message}")
        }
        return false
    }

    /**
     * Resolves [LocalSystemTheme] from ArkTS [compose.ui:Density.getColorMode] (normalized 0=dark,
     * 1=light) and falls back to Skiko [currentSystemTheme] when OHOS reports NOT_SET (-1) or host
     * read fails. Call on configuration updates and on first surface (see Skia/Fusion surface
     * handlers). Returns true if the theme actually changed (caller may use this to gate refresh).
     */
    internal fun syncSystemThemeState(): Boolean {
        try {
            invalidateColorModeCache()
            val ohosColorMode = this.colorMode
            val fromOhos: SkikoSystemTheme? =
                when (ohosColorMode) {
                    0 -> SkikoSystemTheme.DARK
                    1 -> SkikoSystemTheme.LIGHT
                    DensityManager.OHOS_COLOR_MODE_UNRESOLVED -> null
                    else -> null
                }
            val fromSkiko: SkikoSystemTheme = currentSystemTheme
            val newTheme = fromOhos ?: fromSkiko
            androidx.compose.ui.graphics.kLog.d(
                "syncSystemThemeState: ohosColorMode=$ohosColorMode fromOhos=$fromOhos fromSkiko=$fromSkiko -> $newTheme"
            )
            if (systemThemeState.value != newTheme) {
                systemThemeState.value = newTheme
                return true
            }
        } catch (e: Exception) {
            androidx.compose.ui.graphics.kLog.e("syncSystemThemeState failed: ${e.message}")
        }
        return false
    }

    /**
     * Get current interface orientation HarmonyOS implementation: Get direction field from
     * NativeDisplayManager
     */
    internal val currentInterfaceOrientation: InterfaceOrientation?
        get() =
            try {
                getOrientationFromDisplayManagerCApi() ?: fallbackToContainerSize()
            } catch (e: Exception) {
                androidx.compose.ui.graphics.kLog.d(
                    "currentInterfaceOrientation: exception caught: ${e.message}"
                )
                fallbackToContainerSize()
            }

    private fun getOrientationFromDisplayManagerCApi(): InterfaceOrientation? {
        return memScoped {
            val displayOrientation = alloc<UIntVar>()
            val errorCode =
                OH_NativeDisplayManager_GetDefaultDisplayOrientation(displayOrientation.ptr)

            if (errorCode != DISPLAY_MANAGER_OK) {
                androidx.compose.ui.graphics.kLog.d(
                    "currentInterfaceOrientation: CAPI failed, errorCode=$errorCode"
                )
                return@memScoped null
            }
            androidx.compose.ui.graphics.kLog.d(
                "currentInterfaceOrientation: CAPI=${displayOrientation.value}"
            )
            return@memScoped InterfaceOrientation.getByRawValue(displayOrientation.value)
        }
    }

    /** Fallback solution: Infer orientation from container size */
    private fun fallbackToContainerSize(): InterfaceOrientation? {
        val containerSize = windowContext.windowInfo.containerSize
        return if (containerSize.width > 0 && containerSize.height > 0) {
            if (containerSize.width > containerSize.height) {
                InterfaceOrientation.LandscapeLeft
            } else {
                InterfaceOrientation.Portrait
            }
        } else {
            null
        }
    }

    /** Update interface orientation state from CAPI plus container fallback. */
    internal fun updateInterfaceOrientationState() {
        currentInterfaceOrientation?.let { orientation ->
            if (interfaceOrientationState.value != orientation) {
                interfaceOrientationState.value = orientation
            }
        }
    }

    internal val insetsHolder by lazy { PlatformInsetsHolder(this) }
    internal val deviceInfoManager by lazy { DeviceInfoManager(messenger) }
    internal val mediaQueryManager by lazy { MediaQueryManager(messenger) }
    internal val windowDecorManager by lazy { WindowDecorManager(this) }

    internal fun refreshWindowStatusAfterResize() {
        val refreshedWindowStatus = getWindowStatus(context)
        if (windowDecorManager.windowStatus != refreshedWindowStatus) {
            windowDecorManager.windowStatus = refreshedWindowStatus
        }
    }

    // Render Backend Isolation Lifecycle
    // The InteropContentWrappingDelegate decides how to wrap the content:
    // skia always uses stacked (three TrackInteropContainer layers);
    // fusion decides based on enableCApi and API level.
    internal val wrappedContent: @Composable () -> Unit = {
        ProvideContainerCompositionLocals(this) { interopWrapping.wrapContent { content() } }
    }

    override fun onSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {
        if (isDisposed) return
        reopenSurfaceCallbacks()
        updateRootColumnOverflowViewportHeight(height)
        surfaceHandler.onSurfaceCreated(component, width, height)
        refreshWindowStatusAfterResize()
    }

    /**
     * Reopens the surface callback gate after [aboutToDisappear] closed it.
     *
     * [aboutToDisappear] sets [surfaceCallbacksClosed] with no other reset, while
     * [onSurfaceCreated] and [onSurfaceShow] both bail out on it. A returning page or a reused
     * pooled instance therefore has to clear it here, otherwise the gate stays closed forever and
     * the instance never re-creates its mediator. A pending [disappearFallbackJob] would otherwise
     * tear down the instance that is being re-created.
     */
    private fun reopenSurfaceCallbacks() {
        surfaceCallbacksClosed = false
        disappearFallbackJob?.cancel()
        disappearFallbackJob = null
        if (disposeOnDetachTimeMs >= 0L) {
            androidx.compose.ui.graphics.kLog.i(
                "CMP.ControllerRegistry.ReAttach id=$id detachToReattachMs=" +
                    (androidx.compose.ui.currentTimeMillis() - disposeOnDetachTimeMs)
            )
            disposeOnDetachTimeMs = -1L
        }
    }

    internal fun superOnSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {
        super.onSurfaceCreated(component, width, height)
    }

    internal fun superOnSurfaceDestroyed() {
        super.onSurfaceDestroyed()
    }

    override fun onSurfaceHide() {
        ltpoSurfaceVisible = false
        updateLtpoHostActive()
        androidx.compose.ui.graphics.kLog.d("VsyncOnDemand[id=$id] reason=surface_hide")
        androidx.compose.ui.graphics.kLog.d("ArkUIViewController onSurfaceHide id=$id")
        // Native calls Kotlin before InvalidateEglSurface: unbind the GL owner first so this
        // thread never steals eglMakeCurrent. Mark eglReady false without flush.
        // Do not syncSkiaSessionEglReadyFromNative here — native surface still exists until
        // Invalidate returns after this call and would flip eglReady back to true.
        mediator?.prepareGpuForNativeSurfaceHide()
        SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
        resetFusionRendererFrameState("surface_hide")
        notifyFrameDispatcherPageActive(false)
        super.onSurfaceHide()
    }

    override fun onSurfaceShow() {
        // A disposed instance must never be revived: everything below re-creates the mediator and
        // the EGL session.
        if (isDisposed) return
        mediator?.setAccessibilityProviderUnregistered(false)
        reopenSurfaceCallbacks()
        ltpoSurfaceVisible = true
        updateLtpoHostActive()
        // Reset stale fusion-renderer flags so that invalidate() below can
        // successfully post a new frame callback (same rationale as onPageShow).
        fusionRendererInvalid = false
        fusionRendererPendingOnIdle = false
        androidx.compose.ui.graphics.kLog.d("VsyncOnDemand[id=$id] reason=surface_show")
        androidx.compose.ui.graphics.kLog.i(
            "ArkUIViewController($id) onSurfaceShow, resetting nativeSurfaceHasBeenDestroyed to false"
        )
        resetFusionRendererFrameState("surface_show")
        nativeSurfaceHasBeenDestroyed = false
        surfaceDestroyedCallbackReceived = false
        mediator?.onSurfaceShow()
        syncSkiaSessionEglReadyFromNative()
        if (frameDispatcher.requiresPostDrawFlush()) {
            mediator?.ensureGpuSessionReadyForDma { prepareGlForSkiaImport() }
        } else {
            mediator?.ensureSurface()
        }
        SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh?.invoke(id)
        OhosImageMemoryPolicy.drainDmaSurfaceBufferReleasesOnSurfaceShow(id)
        notifyFrameDispatcherPageActive(true)
        applyDeferredConfigurationUpdateIfNeeded()
        super.onSurfaceShow()
        invalidate()
    }

    internal fun resetSkiaGpuSessionForPeerDisruption() {
        mediator?.resetSkiaGpuSessionForPeerDisruption()
    }

    internal fun ensureSkiaDirectContextForRefresh() {
        mediator?.ensureSurface()
    }

    override fun onSurfaceChanged(width: Int, height: Int) {
        rotationA11yDiagLog {
            "onSurfaceChanged id=$id size=${width}x$height closed=$surfaceCallbacksClosed destroyed=$nativeSurfaceHasBeenDestroyed"
        }
        if (surfaceCallbacksClosed || nativeSurfaceHasBeenDestroyed) return
        updateRootColumnOverflowViewportHeight(height)
        OhosTrace.traceSync("ComposeArkUIViewContainer:onSurfaceChanged") {
            OhosTrace.traceValue("compose:surface:width", width.toLong())
            OhosTrace.traceValue("compose:surface:height", height.toLong())
            surfaceHandler.onSurfaceChanged(width, height)
        }
        refreshWindowStatusAfterResize()
    }

    override fun onSurfaceDestroyed() {
        ltpoSurfaceVisible = false
        updateLtpoHostActive()
        mediator?.setAccessibilityProviderUnregistered(true)
        surfaceHandler.onSurfaceDestroyed()
        // Page-hide unmount keeps the Skia scene. onPageShow puts the asset context back.
        OhosAssetReader.removeContext(id)
        super.onSurfaceDestroyed()
    }

    /**
     * Idempotent unbind: clear ExportTree bindings rooted at this component id and unregister the
     * native node handle. Prerequisite for ArkUI's normal destroy path.
     */
    private fun releaseAccessibilityExportTreeBinding() {
        if (id.isEmpty()) {
            return
        }
        try {
            memScoped {
                AccessibilityExportTreeBindingManager.unbindAllForComposeId(id)
                androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
                    .onNodeHandleReleased(id)
                androidx_compose_ui_arkui_utils_unregisterAccessibilityNodeHandle(id.cstr.ptr)
            }
        } catch (t: Throwable) {
            androidx.compose.ui.graphics.kLog.w(
                "ComposeArkUIViewContainer",
                "releaseAccessibilityExportTreeBinding failed id=$id: ${t.message}",
            )
        }
    }

    override fun onHideCleanup() {
        androidx.compose.ui.graphics.kLog.d("ArkUIViewController($id) onHideCleanup (ClearSurface)")
        if (isActive()) {
            androidx.compose.ui.graphics.kLog.d(
                "ArkUIViewController($id) onHideCleanup: aborting cleanup because controller is active again"
            )
            return
        }
        // L2 / @gen invalidate + offscreen + layer pools. Gated on the controller still being
        // inactive, so a visible sibling instance is never trimmed from here.
        OhosImageMemoryPolicy.trimControllerOnHide(id)
        // GPU purge + DMA drain already ran in onSurfaceHide (prepareGpuForNativeSurfaceHide,
        // while the DirectContext and the window surface were still live). This 2s cleanup job
        // fires after disposeDirectContext, so any drain here can only fail in
        // ensureReadyForDrain (25/25 on device) — keep this path CPU-only.
        // Never closeRender on hide: hide only detaches the ArkUI FrameNode (does not destroy it),
        // so closing EGL early strands the xcomponent surface buffers. DirectContext teardown is
        // owned by disposeMediator (aboutToDisappear) + OnSurfaceDestroyedCB.
        mediator?.prepareGpuForNativeSurfaceHide()
        // Release private FontCache (FontCollection, the native-heap bulk). The resolver instance is
        // kept, so the FontCache re-materializes lazily on next-enter first resolve — retained
        // resolver references stay valid and never hit a closed cache.
        OhosFontGlyphPrewarm.disarm(fontFamilyResolver)
        androidx.compose.ui.text.platform.TextPlatformFontCache.trimAndResetFontCacheForHideOf(
            fontFamilyResolver
        )
        OhosSkiaMemoryTrim.purgeStrikeCacheAfterPrivateFontDispose(reason = "hide:$id")
        OhosImageMemoryPolicy.runPostCloseCpuRelease()
        super.onHideCleanup()
    }

    private val disposableCoordinator = OhosDisposableCoordinator()

    override fun disposeKotlinResourcesOnly() {
        // Close the render/DirectContext while the native XComponentRender and EGL context are
        // still alive (before Unregister), so purgeUnlocked and OhosTextureReleaseProc can run
        // instead of hitting skip flush/submit -> abandon 8s later in DisappearFallback.
        disposableCoordinator.register(
            order = TeardownOrder.CLOSE_RENDER_AND_GPU,
            name = "mediator.closeRender"
        ) {
            mediator?.closeRender()
        }
        disposableCoordinator.register(
            order = TeardownOrder.UNREGISTER_REGISTRIES,
            name = "super.disposeKotlinResourcesOnly"
        ) {
            super.disposeKotlinResourcesOnly()
        }
        disposableCoordinator.dispose()
    }

    override fun aboutToDisappear() {
        mediator?.setAccessibilityProviderUnregistered(true)
        ltpoDisposed = true
        updateLtpoHostActive()
        touchFrameRateVoteController.dispose()
        ltpoScope.cancel()
        // Idempotent fallback: preferred unbind is onPageHide (before DetachFromMainTree).
        // While the provider holds the XComponent FrameNode, ArkUI may only DetachFromMainTree
        // and keep the BufferQueue's last frame.
        releaseAccessibilityExportTreeBinding()
        // Close the resize gate before the host starts tearing down the controller. ArkUI may
        // still deliver an already queued area-change callback between aboutToDisappear and
        // onSurfaceDestroyed.
        surfaceCallbacksClosed = true
        nativeSurfaceHasBeenDestroyed = true
        windowContext.clearCoordinateOffsets()
        OhosRouteMemoryObserver.cancelPending(id)
        // Mirror onSurfaceDestroyed asset cleanup for paths that tear down without that
        // callback. Idempotent; a returning page re-registers via
        // ProvideContainerCompositionLocals.
        OhosAssetReader.removeContext(id)
        LtpoControllerRegistry.unregister(id)
        ltpoReportingContext.animationAggregator.clearAllFrameRates()
        businessFrameRateVoteController.dispose()
        disposeLtpoFrameRateController()
        onRotationChangedDisposable?.invoke()
        onRotationChangedDisposable = null
        onFoldDisplayModeChangedDisposable?.invoke()
        onFoldDisplayModeChangedDisposable = null
        onWindowStageEventDisposable?.invoke()
        onWindowStageEventDisposable = null
        mediator?.prepareGpuForNativeSurfaceHide()
        // MultiInstance / router.back whole-page destroy never hits OhosRouteMemoryObserver.
        // Mirror route-dispose heavy trim while DirectContext session is still alive (jemalloc
        // SkData/Picture/text sticky; Graph already handled by GPU hide + destroyRender).
        OhosImageMemoryPolicy.trimOnControllerDisposed(id)
        super.aboutToDisappear()
        // Only reset global font/accessibility state when this is the last instance (multi-instance
        // isolation)
        if (BasicArkUIViewController.getControllerCount() <= 1) {
            OhosFontWeightScaleBridge.update(1.0f)
            OhosOffscreenGlobalCache.releaseIfInstalled()
        }
        // Drop Scene / DirectContext here. Do not destroyRender in aboutToDisappear: that made
        // ArkUI skip OnSurfaceDestroyedCB and leak a surface set per round. Native render
        // teardown is owned by disposeOnDetach (ETS) / OnSurfaceDestroyedCB.
        disposeMediator()
        // Stop glyph prewarm from re-scheduling this resolver after FontCache close.
        OhosFontGlyphPrewarm.disarm(fontFamilyResolver)
        // Private FontCache: unpin GlobalTypefaceRequestCache + close FontCollection after
        // composition is gone (fixed C OK; must not leave a sticky ladder).
        androidx.compose.ui.text.platform.TextPlatformFontCache.hardTrimAndCloseFontCacheOf(
            fontFamilyResolver
        )
        // Strike-only while peers may still be alive: private close forces next-enter reshape;
        // without purge, SkStrike sticks ~MB/round. SharedSystemFontMgr FaceRec must stay warm
        // for home — FaceRec purge only when this is the last registered controller.
        OhosSkiaMemoryTrim.purgeStrikeCacheAfterPrivateFontDispose(reason = "aboutToDisappear:$id")
        if (BasicArkUIViewController.getControllerCount() <= 1) {
            // Last controller: FaceRec + strike (releaseFontFacesForRss). SkiaTypefaceCache was
            // already cleared in trimOnControllerDisposed(clearTextFull); FaceRec after private
            // FontCache close so FT faces are not held by a live FontCollection.
            OhosSkiaMemoryTrim.releaseFontFacesForRss(reason = "controller_dispose_last:$id")
        }
        SelfRenderBackendHooks.disposeControllerSession?.invoke(id)
        unregisterController()
        // GC only after composition is unreachable — see OhosImageMemoryPolicy KDoc.
        OhosImageMemoryPolicy.requestGcAfterMediatorDisposed(id)
        // Long fallback: let ArkUI deliver OnSurfaceDestroyedCB first; after the bounded window
        // unconditionally run disposeAnything() -> destroyOwnedXComponentRenderOnDisappear().
        scheduleDisappearFallback()
    }

    companion object {
        /** Bounded window (ms) after which a swallowed OnSurfaceDestroyedCB still gets its render destroyed. */
        private const val DISAPPEAR_FALLBACK_DELAY_MS = 8000L
    }

    private var disappearFallbackJob: kotlinx.coroutines.Job? = null

    private var hideHardReclaimJob: kotlinx.coroutines.Job? = null

    private var disposeOnDetachTimeMs: Long = -1L

    override fun onKotlinResourcesDisposedOnDetach() {
        disposeOnDetachTimeMs = androidx.compose.ui.currentTimeMillis()
        scheduleDisappearFallback()
    }

    private fun scheduleDisappearFallback() {
        if (anythingDisposed) return
        disappearFallbackJob?.cancel()
        disappearFallbackJob = kotlinx.coroutines.CoroutineScope(
            androidx.compose.ui.platform.MainDispatcherFactory.getDispatcher()
        ).launch {
            kotlinx.coroutines.delay(DISAPPEAR_FALLBACK_DELAY_MS)
            disappearFallbackJob = null
            if (!anythingDisposed) {
                androidx.compose.ui.graphics.kLog.i("CMP.ControllerRegistry.DisappearFallback id=$id disposeAnything")
                disposeAnything()
            }
        }
    }

    private fun scheduleHideHardReclaim() {
        val windowMs = hideHardReclaimMillis
        if (windowMs <= 0L) return
        hideHardReclaimJob?.cancel()
        hideHardReclaimJob = kotlinx.coroutines.CoroutineScope(
            androidx.compose.ui.platform.MainDispatcherFactory.getDispatcher()
        ).launch {
            kotlinx.coroutines.delay(windowMs)
            hideHardReclaimJob = null
            if (!anythingDisposed) {
                androidx.compose.ui.graphics.kLog.i("CMP.ControllerRegistry.HideHardReclaim id=$id disposeAnything")
                disposeAnything()
            }
        }
    }

    override fun disposeAnything() {
        disappearFallbackJob?.cancel()
        disappearFallbackJob = null
        hideHardReclaimJob?.cancel()
        hideHardReclaimJob = null
        // Finalizer path without aboutToDisappear: still close private FontCache (idempotent
        // close).
        runCatching {
            OhosFontGlyphPrewarm.disarm(fontFamilyResolver)
            androidx.compose.ui.text.platform.TextPlatformFontCache.hardTrimAndCloseFontCacheOf(
                fontFamilyResolver
            )
            OhosSkiaMemoryTrim.purgeStrikeCacheAfterPrivateFontDispose(
                reason = "disposeAnything:$id"
            )
        }
        super.disposeAnything()
    }

    override fun onDraw(canvas: Canvas?, timestamp: Long, targetTimestamp: Long) {
        try {
            if (frameDispatcher.requiresPostDrawFlush()) {
                drawPipeline.onDraw(canvas, id, timestamp, targetTimestamp)
            } else {
                val t0 = currentNanoTime()
                drawPipeline.onDraw(canvas, id, timestamp, targetTimestamp)
                FramePipelineMetrics.recordFusionRecordOnly(
                    controllerId = id,
                    composeRecordNs = currentNanoTime() - t0,
                )
            }
        } finally {
            if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                OhosTrace.traceSync("compose:ltpo:render_completed") {
                    touchFrameRateVoteController.onRenderCompleted(hasPendingLtpoRenderRequest())
                }
            } else {
                touchFrameRateVoteController.onRenderCompleted(hasPendingLtpoRenderRequest())
            }
        }
    }

    override fun dispatchTouchEvent(
        nativeTouchEvent: napi_value,
        ignoreInteropView: Boolean,
    ): Boolean = inputStrategy.onDispatchTouch(nativeTouchEvent)

    override fun dispatchComposeMouseEvent(nativeMouseEvent: napi_value): Boolean =
        inputStrategy.onDispatchComposeMouse(nativeMouseEvent)

    override fun dispatchComposePinchEvent(nativePinchEvent: napi_value): Boolean =
        inputStrategy.onDispatchComposePinch(nativePinchEvent)

    override fun dispatchComposeKeyEvent(
        keyCode: Long,
        nativeAction: Int,
        modifierKeyStates: Long,
    ): Boolean {
        val event =
            ohosNativeKeyParamsToComposeKeyEvent(keyCode, nativeAction, modifierKeyStates.toULong())
        return mediator?.dispatchKeyEvent(event) ?: false
    }

    override fun onKeyEvent() {}

    override fun dispatchMouseEvent() {}

    // Render Backend Isolation Frame Dispatch
    override fun onFrameDrawFinished(): Boolean {
        if (frameDispatcher.requiresPostDrawFlush()) {
            if (!super.onFrameDrawFinished()) {
                return false
            }
        }
        OhosDeferredNoCopySkiaImageRelease.onFramePresentCompleted(id)
        // Present completed (not the draw hot path): always-on foreground maintenance soft reclaim
        // (time/pin gates, works even when the per-context byte probe is unavailable).
        OhosSkiaMemoryTrim.maybeForegroundMaintenanceGpuReclaim(id)
        return true
    }

    override fun invalidate() {
        // Guard: if the renderer backend has not been explicitly set yet (e.g. onPageShow fires
        // before ctrl.init() in a "both" mode klib), fall back to the base impl to avoid lazily
        // initialising frameDispatcher with the wrong default backend id (1/fusion-renderer) and
        // permanently caching a FusionRendererFrameDispatcher when SKIA mode is configured.
        if (!rendererBackendIdExplicitlySet) {
            super.invalidate()
            return
        }
        frameDispatcher.invalidate()
    }

    internal fun superInvalidate() {
        super.invalidate()
    }

    override fun onFrame(timestamp: Long, targetTimestamp: Long) {
        frameDispatcher.onFrame(timestamp, targetTimestamp)
    }

    internal fun superOnFrame(timestamp: Long, targetTimestamp: Long) {
        super.onFrame(timestamp, targetTimestamp)
    }

    internal fun superOnFrameRecordOnly(timestamp: Long, targetTimestamp: Long) {
        super.onFrameRecordOnly(timestamp, targetTimestamp)
    }

    override fun onIdle(timeLeft: Long) {
        frameDispatcher.onIdle(timeLeft)
        ChoreographerManager.onFusionFrameIdle(timeLeft)
    }

    override fun keyboardWillShow(keyboardHeight: Float) {
        if (interopWrapping.shouldSkipKeyboardShow()) return
        systemBackImeInterceptor.keyboardWillShow()
        mediator?.keyboardWillShow(keyboardHeight)
    }

    override fun keyboardWillHide() {
        systemBackImeInterceptor.keyboardWillHide()
        mediator?.keyboardWillHide()
    }

    override fun keyboardInsetWillAnimateToZero() {
        mediator?.keyboardInsetWillAnimateToZero()
    }

    override fun consumeSystemBackBeforeDispatch(): Boolean =
        systemBackImeInterceptor.consumeBackIfKeyboardVisible()

    override fun shouldDeferPageShowInvalidate(): Boolean {
        // Preserve the base behavior before init selects the backend. Accessing the lazy
        // dispatcher earlier could permanently select a strategy for the default backend.
        if (!rendererBackendIdExplicitlySet) {
            return super.shouldDeferPageShowInvalidate()
        }
        return frameDispatcher.requiresPostDrawFlush() && super.shouldDeferPageShowInvalidate()
    }

    override fun onPageShow() {
        hideHardReclaimJob?.cancel()
        hideHardReclaimJob = null
        ltpoPageVisible = true
        ltpoSurfaceVisible = true
        updateLtpoHostActive()
        ensureOffscreenLayerCacheInstalled()
        // Clears sticky low-memory pressure so this page can retry offscreen warmup and lazy
        // prefetch. Pressure is set by OhosMemoryBudget's LowMemoryMonitor callback and stays set
        // until reset here (or until the system immediately reports pressure again).
        if (OhosImageMemoryPolicy.systemLowMemoryReclaimActive()) {
            OhosMemoryBudget.reset()
        }
        // Reset stale fusion-renderer flags so that the invalidate() call in
        // super.onPageShow() can successfully post a new frame callback.
        // Without this, fusionRendererInvalid may remain true from a pre-background
        // invalidate whose onFrame was never delivered (releaseFrameCallback in onPageHide),
        // causing the dedup guard in FusionRendererFrameDispatcher.invalidate() to
        // short-circuit and the render loop to never resume.
        fusionRendererInvalid = false
        fusionRendererPendingOnIdle = false

        resetFusionRendererFrameState("page_show")
        // Symmetric to onPageHide: Skia frame pump was suspended via onPageInactive;
        // clear before super.onPageShow() so invalidate() is not require_skipped.
        notifyFrameDispatcherPageActive(true)
        val hadDeferredConfiguration = configurationUpdateDeferred

        // Router push/pop may pageHide+surfaceHide (sets eglRecoverBlockedUntilShow) then pageShow
        // without a new OnSurfaceShow, so the surface-show paths never run and the latch would stay
        // set — refusing markEglReadyFromParallelRenderThread forever (white page). Clear it here.
        OhosSkiaDirectContextRegistry.sessionFor(id).allowEglRecoverAfterSurfaceShow()
        super.onPageShow()
        internalContext?.let { OhosAssetReader.setContext(it, id) }
        androidx.compose.ui.graphics.kLog.d("ComposeA11y ComposeArkUIViewContainer onPageShow")
        // Restore page activity and frame scheduling before pending size/configuration updates
        // can request a refresh. Apply the size first so configuration uses the latest bounds.
        surfaceHandler.applyPendingSurfaceChangeIfNeeded()
        applyDeferredConfigurationUpdateIfNeeded()
        scheduleAfterApplicationConfigurationDelivery {
            if (isActive()) resyncFontWeightScaleAfterForegroundIfStale()
        }
        if (!hadDeferredConfiguration) {
            resyncLocaleForFusionAfterForeground()
            surfaceHandler.reapplyCachedSurfaceSizeIfNeeded()
        }
        mediator?.onPageShow()
        // Pair Hide/Critical font reclaim with resume rebuild when mark ran while inactive.
        OhosTextSkiaReloadScheduler.onPageShow(id)
    }

    override fun onPageHide() {
        ltpoPageVisible = false
        ltpoSurfaceVisible = false
        updateLtpoHostActive()
        androidx.compose.ui.graphics.kLog.d("ComposeA11y ComposeArkUIViewContainer onPageHide")
        // Unbind ExportTree / owner FrameNode BEFORE ArkUI DetachFromMainTree.
        // Observed Ability terminate order: onPageHide → DetachFromMainTree → aboutToDisappear
        // (unregister). Unbind only in aboutToDisappear is too late: ArkUI already chose Detach
        // without OnSurfaceDestroyed, leaving one xcomponent dmabuf per churn (§17 / handoff).
        // Idempotent; aboutToDisappear still calls the same helper. onPageShow / onAreaChange
        // re-registers the owner when the page becomes visible again.
        releaseAccessibilityExportTreeBinding()
        androidx.compose.ui.graphics.kLog.d(
            "ComposeA11y: ExportTree unbound onPageHide (pre-Detach) id=$id"
        )
        notifyFrameDispatcherPageActive(false)
        mediator?.onPageHide()
        // Only when surface already hidden: full prepareGpu includes
        // blockEglRecoverUntilSurfaceShow.
        // If surface is still shown (pageHide without OnSurfaceHideCB), do NOT latch recover —
        // ladder fix for that path is aboutToDisappear / onHideCleanup.
        // Must read isSurfaceShown BEFORE super.onPageHide() (super clears the flag).
        if (!isSurfaceShown) {
            mediator?.prepareGpuForNativeSurfaceHide()
        }
        super.onPageHide()
        scheduleHideHardReclaim()
    }

    private fun notifyFrameDispatcherPageActive(active: Boolean) {
        if (!rendererBackendIdExplicitlySet) return
        if (active) frameDispatcher.onPageActive() else frameDispatcher.onPageInactive()
    }

    internal fun initLtpoFrameRateController(frameMgr: napi_value?) {
        ltpoFrameRateController?.setHostActive(false)
        ltpoFrameRateController?.disposeReference()
        ltpoFrameRateController = frameMgr?.asOhosLtpoFrameRateController()
        ltpoFrameRateController?.setHostActive(false)
        businessFrameRateVoteController.reapply()
        touchFrameRateVoteController.reapply()
        ltpoFrameRateController?.setHostActive(
            ltpoPageVisible && ltpoSurfaceVisible && !ltpoDisposed
        )
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            androidx.compose.ui.graphics.kLog.i(
                "CMP_LTPO initLtpoFrameRateController id=$id",
                "available=${ltpoFrameRateController != null}"
            )
        }
    }

    private fun disposeLtpoFrameRateController() {
        ltpoFrameRateController?.disposeReference()
        ltpoFrameRateController = null
    }

    // Render Backend Isolation Mediator Wiring
    internal fun createMediatorIfNeeded(component: OHNativeXComponent?) {
        if (mediator != null || surfaceCallbacksClosed || nativeSurfaceHasBeenDestroyed || isDisposed) {
            return
        }
        try {
            mediator = createMediator(component)
        } catch (e: Throwable) {
            androidx.compose.ui.graphics.kLog.e(
                "Compose instance creation failed: id=$id, reason=${e.message}"
            )
            androidx.compose.ui.graphics.kLog.e(
                "Compose instance creation stack: id=$id\n${e.stackTraceToString()}"
            )
            // mediator remains null; only this window is affected, other instances keep working
        }
    }

    internal override fun disposeMediator() {
        mediator?.dispose()
        mediator = null
    }

    private fun registerLtpoHybridRouting() {
        installOhosLtpoHybridRouting()
        LtpoControllerRegistry.register(id, ltpoReportingContext)
    }

    private fun isXComponentAlive(expectedRender: COpaquePointer?): Boolean {
        if (surfaceCallbacksClosed || nativeSurfaceHasBeenDestroyed || isDisposed) {
            return false
        }
        val currentRender = render ?: return false
        if (expectedRender != null && currentRender != expectedRender) {
            return false
        }
        return !androidx_compose_ui_arkui_utils_xcomponent_isRenderDestroyed(currentRender)
    }

    private fun createMediator(component: OHNativeXComponent?): ComposeSceneMediator {
        val expectedRender = render
        val mediator =
            ComposeSceneMediator(
                controller = this,
                configuration = configuration,
                interopContext = interopContext,
                windowContext = windowContext,
                coroutineContext = MainDispatcherFactory.getDispatcher(),
                frameRateSink = frameRateSink,
                accessibilityProviderHost =
                    if (component != null) {
                        XComponentAccessibilityProviderHost(
                            component = component,
                            isComponentAlive = { isXComponentAlive(expectedRender) },
                        )
                    } else {
                        FrameNodeAccessibilityProviderHost(id)
                    },
                composeSceneFactory = ::createComposeScene,
                renderDelegateFactory = createMediatorRenderDelegateFactory(this),
            )
        contentBinding.onMediatorCreated(mediator, wrappedContent)
        return mediator
    }

    @OptIn(InternalComposeUiApi::class)
    private fun createComposeScene(
        invalidate: () -> Unit,
        platformContext: PlatformContext,
        coroutineContext: CoroutineContext,
        frameRecomposer: FrameRecomposer,
    ): ComposeScene {
        // Render Backend Isolation Compose Scene
        // Update initial settings

        val initialFontWeightScale = this.fontWeightScale
        fontWeightScaleState.value = initialFontWeightScale
        OhosFontWeightScaleBridge.update(initialFontWeightScale)

        updateLayoutDirectionForLocale(Locale.current)

        val composeDensity = Density(this.density, this.fontScale)
        composeDensityState.value = composeDensity
        androidx.compose.ui.graphics.kLog.d(
            "FONT ComposeArkUIViewContainer createComposeScene density=${composeDensity.density}, fontScale=${composeDensity.fontScale}, fontWeightScale=$initialFontWeightScale"
        )
        val composeSceneContext = createComposeSceneContext(platformContext)

        return if (configuration.platformLayers) {
            PlatformLayersComposeScene(
                frameRecomposer = frameRecomposer,
                density = composeDensity,
                layoutDirection = layoutDirection,
                composeSceneContext = composeSceneContext,
                invalidateLayout = invalidate,
                invalidateDraw = invalidate,
            )
        } else {
            CanvasLayersComposeScene(
                frameRecomposer = frameRecomposer,
                density = composeDensity,
                layoutDirection = layoutDirection,
                platformContext = platformContext,
                invalidateLayout = invalidate,
                // region OHOS
                // Route both layout and draw invalidations through the host callback.
                invalidateDraw = invalidate,
                // endregion
            )
        }
    }

    private fun createComposeSceneContext(platformContext: PlatformContext): ComposeSceneContext {
        return object : ComposeSceneContext {
            override val platformContext: PlatformContext = platformContext

            override fun createLayer(
                density: Density,
                layoutDirection: LayoutDirection,
                focusable: Boolean,
                consumePointerInputOutside: Boolean,
            ): ComposeSceneLayer {
                val scene = mediator?.scene as? ComposeSceneContext
                if (scene != null) {
                    val layer =
                        scene.createLayer(
                            density = density,
                            layoutDirection = layoutDirection,
                            focusable = focusable,
                            consumePointerInputOutside = consumePointerInputOutside,
                        )
                    return object : ComposeSceneLayer by layer {
                        override fun calculateLocalPosition(
                            positionInWindow: IntOffset
                        ): IntOffset =
                            platformContext
                                .convertWindowToLocalPosition(
                                    Offset(
                                        positionInWindow.x.toFloat(),
                                        positionInWindow.y.toFloat(),
                                    )
                                )
                                .round()
                    }
                }
                return object : ComposeSceneLayer {
                    override var density: Density = density
                    override var layoutDirection: LayoutDirection = layoutDirection
                    override var boundsInWindow: IntRect = IntRect.Zero
                    override var compositionLocalContext: CompositionLocalContext? = null
                    override var scrimColor: Color? = null
                    override var focusable: Boolean = focusable
                    override var consumePointerInputOutside: Boolean = consumePointerInputOutside

                    override fun close() {}

                    override fun setContent(
                        parentCompositionContext: CompositionContext,
                        content: @Composable () -> Unit,
                    ) {}

                    override fun setKeyEventListener(
                        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
                        onKeyEvent: ((KeyEvent) -> Boolean)?,
                    ) {
                        mediator?.setKeyEventListener(onPreviewKeyEvent, onKeyEvent)
                    }

                    override fun setOutsidePointerEventListener(
                        onOutsidePointerEvent:
                            ((eventType: PointerEventType, button: PointerButton?) -> Unit)?
                    ) {}

                    override fun calculateLocalPosition(positionInWindow: IntOffset): IntOffset =
                        platformContext
                            .convertWindowToLocalPosition(
                                Offset(positionInWindow.x.toFloat(), positionInWindow.y.toFloat())
                            )
                            .round()
                }
            }
        }
    }

    @Composable
    internal fun setTrackInteropContent(content: @Composable () -> Unit) {
        requiredBackRootView.TrackInteropContainer {
            requiredForeRootView.TrackInteropContainer {
                requiredTouchableRootView.TrackInteropContainer { content() }
            }
        }
    }
}

@OptIn(InternalComposeApi::class, DelicateComposeApi::class)
@Composable
internal fun ProvideContainerCompositionLocals(
    composeContainer: ComposeArkUIViewContainer,
    content: @Composable () -> Unit,
) =
    with(composeContainer) {
        OhosAssetReader.setContext(context, composeContainer.id)
        OhosAssetReader.bindControllerIdForCurrentThread(composeContainer.id)

        // removeContext runs only in ArkUIViewController.disposeAnything (after scene/render
        // teardown) so painterResource / measure-pass asset reads do not race composition dispose.

        SideEffect { OhosAssetReader.bindControllerIdForCurrentThread(composeContainer.id) }

        val skiaSession =
            remember(composeContainer.id) {
                OhosSkiaDirectContextRegistry.sessionFor(composeContainer.id)
            }
        val ohosSkiaDirectContext by skiaSession.directContextState
        val ohosSkiaDirectContextGeneration by skiaSession.generationState

        // Monitor font / density configuration changes to trigger recomposition
        val fontWeightScale = fontWeightScaleState.value
        val composeDensity = composeDensityState.value

        CompositionLocalProvider(
            LocalArkUIViewController provides this,
            LocalLifecycleOwner provides this,
            LocalViewModelStoreOwner provides this,
            LocalSemanticsOwner provides currentSemanticsOwner(),
            LocalNapiEnv provides requiredEnv,
            LocalContext provides context,
            LocalPopupHostBounds provides popupHostBoundsInWindow,
            LocalPopupWindowSize provides windowContext.windowSize,
            LocalOhosSkiaDirectContext provides ohosSkiaDirectContext,
            LocalOhosSkiaDirectContextGeneration provides ohosSkiaDirectContextGeneration,
            LocalOhosComposeControllerId provides composeContainer.id,
            LocalBusinessFrameRateVoteController provides businessFrameRateVoteController,
            LocalUIContext provides uiContext,
            LocalInterfaceOrientation provides interfaceOrientationState.value,
            LocalApiVersion provides this.harmonyApiVersion,
            LocalDensity provides composeDensity,
            LocalBackInteropContainer provides requiredBackRootView,
            LocalForeInteropContainer provides requiredForeRootView,
            LocalTouchableInteropContainer provides requiredTouchableRootView,
            LocalArkUIInteropContext provides interopContext,
            LocalSystemTheme provides systemThemeState.value.asComposeSystemTheme(),
            LocalDeviceInfoManager provides deviceInfoManager,
            LocalFontFamilyResolver provides fontFamilyResolver,
            LocalHapticFeedback provides hapticFeedback,
            LocalPlatformInsetsHolder provides insetsHolder,
            LocalMediaQueryManager provides mediaQueryManager,
            LocalWindowDecorManager provides windowDecorManager,
            LocalSafeArea provides
                deriveSafeAreaFromInsets(insetsHolder, windowDecorManager.isImmersiveLayout),
            LocalLayoutDirection provides composeContainer.layoutDirection,
            LocalLayoutMargins provides PlatformInsets.Zero,
        ) {
            DisposableEffect(composeContainer) {
                val provider = OhosBackHandlerDispatcherProviderImpl(composeContainer)
                PlatformBackHandlerDispatcherProviderRegistry.register(provider)
                onDispose { PlatformBackHandlerDispatcherProviderRegistry.unregister() }
            }
            // Renderer-specific CompositionLocals (e.g. LocalFrameManager, LocalRootNodeId)
            // are provided by the active backend via ProvideRendererLocals.
            ProvideRendererLocals(composeContainer) {
                FrameMetricsTraceEffect(
                    traceName = frameMetricsTraceName,
                    controllerId = id,
                    enabled = frameMetricsAutoTraceEnabled,
                    uploader = frameMetricsUploader,
                    sampling = frameMetricsSampling,
                    slowFrameThresholdMode = frameMetricsSlowFrameThresholdMode,
                    reportDroppedToPerformanceRadar = frameMetricsPerformanceRadarOnDropped,
                    recordComposePhaseMetrics =
                        frameMetricsAutoTraceEnabled && frameMetricsComposePhaseWithAutoTrace,
                    customAttributes = frameMetricsCustomAttributes,
                )
                content()
            }
        }
    }

@OptIn(InternalComposeApi::class)
@Composable
private fun deriveSafeAreaFromInsets(
    holder: PlatformInsetsHolder,
    isImmersiveLayout: Boolean,
): PlatformInsets {
    if (!isImmersiveLayout) return PlatformInsets.Zero
    return PlatformInsets(
        getLeft = { holder.statusBars.left },
        getTop = { holder.statusBars.top },
        getRight = { holder.navigationBars.right },
        getBottom = { holder.navigationBars.bottom },
    )
}
