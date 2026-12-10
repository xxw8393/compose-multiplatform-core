/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LinearMotionBackend
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_getHarmonyApiVersion
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.SceneDrawStrategy
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlin.concurrent.Volatile

internal fun activeLayerMotionStrategy(): LinearMotionBackend? = activeFactories().layerMotion

internal data class StrategyFactories(
    val surfaceHandler: (ComposeArkUIViewContainer) -> SurfaceLifecycleHandler,
    val frameDispatcher: (ComposeArkUIViewContainer) -> FrameDispatcher,
    val drawPipeline: (ComposeArkUIViewContainer) -> DrawPipeline,
    val inputStrategy: (ComposeArkUIViewContainer) -> InputStrategy,
    val contentBinding: () -> ContentBindingStrategy,
    val mediatorDelegate: (ComposeArkUIViewContainer) -> ((() -> ComposeScene) -> MediatorRenderDelegate),
    val provideRendererLocals: @Composable (ComposeArkUIViewContainer, @Composable () -> Unit) -> Unit =
        { _, content -> content() },
    val interopWrapping: (ComposeArkUIViewContainer) -> InteropContentWrappingDelegate,
    val interopViewStrategy: () -> InteropViewStrategy,
    val uiDvsyncStrategy: UiDvsyncStrategy = NoOpUiDvsyncStrategy,
    val layerMotion: LinearMotionBackend? = null,
    val sceneDrawStrategy: (() -> SceneDrawStrategy)? = null,
    /**
     * Nested-scroll support is fusion-only. The default [NoOpNestedScrollSupport] lets backends
     * that don't support nested scroll (e.g. skia self-rendering) omit this field entirely;
     * fusion overrides it explicitly in its registration.
     */
    val nestedScrollSupport: () -> NestedScrollSupport = { NoOpNestedScrollSupport },
    val onActivated: () -> Unit = {},
)

// ──────────────────────────────────────────────────────────────────────────────
// Initialization contract (MUST be respected by all callers):
//
//   1. [framework, ArkTS thread] At app startup, before any Compose view is created:
//          setRendererBackendId(backendId)   ← sets the runtime backend choice
//          (internally calls bootstrapStrategyRegistration)
//
//   2. [framework, ArkTS thread] Strategy registration is triggered by
//      bootstrapStrategyRegistration(). registerFusionRendererFactories /
//      registerSkiaRenderFactories are called synchronously, on the same thread as step 1.
//
//   3. [framework, any thread] activeFactories() / create*() may only be called AFTER
//      setRendererBackendId has returned. If called before (e.g. from a background thread
//      that races app init), the "No strategies registered" error will be thrown.
//
//   Thread-safety note: rendererBackendId is @Volatile. Factory vars (fusionRendererFactories /
//   skiaRenderFactories) are currently written once before any read (single-threaded ArkTS init),
//   so plain-var is acceptable. If multi-threaded calls to setRendererBackendId become possible,
//   both factory vars must also be @Volatile or protected by a lock.
// ──────────────────────────────────────────────────────────────────────────────

@Volatile
private var rendererBackendId: Int = CONFIGURED_BACKEND_IDS.first()

private var fusionRendererFactories: StrategyFactories? = null
private var skiaRendererFactories: StrategyFactories? = null

// Eagerly bootstrap strategy registration at KN module load time.
//
// Problem: ArkTS page lifecycle (@Entry onPageShow) fires AFTER the @Entry component's
// onDidBuild but BEFORE child components' aboutToAppear (lazy-expansion behavior per
// HarmonyOS docs). Compose.aboutToAppear() is the normal trigger for setRendererBackendId,
// so when onPageShow calls into the rendering pipeline first, no strategies are registered
// yet and resolveActiveBackendId() throws "No strategies registered".
//
// Fix: trigger strategy registration as a top-level property initializer.
// Kotlin/Native runs all top-level property initializers (in declaration order) before
// executing any function in this file. So the first call to resolveActiveBackendId() —
// regardless of which lifecycle callback caused it — will find strategies already registered.
//
// IMPORTANT: this property MUST be declared AFTER fusionRendererFactories/skiaRenderFactories.
// registerXxxStrategies() writes to those vars; if this init ran first, the subsequent
// `= null` initializers would overwrite the registered factories.
@Suppress("unused")
private val strategiesBootstrap: Unit = bootstrapStrategyRegistration()

