/*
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

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.currentTimeMillis
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosOffscreenGlobalCache
import androidx.compose.ui.graphics.releaseSkiaBackingIfHeld
import androidx.compose.ui.res.OhosImageCache
import androidx.compose.ui.res.OhosNoCopyImageBitmapPins
import androidx.compose.ui.text.platform.TextPlatformLayoutCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.jetbrains.skia.drainOhosSurfaceBufferReleases

/**
 * Framework-owned Compose memory reclamation for OHOS (images, text layout, Skia GPU).
 *
 * All reclaim is gated by [autoMemoryReclaimEnabled] (default **true**). Product-level sub-gates:
 * - [proactiveReclaimEnabled]: route leave, Nav transition invalidate, page hide trim
 * - [systemLowMemoryReclaimEnabled]: [ComposeMemoryReclaim] with [MemoryReclaimSource.System] (host
 *   onMemoryLevel / [LowMemoryMonitor.notifyLowMemoryFromHost]); Manual/Framework bypass this gate
 *
 * Fine-grained toggles ([trimOnHideEnabled], text/Skia/GC) apply only when
 * [proactiveReclaimActive].
 *
 * ## DMA drain on this repository
 *
 * The deferred OhosSurfaceBuffer / EGLImage drain runs on the DMA **GL-owner** thread via
 * [OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport]: the published parallel render dispatcher
 * while it is alive ([androidx.compose.ui.platform.SkiaParallelRenderDispatcher] publishes it on
 * render-scope creation and clears it before closing), Main on the serial path. On that owner the
 * drain first completes GPU use and drops unlocked borrowed textures so `OhosTextureReleaseProc`
 * can enqueue, then drains the queue while the creator EGL context is current.
 *
 * When no owner is available the drain degrades to:
 * 1. schedule an in-pipeline unlocked purge ([OhosSkiaDirectContextSession.scheduleGpuPurge]),
 *    which runs on the render-owner path and drops borrowed textures so `OhosTextureReleaseProc`
 *    can enqueue, and
 * 2. attempt the Main-thread [drainOhosSurfaceBufferReleases] / native drain immediately (a no-op
 *    when EGL is not current — skiko's `DrainOhosReleaseQueueOnCurrentGLThread` returns early
 *    without a current context — so it only helps when the caller happens to own EGL).
 *
 * The hop never blocks Main waiting on the GL owner (a `runBlocking` there parks a Worker inside
 * `aboutToDisappear` → AppFreeze).
 */
object OhosImageMemoryPolicy {
    /** Master gate: framework auto memory reclaim is enabled by default. */
    var autoMemoryReclaimEnabled: Boolean = true

    /**
     * Route / Nav / hide lifecycle reclaim (see [trimOnHideEnabled] to disable hide-only). The Nav
     * semantics observer follows this flag — no separate semantics switch.
     */
    var proactiveReclaimEnabled: Boolean = true

    /**
     * System [LowMemoryLevel] driven reclaim ([OhosLowMemoryDefaults], [OhosImageCache],
     * [OhosMemoryBudget], foreground L2 shrink).
     */
    var systemLowMemoryReclaimEnabled: Boolean = true

    /**
     * When [proactiveReclaimActive], trim after the hide debounce in the container's hide cleanup.
     */
    var trimOnHideEnabled: Boolean = true

    internal fun autoMemoryReclaimActive(): Boolean = autoMemoryReclaimEnabled

    internal fun proactiveReclaimActive(): Boolean =
        autoMemoryReclaimEnabled && proactiveReclaimEnabled

    internal fun systemLowMemoryReclaimActive(): Boolean =
        autoMemoryReclaimEnabled && systemLowMemoryReclaimEnabled

    /** Matches the container's hide cleanup debounce. */
    const val HIDE_TRIM_DELAY_MS: Long = 2_000L

    /**
     * Delay after in-app route key changes before [trimOnNavTransitionSettled]. Lets
     * `AnimatedContent` drop the outgoing screen first.
     */
    const val NAV_TRANSITION_TRIM_DELAY_MS: Long = 400L

    /**
     * Clears [TextPlatformLayoutCache] on proactive **route dispose** trim. Default on when
     * proactive is used. Hide uses [trimTextCachesOnHide] instead (default off).
     */
    var trimTextCachesOnRouteDispose: Boolean = true

