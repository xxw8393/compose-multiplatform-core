/*
 * Copyright 2026 Eazytec Co., Ltd.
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

package androidx.compose.ui.platform

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosOffscreenGlobalCache
import androidx.compose.ui.res.OhosDeferredNoCopySkiaImageRelease
import androidx.compose.ui.res.OhosImageCache
import androidx.compose.ui.res.OhosSessionBoundImageReloadScheduler
import androidx.compose.ui.text.InternalTextApi
import androidx.compose.ui.text.platform.OhosFontCacheConfig
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
import androidx.compose.ui.text.platform.TextPlatformFontCache
import androidx.compose.ui.text.platform.TextPlatformLayoutCache
import androidx.compose.ui.text.platform.clearOhosSkiaTypefaceCache
import androidx.compose.ui.window.ComposeArkUIViewContainer
import org.jetbrains.skia.Graphics
import org.jetbrains.skia.drainOhosSurfaceBufferReleases

@OptIn(InternalComposeUiApi::class, InternalComposeApi::class, InternalTextApi::class)
internal fun registerSkiaRendererBackendHooks() {
    // A `both` build registers **both** skia and fusion strategies, but the runtime may run
    // fusion-renderer. Almost every hook body below calls skiko skia-only externals
    // (`Graphics.*`, `drainOhosSurfaceBufferReleases()`, …); under fusion those symbols have no
    // implementation, so calling them SIGSEGVs (SEGV_ACCERR). SIGSEGV is not a throwable, so
    // `runCatching` cannot catch it. Host low-memory / hide reclaim invoke these hooks.
    // Gate the whole registration on the current backend: register only for skia.
    // This runs during strategy registration (factory table still empty under the skia source
    // set), so use the registration-safe probe: resolveActiveRendererBackendId() would throw
    // "No strategies registered" ⇒ startup FileFailedToInitializeException.
    val backendId = resolveBackendIdDuringRegistration()
    if (backendId != SKIA_BACKEND_ID) {
        println("[SkiaHooks] skip registration: active backend=$backendId (skia=$SKIA_BACKEND_ID)")
        return
    }
    SkiaNativeCompatProbe.installIfNeeded()
    SkiaNativeGpuImageBitmapDrawGate.installIfNeeded()
    // Skia font strike cache budget via Graphics.fontCacheLimit. Only applied when
    // OhosFontCacheConfig.enableFontGlobalCacheLimit is true; disable restores the captured
    // pre-policy limit (never writes -1). Placed after the backend gate so fusion never touches
    // that skia symbol.
    installFontGlobalCacheBudgetFromConfig()
    // ui-text SkiaTypefaceCache (L3 system typefaces) has no skikoMain clear-hook field, so
    // attach a LowMemory callback here, aligned with OhosLowMemoryDefaults.fontCacheCallback
    // Low/Critical levels.
    LowMemoryMonitor.addCallback(ohosSkiaTypefaceCacheTrimCallback)
    SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases = {
        runCatching { drainOhosSurfaceBufferReleases() }
    }
    SelfRenderBackendHooks.prepareFrameSession = { controllerId, isEglReady ->
        SkiaNativeGpuImageBitmapDrawGate.onFrameSessionPrepared(controllerId)
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        session.markEglReady(isEglReady())
        session.currentGeneration()
    }
    SelfRenderBackendHooks.isEglCurrentOnCallingThread = { controllerId ->
        BasicArkUIViewController.getController(controllerId)?.isEglCurrent() == true
    }
    SelfRenderBackendHooks.onDirectContextGenerationChanged =
        { controllerId, prevGeneration, newGeneration ->
            kLog.d(
                "ArkUIViewController($controllerId) DirectContext generation $prevGeneration -> $newGeneration, " +
                    "invalidate for image reload"
            )
            // Purge abandoned-reload bookkeeping from prior generations now instead of waiting for
            // the
            // next draw-time schedule.
            OhosSessionBoundImageReloadScheduler.onSessionGenerationChanged(
                controllerId,
                newGeneration,
            )
            val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            val controller = BasicArkUIViewController.getController(controllerId)
            // DirectContext is created inside ensureSurface() during onDraw — generation bumps
            // after
            // pre-draw. Refresh synchronously once GL context exists; defer when inactive,
            // disposed, or
            // while hidden multi-instance peers are still registered (multi-instance back → home).
            val canSyncRefresh =
                controller != null &&
                    controller.isActive() &&
                    session.isDirectContextValid &&
                    !OhosSkiaDirectContextRegistry.shouldDeferCompositionRefreshForPeerTeardown(
                        controllerId
                    )
            if (canSyncRefresh) {
                SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh?.invoke(controllerId)
            } else {
                session.markPendingCompositionRefresh()
            }
        }
    SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh =
        prepareSkiaGenerationCompositionRefresh@{ controllerId ->
            val controller = BasicArkUIViewController.getController(controllerId)
            if (controller == null) {
                kLog.d("SkiaSession($controllerId) composition refresh skipped (controller gone)")
                return@prepareSkiaGenerationCompositionRefresh
            }
            if (!controller.isActive()) {
                OhosSkiaDirectContextRegistry.sessionFor(controllerId)
                    .markPendingCompositionRefresh()
                kLog.d("SkiaSession($controllerId) composition refresh deferred (inactive)")
                return@prepareSkiaGenerationCompositionRefresh
            }
            val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            if (session.markCompositionRefreshIfNeeded()) {
                // Surface-show often runs prepareRefresh before ensureSurface publishes DC.
                // Classifying that hole as full_text_image bumped the text epoch and built a new
                // FontMgr on the main thread (THREAD_BLOCK_6S). Defer the text tier until DC is
                // live; keep pending so the create→generation path retries. Image L2 still clears.
                if (!session.isDirectContextValid || !session.isEglReady) {
                    session.markPendingCompositionRefresh()
                    OhosImageCache.clearForController(controllerId)
                    controller.invalidate()
                    kLog.d(
                        "SkiaSession($controllerId) composition refresh gen=${session.currentGeneration()} " +
                            "mode=deferred_until_dc " +
                            "egl=${session.isEglReady} dcValid=${session.isDirectContextValid} " +
                            "activeControllers=${BasicArkUIViewController.getActiveControllerCount()}"
                    )
                    return@prepareSkiaGenerationCompositionRefresh
                }
                // A recreated DirectContext holds no GPU caches (text glyphs, offscreen layers), so
                // force a full refresh; image-only would leave stale text/glyph textures that draw
                // black/missing after the instance returns (multi-instance back → home).
                // Capture once: parallel recreate between decide and record must not advance the
                // recorded creation sequence past the sequence this refresh actually classified.
                val refreshSnapshot = session.captureDirectContextRefreshSnapshot()
                val softImageOnly = !refreshSnapshot.contextRecreated
                session.recordRefreshContextIdentity(refreshSnapshot)
                kLog.d(
                    "SkiaSession($controllerId) composition refresh gen=${session.currentGeneration()} " +
                        "mode=${if (softImageOnly) "image_only" else "full_text_image"} " +
                        "contextRecreated=${refreshSnapshot.contextRecreated} " +
                        "creationSeq=${refreshSnapshot.creationSequence} " +
                        "activeControllers=${BasicArkUIViewController.getActiveControllerCount()}"
                )
                if (softImageOnly) {
                    // `@gen` bump while EGL/DirectContext stay ready (L2 invalidate on Hide / route /
                    // scroll settle): session-bound bitmaps reload asynchronously — do NOT clear
                    // text/font caches here. Clearing them without a recreated DirectContext leaves
                    // stale glyph textures on screen (smeared/ghosted text that only recovers after
                    // the page is re-entered).
                    OhosImageCache.clearForController(controllerId)
                    controller.invalidate()
                } else {
                    clearTextAndImageCachesForCompositionRefresh(controllerId)
                    // Text/font caches above were cleared, so the resolver must be rebuilt. Only
                    // this (text-invalidating) tier bumps the epoch: the resolver owns a fresh
                    // FontCache/FontCollection, and bumping it on an image-only refresh would drop
                    // every resolved typeface while the DirectContext stays alive.
                    session.bumpTextLayoutRefreshEpoch()
                    OhosOffscreenGlobalCache.clearSnapshotEntriesIfInstalled()
                    LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
                    OhosTextSkiaReloadScheduler.markAfterCacheReclaim(
                        reason = "skia_gen_full_refresh",
                        controllerId = controllerId,
                        severity = OhosTextSkiaReloadScheduler.Severity.Critical,
                    )
                    // Deliberately not synchronous: the Critical staggered rebuild reshapes text and
                    // repaints over later frames, so the current gesture/frame is never torn down.
                    OhosTextSkiaReloadScheduler.onPageShow(controllerId)
                }
            } else {
                kLog.d(
                    "SkiaSession($controllerId) composition refresh skipped gen=${session.currentGeneration()}"
                )
            }
        }
    SelfRenderBackendHooks.runPreDrawSkiaGenerationRefreshIfNeeded =
        runPreDrawSkiaGenerationRefreshIfNeeded@{ controllerId, prevGeneration, isActive ->
            if (!isActive) return@runPreDrawSkiaGenerationRefreshIfNeeded false
            if (
                OhosSkiaDirectContextRegistry.shouldDeferCompositionRefreshForPeerTeardown(
                    controllerId
                )
            ) {
                return@runPreDrawSkiaGenerationRefreshIfNeeded false
            }
            val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            if (!session.isDirectContextValid) {
                return@runPreDrawSkiaGenerationRefreshIfNeeded false
            }
            val generationDrift =
                prevGeneration != null && session.currentGeneration() != prevGeneration
            if (!session.hasPendingCompositionRefresh() && !generationDrift) {
                return@runPreDrawSkiaGenerationRefreshIfNeeded false
            }
            SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh?.invoke(controllerId)
            true
        }
    SelfRenderBackendHooks.resetSkiaGpuSessionForPeerTeardown = { controllerId ->
        (BasicArkUIViewController.getController(controllerId) as? ComposeArkUIViewContainer)
            ?.resetSkiaGpuSessionForPeerDisruption()
    }
    SelfRenderBackendHooks.ensureSkiaDirectContextBeforeRefresh =
        ensureSkiaDirectContextBeforeRefresh@{ controllerId ->
            val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            if (
                !session.hasPendingCompositionRefresh() ||
                    session.isDirectContextValid ||
                    !session.isEglReady
            ) {
                return@ensureSkiaDirectContextBeforeRefresh
            }
            (BasicArkUIViewController.getController(controllerId) as? ComposeArkUIViewContainer)
                ?.ensureSkiaDirectContextForRefresh()
        }
    SelfRenderBackendHooks.releaseHideCleanup = { controllerId, releaseEgl ->
        kLog.i("MEMPROBE:", "releaseHideCleanup enter controllerId=$controllerId") // MEMPROBE(remove)
        OhosDeferredNoCopySkiaImageRelease.drainPendingImmediately(controllerId)
        // Second drain on deferred EGL teardown (onSurfaceHide already drained once).
        SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
        OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            .markEglReady(ready = false, bumpGeneration = false)
        val sharedDisplayTerminated = releaseEgl()
        kLog.i(
            "MEMPROBE:",
            "releaseHideCleanup controllerId=$controllerId sharedDisplayTerminated=$sharedDisplayTerminated",
        ) // MEMPROBE(remove)
        // Per-instance hide cleanup only destroys this instance's surface/context; the shared EGL
        // display is kept while other XComponent renders remain. Resetting active peers in that
        // case
        // disposes their DirectContext mid-frame and causes black frames / corruption on scroll.
        if (sharedDisplayTerminated) {
            OhosSkiaDirectContextRegistry.notifyActivePeersAfterSessionGpuTeardown(controllerId)
        } else {
            OhosSkiaDirectContextRegistry.notifyActivePeersAfterPeerHideCleanupLight(controllerId)
        }
    }
    SelfRenderBackendHooks.disposeControllerSession = { controllerId ->
        OhosSessionBoundImageReloadScheduler.removeController(controllerId)
        // Without this a destroyed controller id gets re-added by flush() on every pass
        // (getController returns null -> treated as "inactive, keep pending"), so it accumulates
        // forever and pins pendingSeverity at Critical for the whole process.
        OhosTextSkiaReloadScheduler.removeController(controllerId)
        OhosDeferredNoCopySkiaImageRelease.drainPendingImmediately(controllerId)
        OhosSkiaDirectContextRegistry.removeSession(controllerId)
        OhosSkiaDirectContextRegistry.invalidateActiveControllersWithPendingCompositionRefresh(
            controllerId
        )
    }
    SelfRenderBackendHooks.isEglReadyForBackgroundPulse = { controllerId ->
        OhosSkiaDirectContextRegistry.sessionFor(controllerId).isEglReady
    }
    SelfRenderBackendHooks.isSkiaDirectContextReadyForComposition = { controllerId ->
        OhosSkiaDirectContextRegistry.sessionFor(controllerId).isDirectContextValid
    }
    SelfRenderBackendHooks.syncSkiaSessionEglReadyFromNative = { controllerId, isEglReady ->
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        val ready = isEglReady()
        if (ready) {
            // Surface show / recreate: allow parallel recover after hide latch.
            session.allowEglRecoverAfterSurfaceShow()
        }
        if (ready != session.isEglReady) {
            // Bump generation when EGL drops so GPU-scoped bitmaps reload after surface show /
            // DirectContext rebuild (bumpGeneration=false left stale no-copy refs on screen-off).
            session.markEglReady(ready, bumpGeneration = !ready)
            kLog.d("ArkUIViewController($controllerId) syncSkiaSessionEglReady ready=$ready")
        }
    }
    SelfRenderBackendHooks.installOffscreenLayerCacheIfNeeded =
        { offscreenCacheEnabled, budgetBytes ->
            OhosOffscreenGlobalCache.installIfNeeded(offscreenCacheEnabled, budgetBytes)
        }
    SelfRenderBackendHooks.releaseOffscreenGlobalCacheIfInstalled = {
        OhosOffscreenGlobalCache.releaseIfInstalled()
    }
}

/** Text caches always clear; ArkTS locale refresh only when NAPI provider is live. */
@OptIn(InternalTextApi::class)
private fun clearTextAndImageCachesForCompositionRefresh(controllerId: String) {
    TextPlatformLayoutCache.clear()
    TextPlatformFontCache.clearGlobalTypefaceCache()
    TextPlatformFontCache.clearFontLoadCaches()
    // Reference impl cleared this inside TextPlatformFontCache.clearFontLoadCaches() (hook
    // field). This repo's skikoMain has no such field, so clear explicitly on hide / route /
    // full-refresh paths.
    clearOhosSkiaTypefaceCache()
    OhosTextPlatformProviderRegistry.getTextPlatformProvider()?.invalidatePlatformCaches()
    OhosImageCache.clearForController(controllerId)
}

