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
import androidx.compose.ui.text.InternalTextApi
import androidx.compose.ui.text.platform.TextPlatformLayoutCache
import androidx.compose.ui.text.platform.clearOhosSkiaTypefaceCache
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.jetbrains.skia.drainOhosSurfaceBufferReleases

internal class PurgeableStartupPolicy {
    private val lock = platformLockObject()
    private var initialized = false

    @Volatile
    var enabled: Boolean = true
        set(value) {
            synchronized(lock) {
                if (!initialized) field = value
            }
        }

    fun configureOnce(configure: (Boolean) -> Unit) {
        synchronized(lock) {
            if (initialized) return
            configure(enabled)
            initialized = true
        }
    }
}

/**
 * Framework-owned Compose memory reclamation for OHOS (images, text layout, Skia GPU).
 *
 * Framework reclaim is gated by [autoMemoryReclaimEnabled] (default **true**). Product-level sub-gates:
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

    internal val purgeablePolicy = PurgeableStartupPolicy()

    /**
     * Allow Fusion to decode eligible images with system-reclaimable pixels. Defaults to true.
     * Set before the first Compose controller is created. The first Fusion activation fixes the
     * value for the process. Later writes are ignored. Independent of [autoMemoryReclaimEnabled].
     */
    var purgeableEnabled: Boolean by purgeablePolicy::enabled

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
     * Trailing delay before K/N GC after [trimOnRouteDisposed] heavy work. Same rationale as
     * [requestGcAfterMediatorDisposed]: collecting while the leaving route's composition is still
     * reachable leaves CustomAllocator/SafeAlloc sticky. Covers `AnimatedContent` exit + the
     * optional second heavy call from [OhosRouteMemorySemanticsBridge] after
     * [NAV_TRANSITION_TRIM_DELAY_MS].
     */
    const val ROUTE_SETTLED_GC_DELAY_MS: Long = 500L

    /**
     * Coalesce duplicate [trimOnRouteDisposed] heavy work when both
     * [OhosRouteMemoryScope.onDispose] and the nav-signature bridge fire for the same Back
     * (~[NAV_TRANSITION_TRIM_DELAY_MS] apart). Soft L2/DMA still runs; text/Skia purge + Critical
     * font reload is skipped on the second hit.
     */
    private const val ROUTE_HEAVY_DEBOUNCE_MS: Long = 450L
    /**
     * When **true**, Nav Back / [OhosRouteMemoryScope] run text + Skia DC heavy trim
     * ([trimOnRouteDisposed]). When **false** (default), route leave stays **soft**: L2 keep_gen +
     * disposed-entry evict + DMA drain + offscreen/layers — no text reshape, no Skia DC flush, no
     * route GC. Prefer soft for feed / comment / player leave to avoid return-path jank.
     *
     * [trimTextCachesOnRouteDispose] / [trimSkiaCachesOnRouteDispose] / [requestGcAfterRouteTrim]
     * only apply when heavy leave is selected (this flag or an explicit `heavyTrim=true` override).
     */
    var heavyTrimOnRouteLeaveEnabled: Boolean = false

    /**
     * Clears [TextPlatformLayoutCache] on proactive **route dispose** heavy trim. Default on when
     * proactive is used. Hide uses [reclaimTextSkiaOnHide] instead (default off).
     */
    var trimTextCachesOnRouteDispose: Boolean = true

    /**
     * Flushes this controller's Skia [org.jetbrains.skia.DirectContext] on proactive **route
     * dispose** heavy trim. Does **not** purge process-wide font/resource caches (see
     * [reclaimProcessFontOnRouteDispose]). Hide uses [reclaimTextSkiaOnHide] instead (default off).
     */
    var trimSkiaCachesOnRouteDispose: Boolean = true

    /**
     * Route dispose: also purge **process-wide** Skia font strikes / FaceRec / resource cache and
     * schedule a Critical [OhosTextSkiaReloadScheduler] rebuild. Default **false** — refill cost
     * can stress Ability foreground.
     */
    var reclaimProcessFontOnRouteDispose: Boolean = false

    /**
     * Hide: **paired** text layout clear + Skia strike/FaceRec release + Critical
     * [OhosTextSkiaReloadScheduler] reshape on resume. Default **false** (LIFECYCLE_TIMEOUT risk if
     * rebuild is sync/stormy). Prefer L2/@gen + [trimGpuUnlockedOnHide] unless measuring font RSS.
     */
    var reclaimTextSkiaOnHide: Boolean = false

    /**
     * Hide deep Graph reclaim: per-controller GPU unlocked purge **before** closeRender/abandon,
     * plus a DMA NativeBuffer drain **after** releaseEGL (no text trim, no process-wide font
     * purge).
     *
     * Default **true** — a peer-alive background instance keeps `2 renders` but should drop Graph
     * PrivateDirty; resume pays remount/warm. Independent of [reclaimTextSkiaOnHide] (opt-in
     * FaceRec / TextSkiaReload).
     */
    var trimGpuUnlockedOnHide: Boolean = true

    /**
     * Best-effort native GC after a route trim (helps RSS drop for large Compose trees).
     *
     * Collect is **trailing-deferred** via [ROUTE_SETTLED_GC_DELAY_MS] — not immediate inside
     * [runRouteTrimHeavy] — so leaving LayoutNode/String graphs can become unreachable first.
     */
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
     * Default: L2 / `@gen` / DMA only. Text+Skia FaceRec trim is opt-in via [reclaimTextSkiaOnHide]
     * and goes through Critical [OhosTextSkiaReloadScheduler] so resume does not block Ability
     * foreground.
     */
    /**
     * @param allowTextSkia when false, skip process-wide FaceRec / text layout clear even if
     *   [reclaimTextSkiaOnHide] is on (used while peers are active so a back-stack hide does not
     *   wipe fonts for the visible instance or force a full rebuild on return).
     *
     * Even when the caller passes true (HEAVY closeRender on destroy / `surfaceCallbacksClosed`),
     * process-wide text Skia reclaim is suppressed while **any other controller is still active**.
     * Multi-Instance Stress clear-to-0 was measured at ~+17MB Heap Alloc/round with Free%≈2%: each
     * nested destroy ran `hide_text_skia` + Critical TextSkiaReload against the live parent,
     * refilling jemalloc instead of reclaiming the child.
     */
    fun trimControllerOnHide(controllerId: String, allowTextSkia: Boolean = true) {
        if (!proactiveReclaimActive() || !trimOnHideEnabled) return
        if (BasicArkUIViewController.getController(controllerId)?.isActive() == true) return
        val activePeers = BasicArkUIViewController.getActiveControllerCount()
        // Destroyed self is already inactive; any remaining active peer ⇒ keep process fonts.
        val peerSafeTextSkia = activePeers == 0
        val textSkia = allowTextSkia && reclaimTextSkiaOnHide && peerSafeTextSkia
        // Mirror textSkia for @gen: bumping image gen while a sibling is on screen forces
        // re-decode into jemalloc on the next frame of the live peer.
        val invalidateSession = allowTextSkia && peerSafeTextSkia
        composeMemoryReclaimLog {
            "trimControllerOnHide controllerId=$controllerId delayMs=$HIDE_TRIM_DELAY_MS " +
                "textSkia=$textSkia allow=$allowTextSkia activePeers=$activePeers " +
                "invalidateSession=$invalidateSession"
        }
        // Peer-DEFER hide passes allowTextSkia=false: keep @gen even if XComponent already
        // flipped nativeSurfaceHasBeenDestroyed (home under MultiInstance). Invalidating there
        // forces home image re-decode into jemalloc on return while DirectContext was kept.
        trimImageCacheAndDrainDma(controllerId, invalidateSession = invalidateSession)
        drainOffscreenAndGraphicsLayerPools(reason = "hide")
        OhosSkiaDirectContextRegistry.clearImageCacheForInactiveSessions()
        if (textSkia) {
            // Paired reclaim: paragraph cache + strike/FaceRec, then one Critical reload mark.
            // Never a process-wide GPU purge on Hide — refill cost regresses foreground lifecycle.
            TextPlatformLayoutCache.clear()
            OhosSkiaMemoryTrim.trimGpuAndGlobalCaches(
                controllerId = controllerId,
                purgeProcessWideCaches = false,
            )
            OhosSkiaMemoryTrim.releaseFontFacesForRss(reason = "hide_text_skia")
            OhosTextSkiaReloadScheduler.markAfterCacheReclaim(
                reason = "hide_text_skia",
                controllerId = controllerId,
                severity = OhosTextSkiaReloadScheduler.Severity.Critical,
            )
        }
        if (requestGcAfterHideTrim) {
            requestNativeGc("hide")
        }
    }

    /**
     * Route leave entry used by [OhosRouteMemoryScope] and the nav-signature bridge.
     *
     * [heavyTrim] `null` follows [heavyTrimOnRouteLeaveEnabled]; `true` → [trimOnRouteDisposed];
     * `false` → [trimOnRouteLeaveSoft].
     */
    fun trimOnRouteLeave(
        controllerId: String,
        routeKey: String? = null,
        heavyTrim: Boolean? = null,
    ) {
        if (!proactiveReclaimActive()) return
        val heavy = heavyTrim ?: heavyTrimOnRouteLeaveEnabled
        if (heavy) {
            trimOnRouteDisposed(controllerId, routeKey)
        } else {
            trimOnRouteLeaveSoft(controllerId, routeKey)
        }
    }

    /**
     * FPS-safe route leave: L2 keep_gen + disposed L2 evict + DMA drain + offscreen/layers. Does
     * **not** clear text layout, flush Skia DC, or request GC.
     */
    fun trimOnRouteLeaveSoft(controllerId: String, routeKey: String? = null) {
        if (!proactiveReclaimActive()) return
        runRouteLeaveSoftImageAndLayers(
            controllerId = controllerId,
            routeKey = routeKey,
            reason = "route_leave_soft",
        )
    }

    /**
     * Heavy trim when a route scope leaves composition (or nav-signature Back after settle with
     * [heavyTrimOnRouteLeaveEnabled]).
     *
     * Soft image/DMA always runs. Text/Skia heavy work is debounced ([ROUTE_HEAVY_DEBOUNCE_MS]) so
     * `OhosRouteMemoryScope` + bridge do not double-purge. K/N GC is trailing-deferred
     * ([ROUTE_SETTLED_GC_DELAY_MS]), not immediate.
     */
    fun trimOnRouteDisposed(controllerId: String, routeKey: String? = null) {
        if (!proactiveReclaimActive()) return
        composeMemoryReclaimLog {
            "trimOnRouteDisposed controllerId=$controllerId routeKey=${routeKey ?: "unknown"} " +
                "action=l2_keep_gen+dma_drain+layers+text_skia"
        }
        runRouteLeaveSoftImageAndLayers(
            controllerId = controllerId,
            routeKey = routeKey,
            reason = "route_dispose",
        )
        runRouteTrimHeavy(controllerId, gcReason = "route")
    }

    private fun runRouteLeaveSoftImageAndLayers(
        controllerId: String,
        routeKey: String?,
        reason: String,
    ) {
        composeMemoryReclaimLog {
            "$reason controllerId=$controllerId routeKey=${routeKey ?: "unknown"} " +
                "action=l2_keep_gen+disposed_evict+dma_drain+layers"
        }
        // Soft image reclaim: drop L2 only. Bumping @gen while home stays composed causes icon
        // flash.
        clearImageCacheKeepGeneration(controllerId)
        // Painter dispose stamps markDisposed; without this those entries wait recentWindowMs and
        // keep GLES tex pinned across Back. Evict disposed-only (active hits untouched).
        val disposedEvicted = OhosImageCache.evictAllDisposedEntries()
        if (disposedEvicted > 0) {
            composeMemoryReclaimLog {
                "$reason evictAllDisposed removed=$disposedEvicted controllerId=$controllerId"
            }
        }
        drainDmaSurfaceBufferReleases(reason = reason, controllerId = controllerId)
        drainOffscreenAndGraphicsLayerPools(reason = reason)
    }

    /**
     * ArkUI page / MultiInstance controller teardown ([aboutToDisappear]).
     *
     * In-Compose nav already hits [trimOnRouteDisposed] via route signatures; whole-page destroy
     * (e.g. `router.back` from MultiInstance) does not. MI-only nativehook (2026-11-09): window net
     * is Text/Paragraph + Konan (SafeAlloc←strings/LayoutNode) + SkData — not Graph.
     *
     * Call **before** `disposeMediator` so per-controller Skia trim still sees a live session.
     * - Image path is **hard** (`@gen`
     *   bump + [OhosNoCopyImageBitmapPins.forceReleaseBackingsForController]): keep_gen left
     *   SkData/no-copy pins alive across destroy.
     * - **Never** process-wide font purge (home stays alive; demo often forces
     *   [reclaimProcessFontOnRouteDispose]=true).
     * - Process-wide [TextPlatformLayoutCache.clear] only when
     *   [BasicArkUIViewController.getControllerCount] is 1 (this controller alone still registered)
     *   — otherwise home/siblings would reshape every MultiInstance peer dispose and refill
     *   jemalloc.
     */
    fun trimOnControllerDisposed(controllerId: String) {
        if (!proactiveReclaimActive()) return
        if (controllerId.isBlank()) return
        val peerControllers = BasicArkUIViewController.getControllerCount()
        // Hard image reclaim: destroy will not remount this session; unpin before mediator drop.
        OhosSkiaDirectContextRegistry.invalidateImageCacheSession(controllerId)
        val forceClosed = OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)
        OhosDeferredNoCopySkiaImageRelease.drainPendingImmediately(controllerId)
        drainDmaSurfaceBufferReleases(reason = "controller_dispose", controllerId = controllerId)
        drainOffscreenAndGraphicsLayerPools(reason = "controller_dispose")
        // Full text wipe+reload only when we are the last registered controller. With peers
        // (home + MultiInstance A/B), still drop Intrinsics + GlobalMultiParagraph + Skia
        // ParagraphCache — each MI embed runs full MainPage() and would otherwise pin layout
        // nets across rounds (nativehook Text/Paragraph + residual layouter).
        val clearTextFull = trimTextCachesOnRouteDispose && peerControllers <= 1
        val clearMultiParagraphOnly = trimTextCachesOnRouteDispose && !clearTextFull
        composeMemoryReclaimLog {
            "trimOnControllerDisposed controllerId=$controllerId peers=$peerControllers " +
                "forceClosedPins=$forceClosed clearTextFull=$clearTextFull " +
                "clearMpOnly=$clearMultiParagraphOnly"
        }
        if (clearTextFull) {
            trimTextAndLayoutCaches("controller_dispose", controllerId)
            androidx.compose.ui.text.platform.TextPlatformFontCache.hardTrimAllForIdleOrPressure()
            // Align with hide/route full refresh + LowMemory: skikoMain has no
            // onClearPlatformTypefaceCacheExtra hook, so clear L3 SkiaTypefaceCache here.
            // Peers>0 must keep these warm for home — only last-controller (clearTextFull).
            @OptIn(InternalTextApi::class) clearOhosSkiaTypefaceCache()
        } else if (clearMultiParagraphOnly) {
            // Peers alive: drop Intrinsics+MP+paragraph nets; do not wipe peer typefaces.
            TextPlatformLayoutCache.clearGlobalMultiParagraphCacheOnly()
        }
        if (trimSkiaCachesOnRouteDispose) {
            OhosSkiaMemoryTrim.trimGpuAndGlobalCaches(
                controllerId = controllerId,
                purgeProcessWideCaches = false,
            )
        }
        // Intentionally no GC here: [aboutToDisappear] still holds the composition until
        // disposeMediator(). Collecting first keeps LayoutNode/String/SkData reachable and the
        // jemalloc Heap Alloc ladder (SafeAlloc) never drops. Call [requestGcAfterMediatorDisposed]
        // after disposeMediator.
    }

    private var lastDisposeGcTimeMs: Long = 0L
    private var burstStartTimeMs: Long = 0L
    private var pendingDisposeFinalizerSweepJob: kotlinx.coroutines.Job? = null
    /** Starvation guard: force a GC collect if continuous pops defer beyond this window. */
    private const val MAX_DEFERRED_GC_BURST_MS = 1800L

    /**
     * Kotlin/Native GC after the Compose mediator/composition is gone.
     *
     * Must run **after** [androidx.compose.ui.window.ComposeArkUIViewContainer.disposeMediator]:
     * Konan CustomAllocator pages (strings, LayoutNode, …) only become unreachable then. A collect
     * before dispose is a no-op for that graph and leaves Heap Alloc sticky across MultiInstance
     * rounds (MI-only nativehook SafeAlloc≈36MB).
     */
    fun requestGcAfterMediatorDisposed(
        controllerId: String,
    ) {
        if (!proactiveReclaimActive() || !requestGcAfterRouteTrim) {
            return
        }

        val now = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
        val peerControllers =
            androidx.compose.ui.arkui.BasicArkUIViewController.getControllerCount()
        val isUnderMemoryPressure = !OhosMemoryBudget.isHealthy()
        val timeSinceLastGc = now - lastDisposeGcTimeMs

        // 1. Memory pressure fast-path: reclaim immediately without waiting for transition settling
        // as long as the minimum 500ms cooldown is met.
        if (isUnderMemoryPressure && timeSinceLastGc >= 500L) {
            lastDisposeGcTimeMs = now
            burstStartTimeMs = 0L
            pendingDisposeFinalizerSweepJob?.cancel()
            composeMemoryReclaimLog {
                "requestGcAfterMediatorDisposed: urgent collect under memory pressure controllerId=$controllerId"
            }
            requestNativeGc("controller_dispose_urgent_pressure")
            return
        }

        // 2. Anti-starvation guard: if rapid popping continues beyond MAX_DEFERRED_GC_BURST_MS,
        // force a collection instead of postponing indefinitely.
        if (
            burstStartTimeMs > 0L &&
                (now - burstStartTimeMs) >= MAX_DEFERRED_GC_BURST_MS &&
                timeSinceLastGc >= 500L
        ) {
            lastDisposeGcTimeMs = now
            burstStartTimeMs = 0L
            pendingDisposeFinalizerSweepJob?.cancel()
            composeMemoryReclaimLog {
                "requestGcAfterMediatorDisposed: forced collect hitting max burst window controllerId=$controllerId"
            }
            requestNativeGc("controller_dispose_max_burst")
            return
        }

        if (burstStartTimeMs == 0L) {
            burstStartTimeMs = now
        }

        // 3. Normal transition-aware trailing debounce.
        val targetDelayMs = if (peerControllers <= 0) 150L else 600L
        pendingDisposeFinalizerSweepJob?.cancel()
        pendingDisposeFinalizerSweepJob =
            reclaimScope.launch {
                kotlinx.coroutines.delay(targetDelayMs)
                lastDisposeGcTimeMs = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
                burstStartTimeMs = 0L
                val tag =
                    if (peerControllers <= 0) "controller_dispose_all_idle"
                    else "controller_dispose_settled"
                composeMemoryReclaimLog {
                    "requestGcAfterMediatorDisposed executing $tag delay=${targetDelayMs}ms controllerId=$controllerId"
                }
                requestNativeGc(tag)
            }
    }

    /**
     * Trim after the nav transition animation window; the outgoing route should already be
     * disposed. Soft-only (same work as [trimOnRouteLeaveSoft]).
     */
    fun trimOnNavTransitionSettled(controllerId: String, fromRoute: String, toRoute: String) {
        if (!proactiveReclaimActive()) return
        runRouteLeaveSoftImageAndLayers(
            controllerId = controllerId,
            routeKey = "nav:$fromRoute->$toRoute",
            reason = "nav_settle",
        )
    }

    /**
     * Soft clear after a density / fontScale / fontWeight / locale configuration change.
     *
     * Correctness-first: drop the stale [TextPlatformLayoutCache]. Optionally schedule a Normal
     * [OhosTextSkiaReloadScheduler] reshape. Does **not** bump the image `@gen`, does **not** run a
     * Critical TextSkiaReload, and is **not** gated on [proactiveReclaimActive] (stale paragraph
     * metrics would be wrong after a fontScale/density change).
     *
     * Set [scheduleTextSkiaReload] to false when the Skia path already cleared layout / hardTrimmed
     * and invalidated (config / Critical TextSkiaReload). A deferred Normal reload ~300ms later
     * would bump the text-layout epoch again past the 100ms coalesce window for the same change.
     *
     * Theme-only updates should not call this. Rotation uses a separate lightweight path.
     */
    fun softClearOnConfigurationChanged(
        controllerId: String,
        densityOrFontChanged: Boolean,
        localeChanged: Boolean = false,
        scheduleTextSkiaReload: Boolean = true,
    ) {
        if (!densityOrFontChanged && !localeChanged) return
        composeMemoryReclaimLog {
            "softClearOnConfigurationChanged controllerId=$controllerId " +
                "densityOrFont=$densityOrFontChanged locale=$localeChanged " +
                "scheduleReload=$scheduleTextSkiaReload action=text_layout_clear"
        }
        TextPlatformLayoutCache.clear()
        if (!scheduleTextSkiaReload) return
        OhosTextSkiaReloadScheduler.markAfterCacheReclaim(
            reason = "config",
            controllerId = controllerId,
            severity = OhosTextSkiaReloadScheduler.Severity.Normal,
        )
    }

    /** Per-controller last heavy-trim time so concurrent MultiInstance Backs do not clobber. */
    private val lastRouteHeavyTrimAtMsByController = mutableMapOf<String, Long>()
    private var pendingRouteSettledGcJob: kotlinx.coroutines.Job? = null

    private fun runRouteTrimHeavy(controllerId: String, gcReason: String) {
        val nowMs = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
        val lastAt = lastRouteHeavyTrimAtMsByController[controllerId] ?: 0L
        val skipHeavyWork = controllerId.isNotBlank() && (nowMs - lastAt) < ROUTE_HEAVY_DEBOUNCE_MS
        if (skipHeavyWork) {
            composeMemoryReclaimLog {
                "runRouteTrimHeavy debounce-skip text/skia controllerId=$controllerId " +
                    "dtMs=${nowMs - lastAt}"
            }
        } else {
            if (controllerId.isNotBlank()) {
                lastRouteHeavyTrimAtMsByController[controllerId] = nowMs
                // Bound map growth: drop stale slots well past debounce.
                if (lastRouteHeavyTrimAtMsByController.size > 16) {
                    val staleBefore = nowMs - ROUTE_HEAVY_DEBOUNCE_MS * 4
                    val staleKeys =
                        lastRouteHeavyTrimAtMsByController.mapNotNull { (id, at) ->
                            if (at < staleBefore) id else null
                        }
                    for (id in staleKeys) {
                        lastRouteHeavyTrimAtMsByController.remove(id)
                    }
                }
            }
            if (trimTextCachesOnRouteDispose) {
                trimTextAndLayoutCaches(gcReason, controllerId)
            }
            if (trimSkiaCachesOnRouteDispose) {
                OhosSkiaMemoryTrim.trimGpuAndGlobalCaches(
                    controllerId = controllerId,
                    purgeProcessWideCaches = reclaimProcessFontOnRouteDispose,
                )
            }
        }
        // Always refresh trailing GC: first hit may be early (onDispose); bridge +400ms extends
        // the settle window so CustomAllocator pages from the leaving route can go unreachable.
        if (requestGcAfterRouteTrim) {
            scheduleGcAfterRouteSettled(controllerId, gcReason)
        }
    }

    /**
     * Trailing K/N GC after in-app route heavy trim. Mirrors [requestGcAfterMediatorDisposed] for
     * same-controller Back (composition leave without disposeMediator).
     */
    private fun scheduleGcAfterRouteSettled(controllerId: String, gcReason: String) {
        pendingRouteSettledGcJob?.cancel()
        pendingRouteSettledGcJob =
            reclaimScope.launch {
                kotlinx.coroutines.delay(ROUTE_SETTLED_GC_DELAY_MS)
                composeMemoryReclaimLog {
                    "scheduleGcAfterRouteSettled executing reason=$gcReason " +
                        "delay=${ROUTE_SETTLED_GC_DELAY_MS}ms controllerId=$controllerId"
                }
                requestNativeGc("route_settled:$gcReason")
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
     * runtime may be fusion-renderer, where that external symbol has no implementation: calling it
     * SIGSEGVs (SEGV_ACCERR). SIGSEGV is not a throwable, so outer `runCatching` cannot catch it.
     * Host hide / foreground low-memory / DMA release all reach here, so gate in one place.
     */
    /** True when the active runtime backend is skia (safe to call skiko skia-only externals). */
    private val skikoCallsAllowed: Boolean
        get() = resolveActiveRendererBackendId() == SKIA_BACKEND_ID

    private fun drainOhosSurfaceBufferReleasesIfSkia() {
        if (!skikoCallsAllowed) return
        runCatching { drainOhosSurfaceBufferReleases() }
    }

    /**
     * Drains borrowed-texture release queue entries still backlogged after show: while hidden,
     * the own context is locked by `blockEglRecoverUntilSurfaceShow` and, with no live sibling to
     * fall back to, drain fails and the queue backs up; once show restores the own context, run
     * one more drain to flush it.
     */
    internal fun drainDmaSurfaceBufferReleasesOnSurfaceShow(controllerId: String) {
        drainDmaSurfaceBufferReleases(reason = "surface_show", controllerId = controllerId)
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
     * `BorrowTextureFrom` wrapper is still in the [org.jetbrains.skia.DirectContext] resource
     * cache, so the owner first runs `submit(syncCpu = true)` + an unlocked purge, and only then
     * drains the queue — the inline destroy needs the creator EGL context to be current
     * (`DrainOhosReleaseQueueOnCurrentGLThread` returns early without one).
     *
     * The hop goes through [OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport]: the parallel
     * render dispatcher while it is alive, Main for the serial path. Never blocks Main on the
     * owner.
     */
    suspend fun drainDmaReleasesOnGlOwner(controllerId: String, reason: String = "explicit") {
        if (controllerId.isBlank()) {
            drainOhosSurfaceBufferReleasesIfSkia()
            return
        }
        OhosSkiaDirectContextRegistry.peekSession(controllerId)?.scheduleGpuPurge()
        var drained =
            OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport(controllerId) { dc ->
                // Hard fence once here; purge must not syncCpu again (would stall owner twice).
                runCatching { dc.submit(syncCpu = true) }
                runCatching { SkiaMemoryCompat.purgeUnlockedOrSqueeze(dc, syncCpu = false) }
                SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                    ?: runCatching { drainOhosSurfaceBufferReleases() }
                true
            }
        // Creator context already tore down: EGLImage is display-wide, so any live sibling context
        // on the same display can drain the shared release queue.
        if (drained != true) {
            drained =
                OhosSkiaDirectContextRegistry.withAnyLiveGlOwnerForDrain(controllerId) { _ ->
                    SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                        ?: runCatching { drainOhosSurfaceBufferReleases() }
                    kLog.d(
                        "OhosComposeMemory:",
                        "dmaDrainOnGlOwner fallback-live-peer reason=$reason controllerId=$controllerId",
                    )
                    true
                }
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
     * When no owner is available the close falls back to the calling thread plus a best-effort
     * drain.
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
        val ok =
            OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport(controllerId) { dc ->
                bitmaps.forEach { bmp ->
                    val img = bmp.asSkiaImageOrNull()
                    if (img != null) {
                        closed++
                        // `.toInt()` keeps this robust across skiko forks where the refcount width
                        // differs.
                        refCountSum += runCatching { img.refCount.toInt() }.getOrDefault(0)
                    }
                    bmp.releaseSkiaBackingIfHeld()
                }
                runCatching { dc.submit(syncCpu = true) }
                // Squeeze the cache budget so unlocked BorrowTextureFrom entries leave the cache
                // and
                // reach OhosTextureReleaseProc, then drain twice (the first purge only enqueues).
                // Fence already done above — purge stays async.
                val prevLimit = runCatching { dc.resourceCacheLimit }.getOrNull()
                if (prevLimit != null) {
                    runCatching { dc.resourceCacheLimit = 0 }
                }
                runCatching { SkiaMemoryCompat.performDeferredCleanupOrPurge(dc, msNotUsed = 0L) }
                runCatching { SkiaMemoryCompat.purgeUnlockedOrSqueeze(dc, syncCpu = false) }
                SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                    ?: runCatching { drainOhosSurfaceBufferReleases() }
                runCatching { SkiaMemoryCompat.purgeUnlockedOrSqueeze(dc, syncCpu = false) }
                SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                    ?: runCatching { drainOhosSurfaceBufferReleases() }
                if (prevLimit != null) {
                    runCatching { dc.resourceCacheLimit = prevLimit }
                }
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
        val launchNow =
            synchronized(closeDrainLock) {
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
                val ids =
                    synchronized(closeDrainLock) {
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
     * Hide cleanup: drop this controller's L2 images. Bump `@gen` only when [invalidateSession] is
     * true **and** the native surface is destroyed (HEAVY hide / single-instance long hide).
     * Peer-DEFER ([trimControllerOnHide] with `allowTextSkia=false`) always keeps `@gen`:
     * XComponent may already have set `nativeSurfaceHasBeenDestroyed=true` while DirectContext
     * stays alive for return — bumping forced home `Compose_0` re-decode into jemalloc each
     * MultiInstance round. Dispose still invalidates via [trimOnControllerDisposed]; real DC
     * recreate bumps via `recordDirectContextCreated`.
     */
    private fun trimImageCacheAndDrainDma(controllerId: String, invalidateSession: Boolean = true) {
        val controller = BasicArkUIViewController.getController(controllerId)
        val surfaceDestroyed =
            (controller as? ComposeArkUIViewContainer)?.nativeSurfaceHasBeenDestroyed == true
        if (invalidateSession && surfaceDestroyed) {
            OhosSkiaDirectContextRegistry.invalidateImageCacheSession(controllerId)
            OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)
            OhosDeferredNoCopySkiaImageRelease.drainPendingImmediately(controllerId)
        } else {
            clearImageCacheKeepGeneration(controllerId)
        }
        drainOhosSurfaceBufferReleasesIfSkia()
    }

    /**
     * Clear Compose text layout caches + Skia FontCollection.ParagraphCache.
     *
     * Does **not** schedule [OhosTextSkiaReloadScheduler] and does **not** allocate a new FontCache
     * (private cache is once per controller). Font-face purges mark Critical reload from
     * [OhosSkiaMemoryTrim.trimGpuAndGlobalCaches] / hide textSkia paths.
     */
    private fun trimTextAndLayoutCaches(reason: String, controllerId: String? = null) {
        composeMemoryReclaimLog {
            "trimTextAndLayoutCaches reason=$reason controllerId=${controllerId ?: "-"} " +
                "action=layout+skia_paragraph_cache_reset no_text_skia_reload"
        }
        TextPlatformLayoutCache.clear()
    }

    private fun requestNativeGc(reason: String) {
        OhosGcCoordinator.requestCollect(reason)
    }

    /**
     * After heavy hide [closeRender]: drain deferred DMA releases. Explicit K/N GC only when
     * [requestGcAfterHideTrim] is on — same gate as [trimControllerOnHide] (default off to avoid
     * Main-thread `GC.collect` stalls on visible peers).
     */
    fun runPostCloseCpuRelease() {
        if (!proactiveReclaimActive() || !trimOnHideEnabled) return
        drainOhosSurfaceBufferReleasesIfSkia()
        if (requestGcAfterHideTrim) {
            requestNativeGc("runPostCloseCpuRelease")
        }
    }
}

/**
 * Skia path: one private FontCache + single resolver; config softClear + invalidate already ran.
 * Skip Normal TextSkiaReload so we do not double-reshape ~300ms later. Fusion still schedules.
 */
internal fun shouldScheduleTextSkiaReloadAfterConfigurationSoftClear(
    skiaOwnsFontFamilyResolver: Boolean
): Boolean = !skiaOwnsFontFamilyResolver