    /**
     * Flushes this controller's Skia [org.jetbrains.skia.DirectContext] on proactive **route
     * dispose**. Does **not** purge process-wide font/resource caches (see
     * [purgeSkiaProcessCachesOnRouteDispose]). Hide uses [trimSkiaCachesOnHide] instead (default
     * off).
     */
    var trimSkiaCachesOnRouteDispose: Boolean = true

    /**
     * When true with [trimSkiaCachesOnRouteDispose], also runs a process-wide Skia font/resource
     * purge on route dispose. Default **false** — process-wide refill caused resume lifecycle
     * timeouts.
     */
    var purgeSkiaProcessCachesOnRouteDispose: Boolean = false

    /**
     * Clears text layout caches on Hide. Default **false**: Hide + text clear caused
     * LIFECYCLE_TIMEOUT on Ability foreground (sync reshape avalanche). Prefer L2/@gen only.
     */
    var trimTextCachesOnHide: Boolean = false

    /**
     * Skia DirectContext flush on Hide. Default **false** (same resume-cost reason as text). A
     * process-wide purge is never done on Hide.
     */
    var trimSkiaCachesOnHide: Boolean = false

    /**
     * Hide deep Graph reclaim: per-controller GPU unlocked purge **before** closeRender/abandon,
     * plus a DMA NativeBuffer drain **after** releaseEGL (no text trim, no process-wide font
     * purge).
     *
     * Default **true** — a peer-alive background instance keeps `2 renders` but should drop Graph
     * PrivateDirty; resume pays remount/warm. Independent of [trimSkiaCachesOnHide] (which also
     * runs FaceRec / TextSkiaReload and stays opt-in).
     */
    var trimGpuUnlockedOnHide: Boolean = true

    /** Best-effort native GC after a route trim (helps RSS drop for large Compose trees). */
    var requestGcAfterRouteTrim: Boolean = true

    /**
     * Best-effort native GC after the container is hidden.
     *
     * Default off: K/N `GC.collect()` waits for finalizers on the calling thread, and hide cleanup
     * runs on Konan_main. On a large tree that stalls the UI thread for hundreds of ms to seconds
     * (observed as THREAD_BLOCK_6S appfreeze when multi-instance pages were hidden). The hide trim
     * itself already drains L2 / offscreen / layer pools / DMA, so the extra collect buys little.
     */
    var requestGcAfterHideTrim: Boolean = false

    /**
     * L2 budget retain ratio on foreground [LowMemoryLevel.Moderate] (relative to baseline max).
     */
    var foregroundModerateL2ShrinkRatio: Float = 0.5f

    /** L2 budget retain ratio on foreground [LowMemoryLevel.Low]. */
    var foregroundLowL2ShrinkRatio: Float = 0.25f

    /** Drain delayed native DMA buffer releases on foreground Moderate/Low. */
    var drainDmaOnForegroundLowMemory: Boolean = true

    /**
     * When reclaiming on hide / nav / route dispose, also clear offscreen snapshot entries and
     * drain [LayerSnapshotCacheHolder] GraphicsLayer pools. Default **true**.
     */
    var trimOffscreenLayersOnReclaim: Boolean = true

    /**
     * Foreground Moderate/Low: LRU-shrink L2 + optional DMA drain. Inactive sessions are still
     * cleared by [OhosImageCache]'s own low-memory callback.
     */
    internal fun handleForegroundLowMemory(level: LowMemoryLevel, foreground: Boolean) {
        if (!shouldHonorCurrentReclaimDispatch()) return
        if (!foreground || !OhosImageCache.isEnabled) return
        val retainRatio =
            when (level) {
                LowMemoryLevel.Moderate -> foregroundModerateL2ShrinkRatio
                LowMemoryLevel.Low -> foregroundLowL2ShrinkRatio
                else -> return
            }
        composeMemoryReclaimLog {
            "foregroundL2Shrink level=${level.name} retainRatio=$retainRatio"
        }
        OhosImageCache.shrinkMaxSizeByRatio(retainRatio)
        if (drainDmaOnForegroundLowMemory) {
            drainOhosSurfaceBufferReleasesIfSkia()
        }
    }

