/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.SingleComposeSceneRenderingScope
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlin.concurrent.Volatile

internal data class StrategyFactories(
    val surfaceHandler: (ComposeArkUIViewContainer) -> SurfaceLifecycleHandler,
    val frameDispatcher: (ComposeArkUIViewContainer) -> FrameDispatcher,
    val drawPipeline: (ComposeArkUIViewContainer) -> DrawPipeline,
    val inputStrategy: (ComposeArkUIViewContainer) -> InputStrategy,
    val contentBinding: () -> ContentBindingStrategy,
    val mediatorDelegate: (InternalArkUIViewController) -> ((() -> ComposeScene, FrameRecomposer, SingleComposeSceneRenderingScope) -> MediatorRenderDelegate),
    val provideRendererLocals: @Composable (ComposeArkUIViewContainer, @Composable () -> Unit) -> Unit =
        { _, content -> content() },
    val interopWrapping: (ComposeArkUIViewContainer) -> InteropContentWrappingDelegate,
    val interopViewStrategy: () -> InteropViewStrategy,
    val uiDvsyncStrategy: UiDvsyncStrategy = NoOpUiDvsyncStrategy,
    /**
     * Nested-scroll support is fusion-only. The default [NoOpNestedScrollSupport] lets backends
     * that don't support nested scroll (e.g. skia self-rendering) omit this field entirely;
     * fusion overrides it explicitly in its registration.
     */
    val nestedScrollSupport: () -> NestedScrollSupport = { NoOpNestedScrollSupport },
)

private const val SKIA_BACKEND_ID = 0
private const val FUSION_RENDERER_BACKEND_ID = 1

// ──────────────────────────────────────────────────────────────────────────────
// Initialization contract (MUST be respected by all callers):
//
//   1. [framework, ArkTS thread] At app startup, before any Compose view is created:
//          setRendererBackendId(backendId)   ← sets the runtime backend choice
//          (internally calls bootstrapStrategyRegistration → ensureInitialized)
//
//   2. [framework, ArkTS thread] Strategy registration happens inside ensureInitialized(),
//      triggered by bootstrapStrategyRegistration(). registerFusionRendererFactories /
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
private var rendererBackendId: Int = defaultConfiguredBackendId()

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
// Fix: trigger ensureStrategiesInitialized() as a top-level property initializer.
// Kotlin/Native runs all top-level property initializers (in declaration order) before
// executing any function in this file. So the first call to resolveActiveBackendId() —
// regardless of which lifecycle callback caused it — will find strategies already registered.
//
// IMPORTANT: this property MUST be declared AFTER fusionRendererFactories/skiaRenderFactories.
// registerXxxStrategies() writes to those vars; if this init ran first, the subsequent
// `= null` initializers would overwrite the registered factories.
@Suppress("unused")
private val strategiesBootstrap: Unit = ensureStrategiesInitialized()

internal fun setRendererBackendId(id: Int) {
    bootstrapStrategyRegistration()
    validateRequestedBackendId(id)
    rendererBackendId = id
    kLog.d("RendererBackendProvider rendererBackendId=$id")
}

internal fun isFusionRenderer(): Boolean = resolveActiveBackendId() == FUSION_RENDERER_BACKEND_ID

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
    val allowedBackendIds = configuredBackendIds()
    if (requestedBackendId in allowedBackendIds) return

    error(
        "Renderer backend mismatch: requested=${backendName(requestedBackendId)} (id=$requestedBackendId), " +
            "configured=${configuredBackendMode()}, allowed=${allowedBackendIds.map(::backendName)}, " +
            "coreSupported=${coreSupportedBackendIds().map(::backendName)}."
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
                "(id=$rendererBackendId), registered=${registered.map(::backendName)}, configured=${configuredBackendMode()}."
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

internal fun acquireRendererUiDvsyncForFling(
    container: ComposeArkUIViewContainer
): (() -> Unit)? = activeFactories().uiDvsyncStrategy.acquireForFling(container)

internal fun createInputStrategy(container: ComposeArkUIViewContainer): InputStrategy =
    activeFactories().inputStrategy(container)

internal fun createContentBindingStrategy(): ContentBindingStrategy =
    activeFactories().contentBinding()

internal fun createMediatorRenderDelegateFactory(
    controller: InternalArkUIViewController
): (() -> ComposeScene, FrameRecomposer, SingleComposeSceneRenderingScope) -> MediatorRenderDelegate =
    activeFactories().mediatorDelegate(controller)

internal fun createInteropContentWrappingDelegate(container: ComposeArkUIViewContainer): InteropContentWrappingDelegate =
    activeFactories().interopWrapping(container)

private val cachedInteropViewStrategy: InteropViewStrategy by lazy {
    activeFactories().interopViewStrategy()
}

internal fun interopViewStrategy(): InteropViewStrategy = cachedInteropViewStrategy

private val cachedNestedScrollSupport: NestedScrollSupport by lazy {
    activeFactories().nestedScrollSupport()
}

internal fun nestedScrollSupport(): NestedScrollSupport = cachedNestedScrollSupport

@Composable
internal fun ProvideRendererLocals(container: ComposeArkUIViewContainer, content: @Composable () -> Unit) {
    activeFactories().provideRendererLocals(container, content)
}
