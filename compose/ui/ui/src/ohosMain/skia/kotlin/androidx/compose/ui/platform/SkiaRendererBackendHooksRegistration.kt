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
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.text.platform.OhosNapiTextPlatformProvider
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
import androidx.compose.ui.text.platform.TextPlatformFontCache
import androidx.compose.ui.text.platform.TextPlatformLayoutCache
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosOffscreenGlobalCache
import androidx.compose.ui.res.OhosDeferredNoCopySkiaImageRelease
import androidx.compose.ui.res.OhosImageCache
import androidx.compose.ui.res.OhosSessionBoundImageReloadScheduler
import androidx.compose.ui.window.ComposeArkUIViewContainer
import org.jetbrains.skia.drainOhosSurfaceBufferReleases

@OptIn(InternalComposeUiApi::class, InternalComposeApi::class)
internal fun registerSkiaRendererBackendHooks() {
    SkiaNativeCompatProbe.installIfNeeded()
    SkiaNativeGpuImageBitmapDrawGate.installIfNeeded()
    SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases = {
        runCatching { drainOhosSurfaceBufferReleases() }
    }
    SelfRenderBackendHooks.prepareFrameSession = { controllerId, isEglReady ->
        SkiaNativeGpuImageBitmapDrawGate.onFrameSessionPrepared(controllerId)
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        session.markEglReady(isEglReady())
        session.currentGeneration()
    }
    SelfRenderBackendHooks.onDirectContextGenerationChanged = { controllerId, prevGeneration, newGeneration ->
        kLog.d(
            "ArkUIViewController($controllerId) DirectContext generation $prevGeneration -> $newGeneration, " +
                "invalidate for image reload"
        )
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        val controller = BasicArkUIViewController.getController(controllerId)
        // DirectContext is created inside ensureSurface() during onDraw — generation bumps after
        // pre-draw. Refresh synchronously once GL context exists; defer when inactive, disposed, or
        // while hidden multi-instance peers are still registered (multi-instance back → home).
        val canSyncRefresh =
            controller != null &&
                controller.isActive() &&
                session.isDirectContextValid &&
                !OhosSkiaDirectContextRegistry.shouldDeferCompositionRefreshForPeerTeardown(controllerId)
        if (canSyncRefresh) {
            SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh?.invoke(controllerId)
        } else {
            session.markPendingCompositionRefresh()
        }
    }
    SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh = prepareSkiaGenerationCompositionRefresh@{ controllerId ->
        val controller = BasicArkUIViewController.getController(controllerId)
        if (controller == null) {
            kLog.d("SkiaSession($controllerId) composition refresh skipped (controller gone)")
            return@prepareSkiaGenerationCompositionRefresh
        }
        if (!controller.isActive()) {
            OhosSkiaDirectContextRegistry.sessionFor(controllerId).markPendingCompositionRefresh()
            kLog.d("SkiaSession($controllerId) composition refresh deferred (inactive)")
            return@prepareSkiaGenerationCompositionRefresh
        }
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        if (session.markCompositionRefreshIfNeeded()) {
            kLog.d(
                "SkiaSession($controllerId) composition refresh gen=${session.currentGeneration()}"
            )
            clearTextAndImageCachesForCompositionRefresh(controllerId)
            OhosOffscreenGlobalCache.clearSnapshotEntriesIfInstalled()
            LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
            controller.refreshTextLayoutAfterSkiaSessionChange()
            controller.invalidate()
        } else {
            kLog.d(
                "SkiaSession($controllerId) composition refresh skipped gen=${session.currentGeneration()}"
            )
        }
    }
    SelfRenderBackendHooks.runPreDrawSkiaGenerationRefreshIfNeeded =
        runPreDrawSkiaGenerationRefreshIfNeeded@{ controllerId, prevGeneration, isActive ->
            if (!isActive) return@runPreDrawSkiaGenerationRefreshIfNeeded false
            if (OhosSkiaDirectContextRegistry.shouldDeferCompositionRefreshForPeerTeardown(controllerId)) {
                return@runPreDrawSkiaGenerationRefreshIfNeeded false
            }
            val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            if (!session.isDirectContextValid) {
                return@runPreDrawSkiaGenerationRefreshIfNeeded false
            }
            val generationDrift = prevGeneration != null && session.currentGeneration() != prevGeneration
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
    SelfRenderBackendHooks.ensureSkiaDirectContextBeforeRefresh = ensureSkiaDirectContextBeforeRefresh@{ controllerId ->
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        if (!session.hasPendingCompositionRefresh() || session.isDirectContextValid || !session.isEglReady) {
            return@ensureSkiaDirectContextBeforeRefresh
        }
        (BasicArkUIViewController.getController(controllerId) as? ComposeArkUIViewContainer)
            ?.ensureSkiaDirectContextForRefresh()
    }
    SelfRenderBackendHooks.releaseHideCleanup = { controllerId, releaseEgl ->
        OhosDeferredNoCopySkiaImageRelease.drainPendingImmediately(controllerId)
        // Second drain on deferred EGL teardown (onSurfaceHide already drained once).
        SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
        OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            .markEglReady(ready = false, bumpGeneration = false)
        val sharedDisplayTerminated = releaseEgl()
        // Per-instance hide cleanup only destroys this instance's surface/context; the shared EGL
        // display is kept while other XComponent renders remain. Resetting active peers in that case
        // disposes their DirectContext mid-frame and causes black frames / corruption on scroll.
        if (sharedDisplayTerminated) {
            OhosSkiaDirectContextRegistry.notifyActivePeersAfterSessionGpuTeardown(controllerId)
        } else {
            OhosSkiaDirectContextRegistry.notifyActivePeersAfterPeerHideCleanupLight(controllerId)
        }
    }
    SelfRenderBackendHooks.disposeControllerSession = { controllerId ->
        OhosSessionBoundImageReloadScheduler.removeController(controllerId)
        OhosDeferredNoCopySkiaImageRelease.drainPendingImmediately(controllerId)
        OhosSkiaDirectContextRegistry.removeSession(controllerId)
        OhosSkiaDirectContextRegistry.invalidateActiveControllersWithPendingCompositionRefresh(controllerId)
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
        if (ready != session.isEglReady) {
            // Bump generation when EGL drops so GPU-scoped bitmaps reload after surface show /
            // DirectContext rebuild (bumpGeneration=false left stale no-copy refs on screen-off).
            session.markEglReady(ready, bumpGeneration = !ready)
            kLog.d("ArkUIViewController($controllerId) syncSkiaSessionEglReady ready=$ready")
        }
    }
    SelfRenderBackendHooks.installOffscreenLayerCacheIfNeeded = { offscreenCacheEnabled, budgetBytes ->
        OhosOffscreenGlobalCache.installIfNeeded(offscreenCacheEnabled, budgetBytes)
    }
    SelfRenderBackendHooks.releaseOffscreenGlobalCacheIfInstalled = {
        OhosOffscreenGlobalCache.releaseIfInstalled()
    }
}

/** Text caches always clear; ArkTS locale refresh only when NAPI provider is live. */
private fun clearTextAndImageCachesForCompositionRefresh(controllerId: String) {
    TextPlatformLayoutCache.clear()
    TextPlatformFontCache.clearGlobalTypefaceCache()
    TextPlatformFontCache.clearFontLoadCaches()
    if (JsEnv.isOnNapiOwnerThread() && JsEnv.getLocaleProvider() != null) {
        OhosTextPlatformProviderRegistry.getTextPlatformProvider()?.invalidatePlatformCaches()
    } else {
        OhosNapiTextPlatformProvider.clear()
    }
    OhosImageCache.clearForController(controllerId)
}