    /**
     * Called after the hide debounce when the controller is still inactive.
     *
     * Default: L2 / `@gen` / DMA only. Text / Skia heavy trim is opt-in via [trimTextCachesOnHide]
     * / [trimSkiaCachesOnHide] and goes through [OhosTextSkiaReloadScheduler] so resume does not
     * block Ability foreground.
     */
    fun trimControllerOnHide(controllerId: String) {
        kLog.i(
            "MEMPROBE:",
            "trimControllerOnHide controllerId=$controllerId proactive=${proactiveReclaimActive()} " +
                "trimOnHide=$trimOnHideEnabled active=" +
                "${BasicArkUIViewController.getController(controllerId)?.isActive()} " +
                "text=$trimTextCachesOnHide skia=$trimSkiaCachesOnHide",
        ) // MEMPROBE(remove)
        if (!proactiveReclaimActive() || !trimOnHideEnabled) return
        if (BasicArkUIViewController.getController(controllerId)?.isActive() == true) return
        composeMemoryReclaimLog {
            "trimControllerOnHide controllerId=$controllerId delayMs=$HIDE_TRIM_DELAY_MS " +
                "text=$trimTextCachesOnHide skia=$trimSkiaCachesOnHide " +
                OhosImageCache.diagnosticSummary() +
                " " +
                OhosNoCopyImageBitmapPins.diagnosticSummary()
        }
        if (OHOS_GPU_PROBE_API_ENABLED) {
            OhosSkiaMemoryTrim.logSnapshot(controllerId)
        }
        trimImageCacheAndDrainDma(controllerId)
        drainOffscreenAndGraphicsLayerPools(reason = "hide")
        OhosSkiaDirectContextRegistry.clearImageCacheForInactiveSessions()
        if (trimTextCachesOnHide) {
            trimTextAndLayoutCaches("hide", controllerId)
        }
        if (trimSkiaCachesOnHide) {
            // Never a process-wide GPU purge on Hide — refill cost regresses foreground lifecycle.
            // Still release font strikes so a large font RSS can drop.
            OhosSkiaMemoryTrim.trimGpuAndGlobalCaches(
                controllerId = controllerId,
                purgeProcessWideCaches = false,
            )
            OhosSkiaMemoryTrim.releaseFontFacesForRss(reason = "hide_skia")
            OhosTextSkiaReloadScheduler.markAfterCacheReclaim("hide_skia", controllerId)
        }
        if (requestGcAfterHideTrim) {
            requestNativeGc("hide")
        }
    }

    /**
     * Phase of [deepGpuReclaimOnHide] relative to the container's hide cleanup closeRender /
     * releaseEGL ordering.
     */
    enum class HideGpuReclaimPhase {
        /** DirectContext may still exist — schedule/owner unlocked purge. */
        BeforeCloseRender,
        /** EGL surface may be gone — Main/owner DMA drain for Ion/Graph PrivateDirty. */
        AfterReleaseEgl,
    }

    /**
     * Inactive-instance deep Graph reclaim (second Ability background). See
     * [trimGpuUnlockedOnHide]. Does **not** clear text caches or process-wide Skia font caches.
     */
    fun deepGpuReclaimOnHide(controllerId: String, phase: HideGpuReclaimPhase) {
        if (!trimGpuUnlockedOnHide) return
        if (controllerId.isBlank()) return
        if (BasicArkUIViewController.getController(controllerId)?.isActive() == true) return
        when (phase) {
            HideGpuReclaimPhase.BeforeCloseRender -> {
                composeMemoryReclaimLog {
                    "deepGpuReclaimOnHide beforeCloseRender controllerId=$controllerId " +
                        OhosNoCopyImageBitmapPins.diagnosticSummary()
                }
                if (OHOS_GPU_PROBE_API_ENABLED) {
                    OhosSkiaMemoryTrim.logSnapshot(controllerId)
                }
                // Synchronous, schedule-only: never runBlocking. aboutToDisappear → destroyOwned
                // runs the hide cleanup on Main; waiting on the GL owner parks a Worker →
                // AppFreeze (pthread_cond_timedwait under ArkUIViewController_aboutToDisappear).
                // The GL purge is deferred too: on the serial path the DirectContext is published,
                // so a purgeUnlocked() issued once the XComponent surface is hidden (i.e. from
                // AfterReleaseEgl) would submit GL from Main → input stall / AppFreeze (see
                // purgeUnlockedDeferred KDoc). Here the surface is still alive, so the inline
                // drain below may submit synchronously.
                OhosSkiaMemoryTrim.purgeUnlockedDeferred(controllerId)
                // Inline first: this runs on the ArkUI Main thread, which is the GL owner on the
                // serial path, and the XComponent surface is still alive (closeRender comes next).
                // The dispatch hop below is only for the parallel owner — on Main it re-queues and
                // lands after releaseEGL, where ensureReadyForDrain fails (26/26 on device).
                if (!drainDmaReleasesOnGlOwnerInline(controllerId, "hide_deep_gpu_preclose")) {
                    reclaimScope.launch {
                        drainDmaReleasesOnGlOwner(controllerId, reason = "hide_deep_gpu_preclose")
                    }
                }
            }
            HideGpuReclaimPhase.AfterReleaseEgl -> {
                composeMemoryReclaimLog {
                    "deepGpuReclaimOnHide afterReleaseEgl controllerId=$controllerId"
                }
                // Fire-and-forget: the Main drain still frees NativeBuffers even when EGL is gone.
                reclaimScope.launch {
                    drainDmaReleasesOnGlOwner(controllerId, reason = "hide_deep_gpu")
                    if (OHOS_GPU_PROBE_API_ENABLED) {
                        OhosSkiaMemoryTrim.logSnapshot(controllerId)
                    }
                }
            }
        }
    }

