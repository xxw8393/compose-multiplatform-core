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

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.SystemTheme
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.OhosComposeControllerIdAllocator
import androidx.compose.ui.arkui.backhandler.OhosBackHandlerDispatcherProviderImpl
import androidx.compose.ui.arkui.density.DensityManager
import androidx.compose.ui.arkui.device.DeviceInfoManager
import androidx.compose.ui.arkui.device.LocalDeviceInfoManager
import androidx.compose.ui.arkui.mediaquery.LocalMediaQueryManager
import androidx.compose.ui.arkui.mediaquery.MediaQueryManager
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_getHarmonyApiVersion
import androidx.compose.ui.backhandler.PlatformBackHandlerDispatcherProviderRegistry
import androidx.compose.ui.extention.DelicateComposeApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.DefaultOffscreenSurfacePool
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosLayerSnapshotCache
import androidx.compose.ui.graphics.layer.OhosOffscreenGlobalCache
import androidx.compose.ui.graphics.layer.OhosOffscreenSnapshotBudget
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HarmonyOSHapticFeedback
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.ohosNativeKeyParamsToComposeKeyEvent
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.interop.ArkUIInteropContext
import androidx.compose.ui.interop.LocalArkUIInteropContext
import androidx.compose.ui.interop.LocalBackInteropContainer
import androidx.compose.ui.interop.LocalForeInteropContainer
import androidx.compose.ui.interop.LocalTouchableInteropContainer
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.node.TrackInteropContainer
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
import androidx.compose.ui.platform.LocalLayoutMargins
import androidx.compose.ui.platform.LocalNapiEnv
import androidx.compose.ui.platform.LocalOhosSkiaDirectContext
import androidx.compose.ui.platform.LocalPlatformInsetsHolder
import androidx.compose.ui.platform.LocalSafeArea
import androidx.compose.ui.platform.LocalSemanticsOwner
import androidx.compose.ui.platform.LocalUIContext
import androidx.compose.ui.platform.LocalViewModelStoreOwner
import androidx.compose.ui.platform.LtpoControllerRegistry
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.OhosFrameRateSink
import androidx.compose.ui.platform.OhosLtpoAnimationAggregator
import androidx.compose.ui.platform.OhosLtpoDiagnostics
import androidx.compose.ui.platform.OhosLtpoFrameRateController
import androidx.compose.ui.platform.OhosLtpoReportingContext
import androidx.compose.ui.platform.OhosPlatformWindowInsets
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformInsetsHolder
import androidx.compose.ui.platform.PlatformWindowContext
import androidx.compose.ui.platform.ProvideRendererLocals
import androidx.compose.ui.platform.SurfaceLifecycleHandler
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
import androidx.compose.ui.platform.installOhosLtpoHybridRouting
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.platform.textinput.SystemBackImeInterceptor
import androidx.compose.ui.res.internal.OhosAssetReader
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.scene.ComposeSceneLayer
import androidx.compose.ui.scene.ComposeSceneMediator
import androidx.compose.ui.scene.PlatformLayersComposeScene
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.OHOSResolveInterceptor
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.FontRastrSettings
import androidx.compose.ui.text.platform.LocalFontRastrSettings
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.round
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.SystemTheme as SkikoSystemTheme
import org.jetbrains.skiko.currentNanoTime
import org.jetbrains.skiko.currentSystemTheme
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.LocalizationKit.RawFile.*
import platform.LocalizationKit.Resourcemanager.*

private val coroutineDispatcher = Dispatchers.Main