/**
 * OHOS LowMemory trim of ui-text's `SkiaTypefaceCache` (L3 system-font typefaces).
 *
 * Mirrors `OhosLowMemoryDefaults.fontCacheCallback`'s use of
 * `TextPlatformFontCache.clearFontLoadCaches()`: Low / Critical only (Moderate keeps the resolved
 * typefaces, which is where the reference implementation's extra hook sits inside
 * `clearFontLoadCaches()`), gated by `OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()`.
 */
@OptIn(InternalTextApi::class)
private val ohosSkiaTypefaceCacheTrimCallback = OnLowMemoryCallback { level, _ ->
    if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@OnLowMemoryCallback
    if (level == LowMemoryLevel.Low || level == LowMemoryLevel.Critical) {
        clearOhosSkiaTypefaceCache()
        kLog.i("LowMemory: OhosSkiaTypefaceCache trim level=${level.name}")
    }
}

/** Captured once so disable restores Skia's prior limit instead of writing -1 (SIZE_MAX). */
private var fontCacheLimitBeforePolicy: Int? = null

private fun captureFontCacheLimitBeforePolicy() {
    if (fontCacheLimitBeforePolicy != null) return
    fontCacheLimitBeforePolicy = runCatching { Graphics.fontCacheLimit }.getOrNull()
}