    /** Immediate trim when a route scope leaves composition. */
    fun trimOnRouteDisposed(controllerId: String, routeKey: String? = null) {
        kLog.i("MEMPROBE:", "trimOnRouteDisposed controllerId=$controllerId routeKey=$routeKey") // MEMPROBE(remove)
        if (!proactiveReclaimActive()) return
        composeMemoryReclaimLog {
            "trimOnRouteDisposed controllerId=$controllerId routeKey=${routeKey ?: "unknown"} " +
                "action=l2_keep_gen+dma_drain+layers"
        }
        // Soft image reclaim: drop L2 only. Bumping @gen while home stays composed causes icon
        // flash.
        clearImageCacheKeepGeneration(controllerId)
        drainDmaSurfaceBufferReleases(reason = "route_dispose", controllerId = controllerId)
        drainOffscreenAndGraphicsLayerPools(reason = "route_dispose")
        runRouteTrimHeavy(controllerId, gcReason = "route")
    }

    /**
     * Trim after the nav transition animation window; the outgoing route should already be
     * disposed.
     */
    fun trimOnNavTransitionSettled(controllerId: String, fromRoute: String, toRoute: String) {
        kLog.i("MEMPROBE:", "trimOnNavTransitionSettled controllerId=$controllerId from=$fromRoute to=$toRoute") // MEMPROBE(remove)
        if (!proactiveReclaimActive()) return
        composeMemoryReclaimLog {
            "trimOnNavTransitionSettled controllerId=$controllerId from=$fromRoute to=$toRoute " +
                "delayMs=$NAV_TRANSITION_TRIM_DELAY_MS action=l2_keep_gen+dma_drain+layers"
        }
        clearImageCacheKeepGeneration(controllerId)
        drainDmaSurfaceBufferReleases(reason = "nav_settle", controllerId = controllerId)
        drainOffscreenAndGraphicsLayerPools(reason = "nav_settle")
    }

    /**
     * Soft clear after a density / fontScale / fontWeight / locale configuration change.
     *
     * Correctness-first: drop the stale [TextPlatformLayoutCache] then schedule a Normal
     * [OhosTextSkiaReloadScheduler] reshape. Does **not** bump the image `@gen`, does **not** run a
     * Critical TextSkiaReload, and is **not** gated on [proactiveReclaimActive] (stale paragraph
     * metrics would be wrong after a fontScale/density change).
     *
     * Theme-only updates should not call this. Rotation uses a separate lightweight path.
     */
    fun softClearOnConfigurationChanged(
        controllerId: String,
        densityOrFontChanged: Boolean,
        localeChanged: Boolean = false,
    ) {
        if (!densityOrFontChanged && !localeChanged) return
        composeMemoryReclaimLog {
            "softClearOnConfigurationChanged controllerId=$controllerId " +
                "densityOrFont=$densityOrFontChanged locale=$localeChanged action=text_layout_clear"
        }
        TextPlatformLayoutCache.clear()
        OhosTextSkiaReloadScheduler.markAfterCacheReclaim(
            reason = "config",
            controllerId = controllerId,
            severity = OhosTextSkiaReloadScheduler.Severity.Normal,
        )
    }

