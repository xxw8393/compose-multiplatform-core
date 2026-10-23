/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.registerSkiaNativeImageDecoding
import androidx.compose.ui.interop.SkiaInteropViewStrategy
import androidx.compose.ui.res.registerSkiaImageDecodeBackend
import androidx.compose.ui.scene.OhosParallelSceneDrawStrategy

internal fun registerSkiaStrategies() {
    // A `both` build registers both skia and fusion strategies (see StrategyRegistrationConfig);
    // the runtime may run fusion-renderer. The two registrations below are native bridges the
    // host/platform invokes directly (native image decode fn, skia image decode backend) and
    // call skiko skia-only externals; under fusion those symbols have no implementation, so
    // invoke SIGSEGVs (SEGV_ACCERR) and `runCatching` cannot catch it. Same gate as
    // `registerSkiaRendererBackendHooks()`: register only for skia.
    // Note: fusion is already short-circuited by `directContext == null`
    // (`tryLoadImageBitmapWithNativeDma` entry). This makes that remote invariant an explicit
    // defense without changing any reachable path.
    // Note: do not call resolveActiveRendererBackendId() during registration — this function
    // *is* the registration entry, the factory table is still empty, and it would throw
    // "No strategies registered" (skia source-set startup → FileFailedToInitializeException).
    val backendId = resolveBackendIdDuringRegistration()
    if (backendId == SKIA_BACKEND_ID) {
        installSkiaOnlyRegistrations()
    } else {
        kLog.i(
            "registerSkiaStrategies skip skia-only native decode bridge: " +
                "active backend=$backendId (skia=$SKIA_BACKEND_ID)"
        )
    }
    registerSkiaRendererFactories(
        StrategyFactories(
            provideRendererLocals = { container, content ->
                ProvideSkiaCompositionLocals(container, content)
            },
            surfaceHandler = { container -> SkiaRendererSurfaceLifecycleHandler(container) },
            frameDispatcher = { container ->
                SkiaRendererFrameDispatcher(
                    container = container,
                    context = getOrCreateSkiaRendererContext(container),
                )
            },
            drawPipeline = { container -> SkiaRendererDrawPipeline(container) },
            inputStrategy = { container -> SkiaRendererInputStrategy(container) },
            contentBinding = { SkiaRendererContentBindingStrategy() },
            interopWrapping = { container -> SkiaInteropContentWrappingDelegate(container) },
            interopViewStrategy = { SkiaInteropViewStrategy() },
            uiDvsyncStrategy = NoOpUiDvsyncStrategy,
            sceneDrawStrategy = { OhosParallelSceneDrawStrategy() },
            mediatorDelegate = { container ->
                { sceneProvider ->
                    SkiaRendererMediatorDelegate(
                        sceneProvider = sceneProvider,
                        container = container,
                        context = getOrCreateSkiaRendererContext(container),
                    )
                }
            },
            // nestedScrollSupport: omitted — defaults to NoOpNestedScrollSupport.
            // Skia self-rendering does not bridge Compose<->ArkUI nested scroll.
            //
            // Under `both`, the registration-time backend is always
            // `CONFIGURED_BACKEND_IDS.first()` (usually fusion), while the host switches with
            // `setRendererBackendId(skia)` at runtime; skia-only bridges/hooks gated on the
            // registration-time backend would never install, so eglReady stays false and no
            // DirectContext is created. `setRendererBackendId` assigns `rendererBackendId` then
            // calls `factoriesFor(id)?.onActivated`, and factoriesFor returns this factory set
            // only when id==SKIA, so entering this callback means "current backend = skia".
            onActivated = {
                installSkiaOnlyRegistrations()
                kLog.i("registerSkiaStrategies install skia-only bridges+hooks on activation.")
            },
        )
    )
    kLog.i("registerSkiaRendererStrategies succeed.")
}

/** Set once so repeated activations (or activation after eager registration) never double-install. */
private var skiaOnlyRegistrationsInstalled = false

/**
 * Installs the skia-only native bridges + host hooks. Idempotent; the caller must have verified that
 * skia is the active backend (they call into skiko's skia-only externals, which a fusion-only build
 * does not link).
 */
private fun installSkiaOnlyRegistrations() {
    if (skiaOnlyRegistrationsInstalled) return
    skiaOnlyRegistrationsInstalled = true
    registerSkiaNativeImageDecoding()
    registerSkiaImageDecodeBackend()
    registerSkiaRendererBackendHooks()
}