@OptIn(InternalTextApi::class)
private fun installFontGlobalCacheBudgetFromConfig() {
    captureFontCacheLimitBeforePolicy()
    OhosFontCacheConfig.onBudgetChanged = { budgetBytes -> applyFontGlobalCacheBudget(budgetBytes) }
    if (OhosFontCacheConfig.enableFontGlobalCacheLimit) {
        applyFontGlobalCacheBudget(OhosFontCacheConfig.maxFontGlobalCacheBudgetBytes)
    }
}

/**
 * Applies the Skia font strike-cache byte budget (`Graphics.fontCacheLimit`).
 * Negative [budgetBytes] restores [fontCacheLimitBeforePolicy] (never writes -1 into Skia).
 */
private fun applyFontGlobalCacheBudget(budgetBytes: Long) {
    captureFontCacheLimitBeforePolicy()
    if (budgetBytes < 0L) {
        val restore = fontCacheLimitBeforePolicy
        if (restore == null) {
            kLog.d("SkiaFontCache: restore requested but original limit unknown; skip")
            return
        }
        kLog.d("SkiaFontCache: restoring fontCacheLimit=$restore")
        runCatching { Graphics.fontCacheLimit = restore }
        return
    }
    kLog.d("SkiaFontCache: applying maxFontGlobalCacheBudgetBytes=$budgetBytes")
    runCatching { Graphics.fontCacheLimit = budgetBytes.toInt() }
}