    private fun runRouteTrimHeavy(controllerId: String, gcReason: String) {
        kLog.i(
            "MEMPROBE:",
            "runRouteTrimHeavy controllerId=$controllerId reason=$gcReason " +
                "text=$trimTextCachesOnRouteDispose skia=$trimSkiaCachesOnRouteDispose " +
                "purgeProcess=$purgeSkiaProcessCachesOnRouteDispose",
        ) // MEMPROBE(remove)
        if (trimTextCachesOnRouteDispose) {
            trimTextAndLayoutCaches(gcReason, controllerId)
        }
        if (trimSkiaCachesOnRouteDispose) {
            OhosSkiaMemoryTrim.trimGpuAndGlobalCaches(
                controllerId = controllerId,
                purgeProcessWideCaches = purgeSkiaProcessCachesOnRouteDispose,
            )
        }
        if (requestGcAfterRouteTrim) {
            requestNativeGc(gcReason)
        }
    }

    /**
     * Best-effort DMA EGLImage / NativeBuffer release-queue drain.
     *
     * The immediate call may no-op without EGL current, so an in-pipeline GPU purge is also
     * scheduled: the next render-owner flush drops unlocked borrowed textures, which is what lets
     * `OhosTextureReleaseProc` enqueue. See the class KDoc for why the drain does not hop to a
     * dedicated GL-owner thread on this repository.
     */
    /**
     * `drainOhosSurfaceBufferReleases()` 属 skiko 的 **skia 专用**源集（`ohosMain/skia/.../ImageOhos.kt`）。
     * `both` 构建会注册 skia 策略、但运行时可能是 fusion-renderer，此时该外部符号没有有效实现：调用即 `SIGSEGV(SEGV_ACCERR)`；SIGSEGV
     * 不是异常，外层 `runCatching` 抓不住，进程直接死。 宿主 hide / 前台低内存 / DMA 释放都会走到这里，故统一在此收口（真机 17:44 崩溃即此路径）。
     */
    /** 当前运行时后端是否 skia（决定能否安全调用 skiko 的 skia 专用外部符号，见下）。 */
    private val skikoCallsAllowed: Boolean
        get() = resolveActiveRendererBackendId() == SKIA_BACKEND_ID

    private fun drainOhosSurfaceBufferReleasesIfSkia() {
        if (!skikoCallsAllowed) return
        runCatching { drainOhosSurfaceBufferReleases() }
    }

    private fun drainDmaSurfaceBufferReleases(reason: String, controllerId: String) {
        drainOhosSurfaceBufferReleasesIfSkia()
        SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.let { drain ->
            runCatching { drain() }
        }
        OhosSkiaDirectContextRegistry.peekSession(controllerId)?.scheduleGpuPurge()
        kLog.d("OhosComposeMemory:", "dmaDrain requested reason=$reason controllerId=$controllerId")
        reclaimScope.launch { drainDmaReleasesOnGlOwner(controllerId, reason) }
    }

    /**
     * Drain deferred OhosSurfaceBuffer / EGLImage releases on the DMA GL-owner thread.
     *
     * An [Image.close] alone does **not** trigger `OhosTextureReleaseProc` while the
     * `BorrowTextureFrom` wrapper is still in the [org.jetbrains.skia.DirectContext] resource cache,
     * so the owner first runs `submit(syncCpu = true)` + an unlocked purge, and only then drains the
     * queue — the inline destroy needs the creator EGL context to be current
     * (`DrainOhosReleaseQueueOnCurrentGLThread` returns early without one).
     *
     * The hop goes through [OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport]: the parallel
     * render dispatcher while it is alive, Main for the serial path. Never blocks Main on the owner.
     */
    suspend fun drainDmaReleasesOnGlOwner(controllerId: String, reason: String = "explicit") {
        if (controllerId.isBlank()) {
            drainOhosSurfaceBufferReleasesIfSkia()
            return
        }
        OhosSkiaDirectContextRegistry.peekSession(controllerId)?.scheduleGpuPurge()
        val drained = OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport(controllerId) { dc ->
            val beforeBytes = SkiaMemoryCompat.resourceBytesOrNull(dc)
            runCatching { dc.submit(syncCpu = true) }
            runCatching { SkiaMemoryCompat.purgeUnlockedOrSqueeze(dc) }
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            val afterBytes = SkiaMemoryCompat.resourceBytesOrNull(dc)
            kLog.d(
                "OhosComposeMemory:",
                "dmaDrainOnGlOwner purge+drain reason=$reason controllerId=$controllerId " +
                    "resourceBytes before=$beforeBytes after=$afterBytes",
            )
            true
        }
        // No GL owner available (serial, or the parallel owner was already released): the
        // in-pipeline purge scheduled above still drains on the next flush. This Main drain only
        // frees anything when EGL happens to be current on the caller.
        if (drained != true) {
            drainOhosSurfaceBufferReleasesIfSkia()
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
        }
        kLog.d(
            "OhosComposeMemory:",
            "dmaDrainOnGlOwner reason=$reason controllerId=$controllerId ok=${drained == true}",
        )
    }