@OptIn(InternalComposeApi::class, InternalComposeUiApi::class, ExperimentalComposeApi::class)
internal class ComposeArkUIViewContainer(
    private val configuration: ComposeArkUIViewControllerConfiguration,
    private val content: @Composable () -> Unit,
) : BasicArkUIViewController(coroutineDispatcher) {

    private val systemBackImeInterceptor =
        SystemBackImeInterceptor(
            hasActiveSession = InputMethodManager::hasActiveSession,
            hideSoftKeyboard = InputMethodManager::hideSoftKeyboard,
        )

    internal val harmonyApiVersion: Int = androidx_compose_ui_arkui_utils_getHarmonyApiVersion()

    // Render Backend Isolation State
    // rendererBackendContext holds the fusion-only FusionRendererContext when in fusion mode;
    // null in skia mode. Accessed by fusion sourceSet strategies via typed cast.
    internal var rendererBackendContext: Any? = null
    internal var fusionRendererInvalid = false
    internal var fusionRendererPendingOnIdle = false
    internal var fusionRendererVsyncTimeStamp: Long = 0L
    internal var fusionRendererSurfaceWidth: Int = 0
    internal var fusionRendererSurfaceHeight: Int = 0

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
    private val frameRateSink =
        object : OhosFrameRateSink {
            override fun onTouchActive(active: Boolean) {
                val frameRateController = ltpoFrameRateController
                if (!rendererBackendIdExplicitlySet || frameRateController == null) {
                    return
                }
                if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                    OhosTrace.traceSync("LtpoTouchVote active=$active") {
                        if (OhosLtpoDiagnostics.LOG_ENABLED) {
                            androidx.compose.ui.graphics.kLog.i(
                                "CMP_LTPO frameRateSink.onTouchActive active=$active",
                                "id=$id rendererBackendIdExplicitlySet=$rendererBackendIdExplicitlySet",
                            )
                        }
                        frameRateController.voteTouchActive(active)
                    }
                } else {
                    if (OhosLtpoDiagnostics.LOG_ENABLED) {
                        androidx.compose.ui.graphics.kLog.i(
                            "CMP_LTPO frameRateSink.onTouchActive active=$active",
                            "id=$id rendererBackendIdExplicitlySet=$rendererBackendIdExplicitlySet",
                        )
                    }
                    frameRateController.voteTouchActive(active)
                }
            }

            override fun onTranslateVelocity(pxPerSecond: Float, densityScale: Float) {
                val frameRateController = ltpoFrameRateController
                if (!rendererBackendIdExplicitlySet || frameRateController == null) {
                    return
                }
                if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                    OhosTrace.traceSync("LtpoTranslateVote px=${pxPerSecond.toInt()}") {
                        if (OhosLtpoDiagnostics.LOG_ENABLED) {
                            androidx.compose.ui.graphics.kLog.i(
                                "CMP_LTPO frameRateSink.onTranslateVelocity pxPerSecond=$pxPerSecond",
                                "densityScale=$densityScale id=$id",
                            )
                        }
                        frameRateController.voteTranslateVelocity(pxPerSecond, densityScale)
                    }
                } else {
                    if (OhosLtpoDiagnostics.LOG_ENABLED) {
                        androidx.compose.ui.graphics.kLog.i(
                            "CMP_LTPO frameRateSink.onTranslateVelocity pxPerSecond=$pxPerSecond",
                            "densityScale=$densityScale id=$id",
                        )
                    }
                    frameRateController.voteTranslateVelocity(pxPerSecond, densityScale)
                }
            }

            override fun onAnimateFrameRate(frameRate: Int) {
                val frameRateController = ltpoFrameRateController
                if (!rendererBackendIdExplicitlySet || frameRateController == null) {
                    return
                }
                if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                    OhosTrace.traceSync("LtpoAnimateVote fps=$frameRate") {
                        if (OhosLtpoDiagnostics.LOG_ENABLED) {
                            androidx.compose.ui.graphics.kLog.i(
                                "CMP_LTPO_ANIM frameRateSink.onAnimateFrameRate fps=$frameRate",
                                "id=$id",
                            )
                        }
                        frameRateController.voteAnimateFrameRate(frameRate)
                    }
                } else {
                    if (OhosLtpoDiagnostics.LOG_ENABLED) {
                        androidx.compose.ui.graphics.kLog.i(
                            "CMP_LTPO_ANIM frameRateSink.onAnimateFrameRate fps=$frameRate",
                            "id=$id",
                        )
                    }
                    frameRateController.voteAnimateFrameRate(frameRate)
                }
            }
        }

    private var onRotationChangedDisposable: (() -> Unit)? = null
    private var imeWindowStageEventDisposable: (() -> Unit)? = null
    /**
     * Once ETS rotationChange has delivered at least one value, prefer it over CAPI/fallback so we
     * keep 4-way orientation.
     */
    private var hasReceivedRotationFromEts = false

    internal lateinit var ltpoReportingContext: OhosLtpoReportingContext
        private set

    init {
        if (configuration.id.isBlank()) {
            configuration.id = OhosComposeControllerIdAllocator.allocateAutoControllerId()
            androidx.compose.ui.graphics.kLog.d(
                "ComposeArkUIViewContainer: auto-allocated controller id=${configuration.id}"
            )
        }
        this.id = configuration.id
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
                hasReceivedRotationFromEts = true
                interfaceOrientationState.value = orientation
                // Lightweight: only refresh accessibility focus coordinates after rotation
                // This avoids the heavy onConfigurationUpdate() flow which clears all caches
                androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl
                    .ArkUIXComponentAccessibility
                    .onOrientationChangedGlobally(orientation)
                androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
                    .onDisplayGeometryChanged("rotation:$orientation")
            }
        imeWindowStageEventDisposable =
            windowStageManager.onWindowStageEvent { event ->
                if (event == androidx.compose.ui.arkui.window.WindowStageEvent.ACTIVE) {
                    androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
                        .onDisplayGeometryChanged("windowStage:ACTIVE")
                }
            }
        if (configuration.offscreenCacheEnabled && LayerSnapshotCacheHolder.cache == null) {
            LayerSnapshotCacheHolder.cache = OhosLayerSnapshotCache()
            if (LayerSnapshotCacheHolder.surfacePool == null) {
                LayerSnapshotCacheHolder.surfacePool = DefaultOffscreenSurfacePool()
            }
            if (OhosOffscreenSnapshotBudget.maxSizeBytes == 0L) {
                OhosOffscreenSnapshotBudget.maxSizeBytes = 8L * 1024 * 1024 // 8MB default
            }
            androidx.compose.ui.graphics.kLog.d(
                "LayerSnapshotCache: installed OhosLayerSnapshotCache, budget=${OhosOffscreenSnapshotBudget.maxSizeBytes / (1024 * 1024)}MB"
            )
        }
    }

    internal var nativeSurfaceHasBeenDestroyed = false
    internal var surfaceCallbacksClosed = false

    internal val frameMetricsAutoTraceEnabled: Boolean
        get() = configuration.enableFrameMetricsAutoTrace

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
        mutableStateOf(InterfaceOrientation.Portrait)
    internal val systemThemeState: MutableState<SystemTheme> = mutableStateOf(SystemTheme.Unknown)
    internal val fontWeightScaleState: MutableState<Float> = mutableStateOf(1.0f)
    internal val boldTextEnabledState: MutableState<Boolean> = mutableStateOf(false)

    internal val hapticFeedback: HapticFeedback by lazy { HarmonyOSHapticFeedback(messenger) }

    // Instance-based font settings for multi-window isolation
    internal val fontRastrSettings = FontRastrSettings()

    internal fun currentSemanticsOwner() = mediator?.currentSemanticsOwner()

    // Instance-based resolver wrapped in mutableStateOf to trigger recomposition when replaced upon
    // configuration changes
    internal var fontFamilyResolver: FontFamily.Resolver by
        mutableStateOf(createFontFamilyResolver())
        private set

    override fun onConfigurationUpdate() {
        super.onConfigurationUpdate()
        androidx.compose.ui.graphics.kLog.d(
            "ComposeA11y ComposeArkUIViewContainer onConfigurationUpdate"
        )
        val newWeightScale = this.fontWeightScale
        val newBoldEnabled = this.boldTextEnabled

        fontWeightScaleState.value = newWeightScale
        boldTextEnabledState.value = newBoldEnabled

        // Update instance settings
        fontRastrSettings.fontWeightScale = newWeightScale
        fontRastrSettings.boldTextEnabled = newBoldEnabled

        // Sync to interceptor and clear cache
        OHOSResolveInterceptor.fontWeightScale = newWeightScale
        OHOSResolveInterceptor.boldTextEnabled = newBoldEnabled

        // Re-create resolver to trigger recomposition
        fontFamilyResolver = createFontFamilyResolver()

        syncSystemThemeState()

        mediator?.onConfigurationUpdate()
    }

    override fun onCoordinateOffsetsChanged(
        positionInWindow: Offset,
        positionOnScreen: Offset,
    ) {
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

    /**
     * Resolves [LocalSystemTheme] from ArkTS [compose.ui:Density.getColorMode] (normalized 0=dark,
     * 1=light) and falls back to Skiko [currentSystemTheme] when OHOS reports NOT_SET (-1) or host
     * read fails. Call on configuration updates and on first surface (see Skia/Fusion surface
     * handlers).
     */
    internal fun syncSystemThemeState() {
        try {
            invalidateColorModeCache()
            val ohosColorMode = this.colorMode
            val fromOhos: SystemTheme? =
                when (ohosColorMode) {
                    0 -> SystemTheme.Dark
                    1 -> SystemTheme.Light
                    DensityManager.OHOS_COLOR_MODE_UNRESOLVED -> null
                    else -> null
                }
            val fromSkiko: SystemTheme =
                when (currentSystemTheme) {
                    SkikoSystemTheme.DARK -> SystemTheme.Dark
                    SkikoSystemTheme.LIGHT -> SystemTheme.Light
                    SkikoSystemTheme.UNKNOWN -> SystemTheme.Unknown
                }
            val newTheme = fromOhos ?: fromSkiko
            androidx.compose.ui.graphics.kLog.d(
                "syncSystemThemeState: ohosColorMode=$ohosColorMode fromOhos=$fromOhos fromSkiko=$fromSkiko -> $newTheme"
            )
            if (systemThemeState.value != newTheme) {
                systemThemeState.value = newTheme
            }
        } catch (e: Exception) {
            androidx.compose.ui.graphics.kLog.e("syncSystemThemeState failed: ${e.message}")
        }
    }

    /**
     * Get current interface orientation HarmonyOS implementation: Get direction field from
     * ResourceManager_Configuration
     */
    internal val currentInterfaceOrientation: InterfaceOrientation?
        get() {
            return try {
                val env = requiredEnv
                val jsResMgr = JsEnv.getNamedProperty(context.rawValue, "resourceManager")
                if (jsResMgr == null) {
                    androidx.compose.ui.graphics.kLog.d(
                        "currentInterfaceOrientation: jsResMgr (resourceManager) is null"
                    )
                    return fallbackToContainerSize()
                }

                val nativeResMgr = OH_ResourceManager_InitNativeResourceManager(env, jsResMgr)
                if (nativeResMgr == null) {
                    androidx.compose.ui.graphics.kLog.d(
                        "currentInterfaceOrientation: nativeResMgr is null after OH_ResourceManager_InitNativeResourceManager"
                    )
                    return fallbackToContainerSize()
                }

                memScoped {
                    val configuration = alloc<ResourceManager_Configuration>()

                    // Get ResourceManager_Configuration
                    val errorCode =
                        OH_ResourceManager_GetResourceConfiguration(
                            mgr = nativeResMgr,
                            configuration = configuration.ptr,
                        )
                    if (errorCode == SUCCESS) {
                        val configValue = configuration.readValue()
                        val result =
                            configValue.useContents {
                                val orientation = InterfaceOrientation.fromConfiguration(this)
                                androidx.compose.ui.graphics.kLog.d(
                                    "currentInterfaceOrientation: got orientation from ResourceManager_Configuration: $orientation"
                                )
                                orientation
                            }
                        // Release memory
                        OH_ResourceManager_ReleaseConfiguration(configuration.ptr)

                        result
                    } else {
                        androidx.compose.ui.graphics.kLog.d(
                            "currentInterfaceOrientation: fallback because errorCode != SUCCESS ($errorCode)"
                        )
                        fallbackToContainerSize()
                    }
                }
            } catch (e: Exception) {
                androidx.compose.ui.graphics.kLog.d(
                    "currentInterfaceOrientation: exception caught: ${e.message}"
                )
                fallbackToContainerSize()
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

    /**
     * Update interface orientation state from CAPI/fallback. Only applies when we have not yet
     * received any rotation from ETS rotationChange (API 19+), so that 4-way orientation from ETS
     * is not overwritten by 2-way CAPI on surface change.
     */
    internal fun updateInterfaceOrientationState() {
        if (hasReceivedRotationFromEts) return
        currentInterfaceOrientation?.let { interfaceOrientationState.value = it }
    }

    internal val insetsHolder by lazy { PlatformInsetsHolder(this) }
    private val platformWindowInsets by lazy { OhosPlatformWindowInsets(insetsHolder) }
    internal val deviceInfoManager by lazy { DeviceInfoManager(messenger) }
    internal val mediaQueryManager by lazy { MediaQueryManager(messenger) }
    internal val windowDecorManager by lazy { WindowDecorManager(this) }

    // Render Backend Isolation Lifecycle
    // The InteropContentWrappingDelegate decides how to wrap the content:
    // skia always uses stacked (three TrackInteropContainer layers);
    // fusion decides based on enableCApi and API level.
    internal val wrappedContent: @Composable () -> Unit = {
        ProvideContainerCompositionLocals(this) { interopWrapping.wrapContent { content() } }
    }

    override fun onSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {
        surfaceHandler.onSurfaceCreated(component, width, height)
    }

    internal fun superOnSurfaceCreated(component: OHNativeXComponent, width: Int, height: Int) {
        super.onSurfaceCreated(component, width, height)
    }

    internal fun superOnSurfaceDestroyed() {
        super.onSurfaceDestroyed()
    }

    override fun onSurfaceHide() {
        androidx.compose.ui.graphics.kLog.d("VsyncOnDemand[id=$id] reason=surface_hide")
        androidx.compose.ui.graphics.kLog.d("ArkUIViewController onSurfaceHide id=$id")
        resetFusionRendererFrameState("surface_hide")
        notifyFrameDispatcherPageActive(false)
        super.onSurfaceHide()
        onHideCleanupOnce()
    }

    override fun onSurfaceShow() {
        if (surfaceCallbacksClosed) return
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
        mediator?.onSurfaceShow()
        notifyFrameDispatcherPageActive(true)
        super.onSurfaceShow()
        invalidate()
    }

    override fun onSurfaceChanged(width: Int, height: Int) {
        if (surfaceCallbacksClosed || nativeSurfaceHasBeenDestroyed) return
        OhosTrace.traceSync("ui", "surface", "changed") {
            OhosTrace.traceValue("ui", "surface", "width", width.toLong(), "px")
            OhosTrace.traceValue("ui", "surface", "height", height.toLong(), "px")
            surfaceHandler.onSurfaceChanged(width, height)
        }
    }

    override fun onSurfaceDestroyed() {
        surfaceHandler.onSurfaceDestroyed()
    }

    override fun onHideCleanup() {
        androidx.compose.ui.graphics.kLog.d("ArkUIViewController($id) onHideCleanup (ClearSurface)")
        mediator?.closeRender()
        super.onHideCleanup()
    }

    override fun onBackgroundVsyncPulse(timestamp: Long) {
        mediator?.onBackgroundFramePulse(timestamp)
    }

    override fun hasBackgroundPulseWork(): Boolean {
        return mediator?.hasBackgroundFrameDemand() == true
    }

    override fun onBackgroundIdlePulse() {
        mediator?.onBackgroundIdlePulse()
    }

    override fun aboutToDisappear() {
        // Close the resize gate before the host starts tearing down the controller. ArkUI may
        // still deliver an already queued area-change callback between aboutToDisappear and
        // onSurfaceDestroyed.
        surfaceCallbacksClosed = true
        nativeSurfaceHasBeenDestroyed = true
        windowContext.clearCoordinateOffsets()
        LtpoControllerRegistry.unregister(id)
        ltpoReportingContext.animationAggregator.clearAllFrameRates()
        disposeLtpoFrameRateController()
        onRotationChangedDisposable?.invoke()
        onRotationChangedDisposable = null
        imeWindowStageEventDisposable?.invoke()
        imeWindowStageEventDisposable = null
        super.aboutToDisappear()
        // Only reset global font/accessibility state when this is the last instance (multi-instance
        // isolation)
        if (BasicArkUIViewController.getControllerCount() <= 1) {
            OHOSResolveInterceptor.fontWeightScale = 1.0f
            OHOSResolveInterceptor.boldTextEnabled = false
            OhosOffscreenGlobalCache.releaseIfInstalled()
        }
    }

    override fun onDraw(canvas: Canvas?, timestamp: Long, targetTimestamp: Long) {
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
    }

    override fun dispatchTouchEvent(
        nativeTouchEvent: napi_value,
        ignoreInteropView: Boolean,
    ): Boolean {
        return inputStrategy.onDispatchTouch(nativeTouchEvent)
    }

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
            ohosNativeKeyParamsToComposeKeyEvent(
                keyCode = keyCode,
                nativeAction = nativeAction,
                modifierKeyStates = modifierKeyStates.toULong(),
            )
        return mediator?.dispatchKeyEvent(event) ?: false
    }

    // Render Backend Isolation Frame Dispatch
    override fun shouldRunBackgroundHeartbeat(): Boolean =
        frameDispatcher.shouldRunBackgroundHeartbeat()

    override fun onFrameDrawFinished() {
        if (frameDispatcher.requiresPostDrawFlush()) {
            super.onFrameDrawFinished()
        }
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

    override fun onIdle(timeLeft: Long) {
        frameDispatcher.onIdle(timeLeft)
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

    override fun consumeSystemBackBeforeDispatch(): Boolean =
        systemBackImeInterceptor.consumeBackIfKeyboardVisible()

    override fun onPageShow() {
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

        super.onPageShow()
        androidx.compose.ui.graphics.kLog.d("ComposeA11y ComposeArkUIViewContainer onPageShow")
        mediator?.onPageShow()
    }

    override fun onPageHide() {
        androidx.compose.ui.graphics.kLog.d("ComposeA11y ComposeArkUIViewContainer onPageHide")
        notifyFrameDispatcherPageActive(false)
        mediator?.onPageHide()
        super.onPageHide()
    }

    private fun notifyFrameDispatcherPageActive(active: Boolean) {
        if (!rendererBackendIdExplicitlySet) return
        if (active) frameDispatcher.onPageActive() else frameDispatcher.onPageInactive()
    }

    internal fun initLtpoFrameRateController(frameMgr: napi_value?) {
        ltpoFrameRateController?.disposeReference()
        ltpoFrameRateController = frameMgr?.asOhosLtpoFrameRateController()
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            androidx.compose.ui.graphics.kLog.i(
                "CMP_LTPO initLtpoFrameRateController id=$id",
                "available=${ltpoFrameRateController != null}",
            )
        }
    }

    private fun disposeLtpoFrameRateController() {
        ltpoFrameRateController?.disposeReference()
        ltpoFrameRateController = null
    }

    // Render Backend Isolation Mediator Wiring
    internal fun createMediatorIfNeeded(component: OHNativeXComponent?) {
        if (mediator != null || nativeSurfaceHasBeenDestroyed) return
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

    internal fun disposeMediator() {
        mediator?.dispose()
        mediator = null
    }

    private fun registerLtpoHybridRouting() {
        installOhosLtpoHybridRouting()
        LtpoControllerRegistry.register(id, ltpoReportingContext)
    }

    private fun createMediator(component: OHNativeXComponent?): ComposeSceneMediator {
        val mainDispatcher = MainDispatcherFactory.getDispatcher()
        val frameRecomposer = FrameRecomposer(mainDispatcher, this::invalidate)
        val mediator =
            ComposeSceneMediator(
                controller = this,
                configuration = configuration,
                interopContext = interopContext,
                windowContext = windowContext,
                coroutineContext = mainDispatcher,
                frameRecomposer = frameRecomposer,
                platformWindowInsets = platformWindowInsets,
                frameRateSink = frameRateSink,
                accessibilityProviderHost =
                    if (component != null) {
                        XComponentAccessibilityProviderHost(component)
                    } else {
                        FrameNodeAccessibilityProviderHost(id)
                    },
                composeSceneFactory = { invalidate, platformContext, _ ->
                    createComposeScene(
                        invalidate = invalidate,
                        platformContext = platformContext,
                        frameRecomposer = frameRecomposer,
                    )
                },
                renderDelegateFactory = createMediatorRenderDelegateFactory(this),
            )
        contentBinding.onMediatorCreated(mediator, wrappedContent)
        return mediator
    }

    @OptIn(InternalComposeUiApi::class)
    private fun createComposeScene(
        invalidate: () -> Unit,
        platformContext: PlatformContext,
        frameRecomposer: FrameRecomposer,
    ): ComposeScene {
        // Render Backend Isolation Compose Scene
        // Update initial settings
        fontRastrSettings.fontWeightScale = this.fontWeightScale
        fontRastrSettings.boldTextEnabled = this.boldTextEnabled

        // Update font configuration to the interceptor singleton
        OHOSResolveInterceptor.fontWeightScale = this.fontWeightScale
        OHOSResolveInterceptor.boldTextEnabled = this.boldTextEnabled

        val composeDensity = Density(this.density, this.fontScale)
        androidx.compose.ui.graphics.kLog.d(
            "FONT ComposeArkUIViewContainer createComposeScene density=${composeDensity.density}, fontScale=${composeDensity.fontScale}, fontWeightScale=${this.fontWeightScale}, boldTextEnabled=${this.boldTextEnabled}"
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
                invalidateLayout = this::invalidate,
                invalidateDraw = this::invalidate,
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
                                Offset(
                                    positionInWindow.x.toFloat(),
                                    positionInWindow.y.toFloat(),
                                )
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
        OhosAssetReader.setContext(context)

        val ohosSkiaDirectContext by OhosSkiaDirectContextRegistry.directContextState

        // Monitor font configuration changes to trigger recomposition
        val fontWeightScale = fontWeightScaleState.value
        val boldTextEnabled = boldTextEnabledState.value

        CompositionLocalProvider(
            LocalArkUIViewController provides this,
            LocalLifecycleOwner provides this,
            LocalViewModelStoreOwner provides this,
            LocalSemanticsOwner provides currentSemanticsOwner(),
            LocalNapiEnv provides requiredEnv,
            LocalContext provides context,
            LocalOhosSkiaDirectContext provides ohosSkiaDirectContext,
            LocalUIContext provides uiContext,
            LocalInterfaceOrientation provides interfaceOrientationState.value,
            LocalApiVersion provides this.harmonyApiVersion,
            LocalBackInteropContainer provides requiredBackRootView,
            LocalForeInteropContainer provides requiredForeRootView,
            LocalTouchableInteropContainer provides requiredTouchableRootView,
            LocalArkUIInteropContext provides interopContext,
            LocalSystemTheme provides systemThemeState.value.asSkikoSystemTheme(),
            LocalDeviceInfoManager provides deviceInfoManager,
            LocalFontFamilyResolver provides fontFamilyResolver,
            LocalFontRastrSettings provides fontRastrSettings,
            LocalHapticFeedback provides hapticFeedback,
            LocalPlatformInsetsHolder provides insetsHolder,
            LocalMediaQueryManager provides mediaQueryManager,
            LocalWindowDecorManager provides windowDecorManager,
            LocalSafeArea provides deriveSafeAreaFromInsets(insetsHolder),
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

private fun SystemTheme.asSkikoSystemTheme(): SkikoSystemTheme =
    when (this) {
        SystemTheme.Dark -> SkikoSystemTheme.DARK
        SystemTheme.Light -> SkikoSystemTheme.LIGHT
        SystemTheme.Unknown -> SkikoSystemTheme.UNKNOWN
    }

@OptIn(InternalComposeApi::class)
@Composable
private fun deriveSafeAreaFromInsets(holder: PlatformInsetsHolder): PlatformInsets {
    val density = LocalDensity.current
    return with(density) {
        PlatformInsets(
            left = holder.statusBars.left.toDp(),
            top = holder.statusBars.top.toDp(),
            right = holder.navigationBars.right.toDp(),
            bottom = holder.navigationBars.bottom.toDp(),
        )
    }
}