internal fun setRendererBackendId(id: Int) {
    bootstrapStrategyRegistration()
    validateRequestedBackendId(id)
    rendererBackendId = id
    factoriesFor(id)?.onActivated?.invoke()
    kLog.d("RendererBackendProvider rendererBackendId=$id")
}

internal fun isFusionRenderer(): Boolean = resolveActiveBackendId() == FUSION_RENDERER_BACKEND_ID

/** Returns the renderer selected by the CMP strategy registry for the native export bridge. */
@InternalComposeUiApi
public fun resolveActiveRendererBackendId(): Int = resolveActiveBackendId()

/**
 * Registration-time backend probe: `registerXxxStrategies()` runs while factories are still
 * empty, so `resolveActiveRendererBackendId()` hits the `registered.isEmpty()` branch and
 * throws "No strategies registered" (see step 3 in the file header), which aborts startup with
 * `FileFailedToInitializeException`. When the table is empty, fall back to the first
 * compile-time configured backend.
 *
 * Under `both`, registration order is fixed fusion→skia (see `rendererConfig/both`
 * `registerConfiguredRendererStrategies`); by the time skia registers the table is non-empty,
 * matching "default fusion, ArkTS overrides at runtime". Under the `skia` source set the probe
 * is always skia itself.
 */
internal fun resolveBackendIdDuringRegistration(): Int =
    if (registeredBackendIds().isEmpty()) CONFIGURED_BACKEND_IDS.first() else resolveActiveBackendId()

internal fun registerFusionRendererFactories(factories: StrategyFactories) {
    fusionRendererFactories = factories
}

internal fun registerSkiaRendererFactories(factories: StrategyFactories) {
    skiaRendererFactories = factories
}

private fun backendName(backendId: Int): String = when (backendId) {
    SKIA_BACKEND_ID -> "skia"
    FUSION_RENDERER_BACKEND_ID -> "fusion-renderer"
    else -> "unknown($backendId)"
}

private fun registeredBackendIds(): List<Int> = buildList {
    if (skiaRendererFactories != null) add(SKIA_BACKEND_ID)
    if (fusionRendererFactories != null) add(FUSION_RENDERER_BACKEND_ID)
}

private fun factoriesFor(backendId: Int): StrategyFactories? = when (backendId) {
    SKIA_BACKEND_ID -> skiaRendererFactories
    FUSION_RENDERER_BACKEND_ID -> fusionRendererFactories
    else -> null
}

private fun validateRequestedBackendId(requestedBackendId: Int) {
    if (requestedBackendId in CONFIGURED_BACKEND_IDS) return

    error(
        "Renderer backend mismatch: requested=${backendName(requestedBackendId)} (id=$requestedBackendId), " +
            "configured=$CONFIGURED_BACKEND_MODE, " +
            "allowed=${CONFIGURED_BACKEND_IDS.map(::backendName)}."
    )
}

private fun resolveActiveBackendId(): Int {
    val registered = registeredBackendIds()
    if (registered.isEmpty()) {
        error(
            "No strategies registered. Ensure at least one rendering module is included in the build " +
                "(check compose.ohos.rendererbackend configuration)."
        )
    }

    validateRequestedBackendId(rendererBackendId)
    if (rendererBackendId !in registered) {
        error(
            "Configured renderer backend is not registered: requested=${backendName(rendererBackendId)} " +
                "(id=$rendererBackendId), registered=${registered.map(::backendName)}, " +
                "configured=$CONFIGURED_BACKEND_MODE."
        )
    }

    return rendererBackendId
}