    /**
     * Inline (same-thread) DMA drain used by [HideGpuReclaimPhase.BeforeCloseRender].
     *
     * Runs while the XComponent surface is still alive, so `submit(syncCpu = true)` is legal and
     * the `BorrowTextureFrom` wrappers leave the resource cache in this same pass — that is what
     * lets `OhosTextureReleaseProc` enqueue and the release drain actually free Ion/Graph
     * NativeBuffers.
     *
     * Returns false when Main is **not** the GL owner (live/released parallel dispatcher) or no
     * EGL/DirectContext is reachable; the caller then falls back to the async hop.
     */
    private fun drainDmaReleasesOnGlOwnerInline(controllerId: String, reason: String): Boolean {
        if (controllerId.isBlank()) return false
        val startMs = currentTimeMillis()
        OhosSkiaDirectContextRegistry.peekSession(controllerId)?.scheduleGpuPurge()
        val drained = OhosSkiaDirectContextRegistry.withGlOwnerForDmaImportInline(controllerId) { dc ->
            // Already flushes + submits(syncCpu) before purging: that is what makes the
            // BorrowTextureFrom wrappers leave the cache so OhosTextureReleaseProc enqueues.
            val released = SkiaMemoryCompat.purgeUnlockedOrSqueeze(dc)
            val drainHook = SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases
            if (drainHook != null) {
                runCatching { drainHook() }
            } else {
                drainOhosSurfaceBufferReleasesIfSkia()
            }
            kLog.d(
                "OhosComposeMemory:",
                "dmaDrainOnGlOwner purge+drain inline=true reason=$reason " +
                    "controllerId=$controllerId releasedBytes=$released",
            )
            true
        }
        kLog.d(
            "OhosComposeMemory:",
            "dmaDrainOnGlOwner inline=true reason=$reason controllerId=$controllerId " +
                "ok=${drained == true} costMs=${currentTimeMillis() - startMs}",
        )
        return drained == true
    }

    /**
     * Close no-copy DMA bitmaps **on the GL-owner thread**, then purge and drain.
     *
     * The bitmaps are closed inside the owner hop because the inline
     * `OH_NativeWindow_DestroyNativeWindowBuffer` / `eglDestroyImageKHR` path requires the creator
     * EGL context to be current; `releaseSkiaBackingIfHeld` on another thread only enqueues. Use
     * after an **open** imperative decode batch when Graphic PSS must drop.
     *
     * When no owner is available the close falls back to the calling thread plus a best-effort drain.
     */
    suspend fun releaseAndDrainDmaBitmapsOnGlOwner(
        controllerId: String,
        bitmaps: List<androidx.compose.ui.graphics.ImageBitmap>,
        reason: String = "explicit",
    ) {
        if (controllerId.isBlank()) {
            bitmaps.forEach { it.releaseSkiaBackingIfHeld() }
            drainOhosSurfaceBufferReleasesIfSkia()
            return
        }
        OhosSkiaDirectContextRegistry.peekSession(controllerId)?.scheduleGpuPurge()
        var closed = 0
        var refCountSum = 0
        val ok = OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport(controllerId) { dc ->
            val beforeBytes = SkiaMemoryCompat.resourceBytesOrNull(dc)
            bitmaps.forEach { bmp ->
                val img = bmp.asSkiaImageOrNull()
                if (img != null) {
                    closed++
                    // `.toInt()` keeps this robust across skiko forks where the refcount width differs.
                    refCountSum += runCatching { img.refCount.toInt() }.getOrDefault(0)
                }
                bmp.releaseSkiaBackingIfHeld()
            }
            runCatching { dc.submit(syncCpu = true) }
            // Squeeze the cache budget so unlocked BorrowTextureFrom entries leave the cache and
            // reach OhosTextureReleaseProc, then drain twice (the first purge only enqueues).
            val prevLimit = runCatching { dc.resourceCacheLimit }.getOrNull()
            if (prevLimit != null) {
                runCatching { dc.resourceCacheLimit = 0 }
            }
            runCatching { SkiaMemoryCompat.performDeferredCleanupOrPurge(dc, msNotUsed = 0L) }
            runCatching { SkiaMemoryCompat.purgeUnlockedOrSqueeze(dc) }
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            runCatching { SkiaMemoryCompat.purgeUnlockedOrSqueeze(dc) }
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            if (prevLimit != null) {
                runCatching { dc.resourceCacheLimit = prevLimit }
            }
            val afterBytes = SkiaMemoryCompat.resourceBytesOrNull(dc)
            kLog.d(
                "OhosComposeMemory:",
                "releaseAndDrainDmaOnGlOwner purge+drain reason=$reason controllerId=$controllerId " +
                    "resourceBytes before=$beforeBytes after=$afterBytes",
            )
            true
        }
        if (ok != true) {
            bitmaps.forEach { bmp ->
                val img = bmp.asSkiaImageOrNull()
                if (img != null) {
                    closed++
                    refCountSum += runCatching { img.refCount.toInt() }.getOrDefault(0)
                }
                bmp.releaseSkiaBackingIfHeld()
            }
            drainOhosSurfaceBufferReleasesIfSkia()
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
        }
        kLog.d(
            "OhosComposeMemory:",
            "releaseAndDrainDmaOnGlOwner reason=$reason controllerId=$controllerId " +
                "n=${bitmaps.size} closedImages=$closed refCountSum=$refCountSum " +
                "ok=${ok == true}",
        )
    }

