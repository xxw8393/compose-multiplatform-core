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

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosOffscreenGlobalCache
import androidx.compose.ui.graphics.releaseSkiaBackingIfHeld
import androidx.compose.ui.res.OhosDeferredNoCopySkiaImageRelease
import androidx.compose.ui.res.OhosImageCache
import androidx.compose.ui.res.OhosNoCopyImageBitmapPins
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.compose.ui.text.platform.TextPlatformLayoutCache
import kotlin.concurrent.Volatile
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
    init {
        // close() only enqueues OhosTextureReleaseProc; flush the queue on the GL owner.
        OhosNoCopyImageBitmapPins.onNoCopySkiaImageClosed = { controllerId ->
            scheduleDmaDrainAfterImageClose(controllerId)
        }
    }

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
     * `drainOhosSurfaceBufferReleases()` lives in skiko's **skia-only** source set
     * (`ohosMain/skia/.../ImageOhos.kt`). A `both` build registers the skia strategy, but the
     * runtime may be fusion-renderer, where that external symbol has no implementation: calling
     * it SIGSEGVs (SEGV_ACCERR). SIGSEGV is not a throwable, so outer `runCatching` cannot catch
     * it. Host hide / foreground low-memory / DMA release all reach here, so gate in one place.
     */
    /** True when the active runtime backend is skia (safe to call skiko skia-only externals). */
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
                    "resourceBytes before=${SkiaMemoryCompat.formatResourceBytes(beforeBytes)} after=${SkiaMemoryCompat.formatResourceBytes(afterBytes)}",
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
                    "resourceBytes before=${SkiaMemoryCompat.formatResourceBytes(beforeBytes)} after=${SkiaMemoryCompat.formatResourceBytes(afterBytes)}",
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

    private val pendingCloseDrainIds = mutableSetOf<String>()
    private val closeDrainLock = platformLockObject()
    @Volatile private var closeDrainScheduled = false

    /**
     * Coalesce pin-driven Image.close() into one GL-owner purge+drain wave, so a page that drops
     * several no-copy bitmaps does not hop the owner once per unpin.
     */
    private fun scheduleDmaDrainAfterImageClose(controllerId: String) {
        val id = controllerId.takeIf { it.isNotBlank() } ?: return
        val launchNow = synchronized(closeDrainLock) {
            pendingCloseDrainIds.add(id)
            if (closeDrainScheduled) {
                false
            } else {
                closeDrainScheduled = true
                true
            }
        }
        if (!launchNow) return
        reclaimScope.launch {
            while (true) {
                val ids = synchronized(closeDrainLock) {
                    if (pendingCloseDrainIds.isEmpty()) {
                        closeDrainScheduled = false
                        return@launch
                    }
                    pendingCloseDrainIds.toList().also { pendingCloseDrainIds.clear() }
                }
                for (controller in ids) {
                    drainDmaReleasesOnGlOwner(controller, reason = "image_close")
                }
            }
        }
    }

    /** Route/Nav soft path: L2 only, keep `@gen` so visible session bitmaps do not reload-flash. */
    private fun clearImageCacheKeepGeneration(controllerId: String) {
        OhosSkiaDirectContextRegistry.clearImageCacheKeepGeneration(controllerId)
    }

    /** Drop process-wide offscreen snapshots + GraphicsLayer pools after hide / route leave. */
    private fun drainOffscreenAndGraphicsLayerPools(reason: String) {
        kLog.i("MEMPROBE:", "layerPoolDrain reason=$reason") // MEMPROBE(remove)
        if (!trimOffscreenLayersOnReclaim) return
        runCatching {
                OhosOffscreenGlobalCache.clearSnapshotEntriesIfInstalled()
                LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
            }
            .onFailure {
                kLog.w("OhosComposeMemory:", "layerDrain failed reason=$reason: ${it.message}")
            }
        kLog.d("OhosComposeMemory:", "layerDrain reason=$reason")
    }

    /**
     * Hide cleanup: drop this controller's L2 images plus a native DMA drain when the surface is
     * going away. Deliberately does NOT bump `@gen`: on hide (status-bar pull-down, focus loss)
     * the DirectContext and its textures stay alive — logs show
     * `nativeSurfaceHasBeenDestroyed=false` throughout — so bumping invalidated every on-screen
     * bitmap and left the list blank until the async re-decode caught up. A real DirectContext
     * recreation still bumps via `recordDirectContextCreated`.
     */
    private fun trimImageCacheAndDrainDma(controllerId: String) {
        val controller = BasicArkUIViewController.getController(controllerId)
        val surfaceDestroyed = (controller as? ComposeArkUIViewContainer)?.nativeSurfaceHasBeenDestroyed == true
        val inactive = controller == null || !controller.isActive()
        if (surfaceDestroyed || inactive) {
            // Surface is genuinely gone or controller stayed hidden for >=HIDE_TRIM_DELAY_MS (including pooled slots):
            // bump @gen, force-unpin display bitmaps, and immediately drain pending DMA releases.
            OhosSkiaDirectContextRegistry.invalidateImageCacheSession(controllerId)
            OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)
            OhosDeferredNoCopySkiaImageRelease.drainPendingImmediately(controllerId)
        } else {
            // Transient hide / focus loss: drop L2 entries only, keeping textures valid for immediate resume.
            OhosImageCache.clearForController(controllerId)
        }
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