private fun activeFactories(): StrategyFactories {
    val resolvedBackendId = resolveActiveBackendId()
    return factoriesFor(resolvedBackendId)
    ?: error("Resolved backend is unavailable. requested=$rendererBackendId, resolved=$resolvedBackendId.")
}

internal fun createSurfaceLifecycleHandler(container: ComposeArkUIViewContainer): SurfaceLifecycleHandler =
    activeFactories().surfaceHandler(container)

internal fun createFrameDispatcher(container: ComposeArkUIViewContainer): FrameDispatcher =
    activeFactories().frameDispatcher(container)

internal fun createDrawPipeline(container: ComposeArkUIViewContainer): DrawPipeline =
    activeFactories().drawPipeline(container)

internal fun createSceneDrawStrategy(): SceneDrawStrategy? =
    activeFactories().sceneDrawStrategy?.invoke()

internal fun acquireRendererUiDvsyncForFling(
    container: ComposeArkUIViewContainer
): (() -> Unit)? = activeFactories().uiDvsyncStrategy.acquireForFling(container)

internal fun createInputStrategy(container: ComposeArkUIViewContainer): InputStrategy =
    activeFactories().inputStrategy(container)

internal fun createContentBindingStrategy(): ContentBindingStrategy =
    activeFactories().contentBinding()

internal fun createMediatorRenderDelegateFactory(container: ComposeArkUIViewContainer): (() -> ComposeScene) -> MediatorRenderDelegate =
    activeFactories().mediatorDelegate(container)

internal fun createInteropContentWrappingDelegate(container: ComposeArkUIViewContainer): InteropContentWrappingDelegate =
    activeFactories().interopWrapping(container)

private val cachedInteropViewStrategy: InteropViewStrategy by lazy {
    activeFactories().interopViewStrategy()
}

internal fun interopViewStrategy(): InteropViewStrategy = cachedInteropViewStrategy

private val cachedNestedScrollSupport: NestedScrollSupport by lazy {
    activeFactories().nestedScrollSupport()
}

// [API17 compat] Nested scroll relies on Scroller.contentSize() (@since 22; some early API 22 SDKs
// ship without it). Below API 23 turn the whole feature off — every entry point routes through
// nestedScrollSupport(), so returning the NoOp backend degrades ChildScrollSinkEffect / parent
// connection / installOuterCApi / the @CName consume·stop shims to native scrolling. Mirrors the
// ETS-side gate in fusionRenderer/ArkUIView.ets (keep MIN in sync). Cached: device API is fixed.
private const val MIN_NESTED_SCROLL_API: Int = 23

private val nestedScrollEnabledByApi: Boolean by lazy {
    androidx_compose_ui_arkui_utils_getHarmonyApiVersion() >= MIN_NESTED_SCROLL_API
}

/**
 * [API17 compat] Whether the nested-scroll feature is enabled on this device (>= [MIN_NESTED_SCROLL_API]).
 * The strategy entry points self-gate via [nestedScrollSupport] returning NoOp, but the C→A inner
 * driver paths are marker-based (not routed through it), so the interop render nodes must consult this
 * directly to avoid disabling the inner's native scroll (`enableScrollInteraction(false)`) on a device
 * where nothing drives it → frozen inner.
 */
internal fun isNestedScrollEnabledByApi(): Boolean = nestedScrollEnabledByApi

internal fun nestedScrollSupport(): NestedScrollSupport =
    if (nestedScrollEnabledByApi) cachedNestedScrollSupport else NoOpNestedScrollSupport

@Composable
internal fun ProvideRendererLocals(container: ComposeArkUIViewContainer, content: @Composable () -> Unit) {
    activeFactories().provideRendererLocals(container, content)
}