    private val reclaimScope =
        CoroutineScope(SupervisorJob() + MainDispatcherFactory.getDispatcher())

    /** Route/Nav soft path: L2 only, keep `@gen` so visible session bitmaps do not reload-flash. */
    private fun clearImageCacheKeepGeneration(controllerId: String) {
        OhosSkiaDirectContextRegistry.clearImageCacheKeepGeneration(controllerId)
    }

    /** Drop process-wide offscreen snapshots + GraphicsLayer pools after hide / route leave. */
    private fun drainOffscreenAndGraphicsLayerPools(reason: String) {
        kLog.i("MEMPROBE:", "layerPoolDrain reason=$reason") // MEMPROBE(remove)
        if (!trimOffscreenLayersOnReclaim) return
        // TEMP-BISECT(remove): 段④
        if (OhosReclaimBisectFlags.isOff("layerDrain", "imagePolicy")) return
        runCatching {
                OhosOffscreenGlobalCache.clearSnapshotEntriesIfInstalled()
                LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
            }
            .onFailure {
                kLog.w("OhosComposeMemory:", "layerDrain failed reason=$reason: ${it.message}")
            }
        kLog.d("OhosComposeMemory:", "layerDrain reason=$reason")
    }

    /** Hide / GPU-stale path: L2 clear + `@gen` bump (session-bound bitmaps must reload). */
    private fun invalidateImageCacheSession(controllerId: String) {
        OhosSkiaDirectContextRegistry.invalidateImageCacheSession(controllerId)
    }

    /** Hide cleanup: L2/@gen invalidate plus a native DMA drain when the surface is going away. */
    private fun trimImageCacheAndDrainDma(controllerId: String) {
        invalidateImageCacheSession(controllerId)
        drainOhosSurfaceBufferReleasesIfSkia()
    }

    private fun trimTextAndLayoutCaches(reason: String, controllerId: String? = null) {
        kLog.i("MEMPROBE:", "trimTextAndLayoutCaches reason=$reason controllerId=$controllerId") // MEMPROBE(remove)
        composeMemoryReclaimLog { "trimTextAndLayoutCaches reason=$reason" }
        TextPlatformLayoutCache.clear()
        OhosTextSkiaReloadScheduler.markAfterCacheReclaim("text:$reason", controllerId)
    }

    private fun requestNativeGc(reason: String) {
        OhosGcCoordinator.requestCollect(reason)
    }

    fun runPostCloseCpuRelease() {
        if (!proactiveReclaimActive() || !trimOnHideEnabled) return
        drainOhosSurfaceBufferReleasesIfSkia()
        OhosGcCoordinator.requestCollect("runPostCloseCpuRelease")
    }
}
