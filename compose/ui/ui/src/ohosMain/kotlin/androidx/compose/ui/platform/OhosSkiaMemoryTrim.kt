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
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.res.OhosImageCache
import androidx.compose.ui.res.OhosNoCopyImageBitmapPins
import androidx.compose.ui.text.InternalTextApi
import kotlin.concurrent.Volatile
import org.jetbrains.skia.Graphics
import org.jetbrains.skiko.currentNanoTime

/**
 * Compile-time switch for the GPU texture-leak probe public APIs ([OhosGpuMemorySnapshot],
 * [OhosSkiaMemoryTrim.snapshot], [logSnapshot], diag logging).
 *
 * Keep **false** for release so Kotlin/Native DCE strips the probe bodies. Flip to **true** only
 * while investigating GLES growth with the demo page.
 *
 * Production trim (scroll-settle / soft-threshold / memory pressure) is **not** gated here.
 */
const val OHOS_GPU_PROBE_API_ENABLED: Boolean = false

/**
 * Compile-time gate for production reclaim/trim INFO under tag `OhosComposeMemory:`. Default false
 * for DCE. WARN/ERROR stay ungated. Probe-only INFO uses [OHOS_GPU_PROBE_API_ENABLED].
 */
const val OHOS_COMPOSE_MEMORY_RECLAIM_LOG_ENABLED: Boolean = false

/**
 * Log only when [OHOS_COMPOSE_MEMORY_RECLAIM_LOG_ENABLED]; the message lambda is not evaluated when
 * false.
 */
internal inline fun composeMemoryReclaimLog(message: () -> String) {
    if (OHOS_COMPOSE_MEMORY_RECLAIM_LOG_ENABLED) {
        kLog.i("OhosComposeMemory:", message())
    }
}

/**
 * Snapshot of Skia DirectContext GPU resource usage for GLES leak A/B (paired with kernel `gles
 * image` dumps).
 *
 * Bodies are DCE'd when [OHOS_GPU_PROBE_API_ENABLED] is false.
 *
 * Note: on this repository's Skiko line there is no per-context `getResourceBytes()`, so
 * [resourceBytes] is the **process-wide** Skia resource-cache total (see [SkiaMemoryCompat]). Read
 * it as a directional indicator, not as this controller's exact footprint.
 */
data class OhosGpuMemorySnapshot(
    val controllerId: String,
    val resourceBytes: Long,
    val resourceCacheLimit: Long,
    val softThresholdBytes: Long,
    val eglReady: Boolean,
    val directContextValid: Boolean,
    val l2Summary: String,
    val pinSummary: String,
    val gpuPurgeEnabled: Boolean,
    val probeLoggingEnabled: Boolean,
) {
    fun toLogLine(): String {
        if (!OHOS_GPU_PROBE_API_ENABLED) return "gpuProbe (DCE)"
        val mb = if (resourceBytes >= 0L) resourceBytes / (1024L * 1024L) else -1L
        val limitMb = if (resourceCacheLimit >= 0L) resourceCacheLimit / (1024L * 1024L) else -1L
        return "gpuProbe id=$controllerId resourceBytes=$resourceBytes (${mb}MB) " +
            "limit=$resourceCacheLimit (${limitMb}MB) soft=${softThresholdBytes / (1024L * 1024L)}MB " +
            "eglReady=$eglReady dcValid=$directContextValid purgeEnabled=$gpuPurgeEnabled " +
            "probeLog=$probeLoggingEnabled $l2Summary $pinSummary"
    }
}

/**
 * Skia GPU / global CPU cache trim for the OHOS Compose memory policy.
 *
 * Configuration fields are public and App-overridable (process-wide). Framework-only trim entry
 * points below are `internal`.
 *
 * Provides:
 * 1. Configurable memory trim levels mapped from system AbilityComponent memory callbacks.
 * 2. Purge switches for the Skia font strike cache and DirectContext GPU resources.
 * 3. Proactive GPU resource budget monitoring to prevent unbounded GPU memory growth.
 */
@OptIn(InternalTextApi::class)
object OhosSkiaMemoryTrim {
    /**
     * Compile-time switch for periodic GPU probe diagnostics (L2/pin/limit) on the present path,
     * and for Skia session lifecycle debug logs (DirectContext `@gen` bump / composition refresh).
     * Default false for DCE; also a no-op when [OHOS_GPU_PROBE_API_ENABLED] is false.
     */
    const val gpuProbeDiagLoggingEnabled: Boolean = false

    /**
     * GPU-side cache limit per DirectContext (GrResourceCache). -1 = use the Skia default (256MB).
     * Read when a DirectContext is created; changing this does not resize already-created contexts
     * unless [applyResourceCacheLimitToLiveContexts] is called.
     */
    var defaultGpuResourceCacheLimitBytes: Long = -1L

    /**
     * CPU-side cache limit (SkResourceCache). -1 = use the Skia default. Read on DirectContext
     * creation.
     */
    var defaultCpuResourceCacheLimitBytes: Long = -1L

    /**
     * High-water threshold (bytes) for a proactive GPU resource purge. When a session's total GPU
     * resource bytes exceed this, a GPU purge is scheduled and consumed in-pipeline flush. <=0 =
     * disabled.
     */
    var gpuResourceBytesSoftThreshold: Long = 128L * 1024L * 1024L

    /**
     * Low-water threshold (bytes) for purge hysteresis. Once a purge is scheduled, no new purge is
     * scheduled until total bytes fall back to or below this value. <=0 disables hysteresis and
     * relies only on [gpuPurgeCooldownMs].
     */
    var gpuResourceBytesLowThreshold: Long = 96L * 1024L * 1024L

    /** Cooldown (ms) between proactive GPU purge schedules, to avoid purge/reclaim jitter. */
    var gpuPurgeCooldownMs: Long = 2_000L

    /**
     * Opt-in: let the proactive budget probe schedule a GPU purge when this session's
     * [org.jetbrains.skia.DirectContext] resource bytes exceed [gpuResourceBytesSoftThreshold].
     *
     * The probe measures **per-context** bytes ([SkiaMemoryCompat.resourceBytesOrNull]); the
     * historical name came from a Skiko line without a per-context query and no longer selects a
     * process-wide proxy. It stays off by default because scheduling purges during scrolling trades
     * texture re-upload cost for Graph headroom — enable it after a device check. Scroll-settle /
     * hide / memory-pressure purges are unaffected and keep working.
     *
     * When the byte probe is blind (no `getResourceBytes`), [maybeForegroundMaintenanceGpuReclaim]
     * covers DevEco foreground soak — that path is always on (not a product toggle).
     */
    var proactiveGpuBudgetProbeEnabled: Boolean = false

    /**
     * Cadence for **foreground maintenance** soft GPU reclaim (while the app stays foregrounded).
     *
     * Always-on while [OhosImageMemoryPolicy.proactiveReclaimActive] and [gpuPurgeEnabled]: every
     * [foregroundMaintenanceGpuReclaimIntervalMs], or when pin count ≥
     * [foregroundMaintenanceGpuReclaimPinThreshold] after
     * [foregroundMaintenanceGpuReclaimPinMinIntervalMs], evict L2 recent-disposed entries and
     * schedule a **soft** unlocked GPU purge. Does **not** need `getResourceBytes`. Independent of
     * [maybeScheduleGpuPurgeIfOverBudget]. Not exposed to demos — required for long foreground
     * soak when hide/route trim does not fire.
     */
    internal var foregroundMaintenanceGpuReclaimIntervalMs: Long = 15_000L

    /**
     * Pin-count gate for foreground maintenance reclaim. High pin count means textures are still
     * locked; soft purge alone cannot free them until L2/composition unpin — still schedule soft
     * purge + stale L2 trim so unlocked scratch can drop.
     */
    internal var foregroundMaintenanceGpuReclaimPinThreshold: Int = 48

    /**
     * Minimum interval for pin-triggered maintenance reclaim. Prevents a static high-pin page from
     * firing every [gpuPurgeCooldownMs] while the time gate is still armed.
     */
    internal var foregroundMaintenanceGpuReclaimPinMinIntervalMs: Long = 5_000L

    @Deprecated(
        message = "Renamed: the probe measures per-context bytes, not a process-wide proxy.",
        replaceWith = ReplaceWith("proactiveGpuBudgetProbeEnabled"),
    )
    var gpuResourceBudgetProbeUsesProcessWideProxy: Boolean
        get() = proactiveGpuBudgetProbeEnabled
        set(value) {
            proactiveGpuBudgetProbeEnabled = value
        }

    /**
     * Cooldown (ms) between scroll-settle GPU purges. App-overridable; defaults to 5s to avoid
     * repeated purge/recreate jitter during back-to-back flings, drags, or quick direction changes.
     */
    var scrollSettleGpuPurgeCooldownMs: Long = 5_000L

    /**
     * Minimum interval (ms) between GPU resource byte probes. The probe is called every frame;
     * throttle it so the hot path only pays the byte query at this cadence. <=0 probes on every
     * call.
     */
    var gpuResourceProbeIntervalMs: Long = 1_000L

    /**
     * Whether GPU resource purge (flush + submit + unlocked-resource release) is enabled on memory
     * trim.
     *
     * Uses the unlocked-purge path on purpose: textures still referenced by pinned no-copy
     * [androidx.compose.ui.graphics.ImageBitmap] /
     * [androidx.compose.ui.res.OhosNoCopyImageBitmapPins] stay locked and are **not** released.
     * Investigate GLES growth with [gpuProbeDiagLoggingEnabled] / [snapshot].
     */
    var gpuPurgeEnabled: Boolean = true

    @Volatile private var lastGpuPurgeScheduleAtNanos: Long = 0L

    @Volatile private var lastGpuResourceProbeAtNanos: Long = 0L

    @Volatile private var lastGpuResourceProbeLogAtNanos: Long = 0L

    @Volatile private var gpuPurgeArmed: Boolean = true

    /** Set once when the per-context byte probe turns out to be blind (fork Skiko not deployed). */
    @Volatile private var gpuBudgetProbeBlindLogged: Boolean = false

    @Volatile private var lastScrollSettleGpuPurgeAtNanos: Long = 0L

    @Volatile private var lastForegroundMaintenanceReclaimAtNanos: Long = 0L

    /**
     * Cadence for evaluating pin/time gates in [maybeForegroundMaintenanceGpuReclaim]. Must not
     * share [lastGpuResourceProbeAtNanos] with [maybeScheduleGpuPurgeIfOverBudget] — otherwise a
     * present-path budget probe starves maintenance reclaim for a full probe interval.
     */
    @Volatile private var lastForegroundMaintenanceProbeAtNanos: Long = 0L

    /**
     * Point-in-time GPU / L2 / pin snapshot for [controllerId]. Returns null when there is no
     * session or when [OHOS_GPU_PROBE_API_ENABLED] is false (DCE).
     */
    fun snapshot(controllerId: String): OhosGpuMemorySnapshot? {
        if (!OHOS_GPU_PROBE_API_ENABLED) return null
        val session = OhosSkiaDirectContextRegistry.peekSession(controllerId) ?: return null
        // `DirectContext.getResourceBytes()` / `resourceCacheLimit` are skiko externals that only
        // exist under the skia backend ([skikoGraphicsCallable]); under fusion they fault instead
        // of
        // throwing, so the context is not even resolved here. The snapshot then reports "no
        // context".
        val ctx = if (skikoGraphicsCallable) session.resolveDirectContextForGpuProbe() else null
        val resourceBytes = ctx?.let { SkiaMemoryCompat.resourceBytesOrNull(it) } ?: -1L
        val limit = ctx?.resourceCacheLimit ?: defaultGpuResourceCacheLimitBytes
        return OhosGpuMemorySnapshot(
            controllerId = controllerId,
            resourceBytes = resourceBytes,
            resourceCacheLimit = limit,
            softThresholdBytes = gpuResourceBytesSoftThreshold,
            eglReady = session.isEglReady,
            directContextValid = session.isDirectContextValid,
            l2Summary = OhosImageCache.diagnosticSummary(),
            pinSummary = OhosNoCopyImageBitmapPins.diagnosticSummary(),
            gpuPurgeEnabled = gpuPurgeEnabled,
            probeLoggingEnabled = gpuProbeDiagLoggingEnabled,
        )
    }

    /** Snapshots every registered DirectContext session (empty when none / DCE). */
    fun snapshotAll(): List<OhosGpuMemorySnapshot> {
        if (!OHOS_GPU_PROBE_API_ENABLED) return emptyList()
        return OhosSkiaDirectContextRegistry.allSessions().keys.mapNotNull { snapshot(it) }
    }

    /**
     * Logs [snapshot] at INFO (`OhosComposeMemory:` / `gpuProbe`) and returns it. No-op when
     * [OHOS_GPU_PROBE_API_ENABLED] is false.
     */
    fun logSnapshot(controllerId: String): OhosGpuMemorySnapshot? {
        if (!OHOS_GPU_PROBE_API_ENABLED) return null
        val snap =
            snapshot(controllerId)
                ?: run {
                    kLog.i("OhosComposeMemory:", "gpuProbe id=$controllerId (no session)")
                    return null
                }
        kLog.i("OhosComposeMemory:", snap.toLogLine())
        return snap
    }

    /**
     * Immediate unlocked GPU purge for [controllerId] (same path as the memory-pressure trim).
     * Locked / pinned no-copy textures are retained.
     *
     * When the DirectContext is render-owner-owned (not published to the session) this only
     * **schedules** an in-pipeline purge — never a Main-thread GL submit.
     */
    fun purgeUnlocked(controllerId: String) {
        if (OHOS_GPU_PROBE_API_ENABLED) {
            kLog.i("OhosComposeMemory:", "purgeUnlocked begin controllerId=$controllerId")
            logSnapshot(controllerId)
        }
        trimDirectContextGpuCache(controllerId)
        if (OHOS_GPU_PROBE_API_ENABLED) {
            kLog.i(
                "OhosComposeMemory:",
                "purgeUnlocked end controllerId=$controllerId (parallel=scheduled)",
            )
        }
    }

    /**
     * Hide / teardown-safe variant of [purgeUnlocked]: only **arms** the in-pipeline purge, never
     * runs `flush()` + `submit()` on the calling thread.
     *
     * On the serial path the DirectContext is published to the session, so [purgeUnlocked] enters
     * [trimDirectContextGpuCache]'s direct branch and submits GL from the caller. At
     * `onHideCleanup` that caller is Main and the XComponent surface is already hidden, which
     * stalls input until the frame callback is declared unresponsive: `onHideCleanup →
     * deepGpuReclaimOnHide → purgeUnlocked → purgeUnlockedOrSqueeze → DirectContext.submit →
     * GrGLGpu::onSubmitToGpu → glGetError` (AppFreeze / LIFECYCLE_TIMEOUT). The armed purge is
     * consumed by the next in-pipeline flush, i.e. on the thread that owns GL with a live surface.
     *
     * The github line guards the same hazard inside
     * `ComposeSceneRender.purgeUnlockedAndDrainOnOwnerThread` (via `isEglCurrentOnCallingThread`)
     * and does the immediate purge from `SkiaRendererStrategyImpl.prepareGpuForNativeSurfaceHide`,
     * i.e. before native DestroySurface. Both exist here now: the EGL-current probe is
     * `BasicArkUIViewController.isEglCurrent()` /
     * [SelfRenderBackendHooks.isEglCurrentOnCallingThread], and the surface-hide callback purges on
     * the owner thread. `deepGpuReclaimOnHide` runs later — after `OnSurfaceHideCB` — so it stays
     * arm-only on purpose: in that phase `eglGetCurrentContext()` can still match while the window
     * surface is already gone, which is exactly the freeze above.
     */
    fun purgeUnlockedDeferred(controllerId: String) {
        if (!gpuPurgeEnabled) {
            kLog.d(
                "OhosComposeMemory:",
                "purgeUnlockedDeferred SKIP (gpuPurgeEnabled=false) controllerId=$controllerId",
            )
            return
        }
        OhosSkiaDirectContextRegistry.invalidateComposeGpuResourcesBeforePurge(controllerId)
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        session.scheduleGpuPurge()
        composeMemoryReclaimLog {
            "purgeUnlockedDeferred scheduled in-pipeline purge controllerId=$controllerId " +
                "eglReady=${session.isEglReady} dcValid=${session.isDirectContextValid} " +
                "(no calling-thread GL; consume on next flush)"
        }
    }

    /**
     * Probe-only multi-step reclaim: L2 clear → GPU unlock purge → process-wide font/resource →
     * FaceRec release → hard font reclaim (cooldown bypassed). Use from the GPU texture-leak probe
     * after emptying the stress list; check DevEco Native Heap live, not only [snapshot].
     */
    fun probeAggressiveReclaim(controllerId: String, phase: String = "manual") {
        if (!OHOS_GPU_PROBE_API_ENABLED) return
        kLog.i(
            "OhosComposeMemory:",
            "probeAggressiveReclaim BEGIN phase=$phase controllerId=$controllerId " +
                OhosImageCache.diagnosticSummary() +
                " " +
                OhosNoCopyImageBitmapPins.diagnosticSummary(),
        )
        logSnapshot(controllerId)
        OhosImageCache.clear()
        kLog.i("OhosComposeMemory:", "probeAggressiveReclaim phase=$phase step=clearL2")
        trimDirectContextGpuCache(controllerId)
        kLog.i("OhosComposeMemory:", "probeAggressiveReclaim phase=$phase step=gpuTrim")
        purgeProcessWideFontAndResourceCaches()
        kLog.i("OhosComposeMemory:", "probeAggressiveReclaim phase=$phase step=processWideFont")
        releaseFontFacesForRss(reason = "probe_$phase")
        lastHardFontReclaimMs = 0L
        val hard = tryHardFontReclaim(reason = "probe_$phase")
        kLog.i("OhosComposeMemory:", "probeAggressiveReclaim phase=$phase step=hardFont ran=$hard")
        logSnapshot(controllerId)
        kLog.i(
            "OhosComposeMemory:",
            "probeAggressiveReclaim END phase=$phase controllerId=$controllerId " +
                OhosImageCache.diagnosticSummary() +
                " " +
                OhosNoCopyImageBitmapPins.diagnosticSummary(),
        )
    }

    /**
     * Probe-only: request a Kotlin/Native [OhosGcCoordinator] collect so CPU ImageBitmap slabs can
     * drop from Native Heap after composition releases them. No-op when the probe API is DCE'd.
     */
    fun probeRequestGc(reason: String = "probe") {
        if (!OHOS_GPU_PROBE_API_ENABLED) return
        kLog.i("OhosComposeMemory:", "probeRequestGc reason=$reason")
        OhosGcCoordinator.requestCollect("probe_$reason")
    }

    /**
     * Sets [defaultGpuResourceCacheLimitBytes] and applies [limitBytes] to live DirectContexts.
     * Pass -1 to leave the Skia default on **new** contexts only (live contexts keep their limit).
     */
    fun applyResourceCacheLimitToLiveContexts(limitBytes: Long) {
        defaultGpuResourceCacheLimitBytes = limitBytes
        if (limitBytes < 0L) return
        // `DirectContext.resourceCacheLimit` is a skiko-skia external: writing it under fusion
        // jumps
        // into an unresolved stub (SIGSEGV_ACCERR, uncatchable). `runCatching` below is no defence.
        if (!skikoGraphicsCallable) {
            composeMemoryReclaimLog {
                "applyResourceCacheLimit skipped skiko DirectContext " +
                    "(backend=${resolveActiveRendererBackendId()})"
            }
            return
        }
        for ((id, session) in OhosSkiaDirectContextRegistry.allSessions()) {
            val ctx = session.resolveDirectContextForGpuProbe() ?: continue
            runCatching {
                    ctx.resourceCacheLimit = limitBytes
                    composeMemoryReclaimLog {
                        "applyResourceCacheLimit controllerId=$id limitBytes=$limitBytes"
                    }
                }
                .onFailure {
                    kLog.w(
                        "OhosComposeMemory:",
                        "applyResourceCacheLimit failed id=$id: ${it.message}",
                    )
                }
        }
    }

    /**
     * Called when the system reports memory pressure (LEVEL_MODERATE, LEVEL_LOW, LEVEL_CRITICAL).
     * Every level runs the full complex trim path.
     */
    internal fun onSystemMemoryLevel(level: Int) {
        composeMemoryReclaimLog { "onSystemMemoryLevel received level=$level" }
        when (level) {
            1 -> onModerateMemory()
            2 -> onLowMemory()
            3 -> onCriticalMemory()
            else -> onModerateMemory()
        }
    }

    /** Level 1: Moderate memory pressure — full complex trim path. */
    internal fun onModerateMemory() {
        applyMemoryPressure("moderate")
    }

    /** Level 2: Low memory pressure — full complex trim path. */
    internal fun onLowMemory() {
        applyMemoryPressure("low")
    }

    /** Level 3: Critical memory pressure — full complex trim path. */
    internal fun onCriticalMemory() {
        applyMemoryPressure("critical")
    }

    private fun applyMemoryPressure(level: String) {
        composeMemoryReclaimLog { "applyMemoryPressure level=$level executing" }
        // GPU unlock on every pressure tier. Process font FaceRec only on Critical, and always
        // paired with TextSkiaReload — Moderate/Low must not purge faces without a rebuild mark
        // (production Critical path is OhosLowMemoryDefaults.fontCacheCallback).
        trimAllDirectContexts()
        if (level == "critical") {
            if (tryHardFontReclaim(reason = "pressure_critical")) {
                OhosTextSkiaReloadScheduler.markAfterCacheReclaim(
                    reason = "pressure_critical",
                    severity = OhosTextSkiaReloadScheduler.Severity.Critical,
                )
            }
        }
    }

    /**
     * @param purgeProcessWideCaches when false (default for route/hide), flushes and purges
     *   unlocked resources on this controller's [org.jetbrains.skia.DirectContext]. When true, also
     *   purges the process-wide Skia font/resource caches.
     */
    internal fun trimGpuAndGlobalCaches(
        controllerId: String,
        purgeProcessWideCaches: Boolean = false,
    ) {
        kLog.i(
            "MEMPROBE:",
            "trimGpuAndGlobalCaches controllerId=$controllerId purgeProcessWide=$purgeProcessWideCaches",
        ) // MEMPROBE(remove)
        trimDirectContextGpuCache(controllerId)
        if (purgeProcessWideCaches) {
            purgeProcessWideFontAndResourceCaches()
            OhosTextSkiaReloadScheduler.markAfterCacheReclaim(
                reason = "skia_process_purge",
                controllerId = controllerId,
                severity = OhosTextSkiaReloadScheduler.Severity.Critical,
            )
        }
    }

    /**
     * Cooldown for hard font reclaim (scheme C): Critical lowmem / long-background style
     * process-wide font face drop + reload. Avoids refresh storms.
     */
    var hardFontReclaimCooldownMs: Long = 90_000L

    @Volatile private var lastHardFontReclaimMs: Long = 0L

    /**
     * Whether skiko's `Graphics` externals can be called at all.
     *
     * They only have an implementation under the skia self-render backend. A `both` build keeps the
     * skia strategies registered while the runtime uses fusion-renderer, and the host reports low
     * memory (`onLowMemory`) on either backend, so this reclaim path is reached under fusion too —
     * calling the skiko externals there jumps into an unresolved stub: SIGSEGV_ACCERR at a bogus
     * PC, which `runCatching` cannot catch.
     */
    private val skikoGraphicsCallable: Boolean
        get() = resolveActiveRendererBackendId() == SKIA_BACKEND_ID

    internal fun purgeProcessWideFontAndResourceCaches() {
        kLog.i(
            "MEMPROBE:",
            "purgeProcessWide gpuPurgeEnabled=$gpuPurgeEnabled skikoCallable=$skikoGraphicsCallable",
        ) // MEMPROBE(remove)
        runCatching {
                if (gpuPurgeEnabled) {
                    OhosSkiaDirectContextRegistry.scheduleGpuPurgeForActiveSessions()
                }
                if (!skikoGraphicsCallable) {
                    // The host reports low memory on every backend, so this path is reached under
                    // fusion too; calling the skiko externals there faults (see
                    // [skikoGraphicsCallable]).
                    composeMemoryReclaimLog {
                        "purgeProcessWideFontAndResourceCaches skipped skiko Graphics " +
                            "(backend=${resolveActiveRendererBackendId()})"
                    }
                    return@runCatching
                }
                val prevTotalLimit = Graphics.resourceCacheTotalLimit
                Graphics.resourceCacheTotalLimit = 0
                try {
                    Graphics.purgeFontCache()
                    // Drop FreeType FaceRec / FILE streams after the strike purge (OHOS RSS
                    // reclaim).
                    SkiaMemoryCompat.safePurgeFontFaceCache()
                    // FaceRec gone → allow next FontFamily.Resolver to re-run glyph prewarm.
                    OhosFontGlyphPrewarm.invalidate("purgeProcessWideFontAndResourceCaches")
                    Graphics.purgeResourceCache()
                } finally {
                    // Restore even when a purge throws: leaving the process-wide CPU ResourceCache
                    // limit at 0 silently disables CPU caching for every Skia client in the
                    // process.
                    Graphics.resourceCacheTotalLimit = prevTotalLimit
                }
                composeMemoryReclaimLog { "purgeProcessWideFontAndResourceCaches done" }
            }
            .onFailure {
                kLog.w("OhosComposeMemory:", "purgeSkiaGlobalCaches failed: ${it.message}")
            }
    }

    /**
     * Strike-only purge after private [FontCache] dispose/close.
     *
     * Drops process-wide SkStrikeCache entries so MI reshape nets do not stick in jemalloc while
     * home peers stay alive. Does **not** call [SkiaMemoryCompat.safePurgeFontFaceCache] —
     * SharedSystemFontMgr FaceRec must remain warm (nativehook: FaceRec/hb stick on shared faces).
     */
    internal fun purgeStrikeCacheAfterPrivateFontDispose(reason: String) {
        runCatching {
                if (!skikoGraphicsCallable) {
                    composeMemoryReclaimLog {
                        "purgeStrikeCacheAfterPrivateFontDispose skipped skiko Graphics " +
                            "(backend=${resolveActiveRendererBackendId()}) reason=$reason"
                    }
                    return@runCatching
                }
                Graphics.purgeFontCache()
                composeMemoryReclaimLog {
                    "purgeStrikeCacheAfterPrivateFontDispose done reason=$reason"
                }
            }
            .onFailure {
                kLog.w(
                    "OhosComposeMemory:",
                    "purgeStrikeCacheAfterPrivateFontDispose failed: ${it.message}",
                )
            }
    }

    /**
     * Scheme B: purge glyph strikes, then release FreeType FaceRec / file streams without touching
     * the GPU resource budget. Safe for Hide when [OhosImageMemoryPolicy.reclaimTextSkiaOnHide].
     */
    internal fun releaseFontFacesForRss(reason: String) {
        kLog.i("MEMPROBE:", "releaseFontFacesForRss reason=$reason") // MEMPROBE(remove)
        runCatching {
                if (skikoGraphicsCallable) {
                    Graphics.purgeFontCache()
                    SkiaMemoryCompat.safePurgeFontFaceCache()
                    OhosFontGlyphPrewarm.invalidate("releaseFontFacesForRss:$reason")
                }
                composeMemoryReclaimLog {
                    "releaseFontFacesForRss reason=$reason skiko=$skikoGraphicsCallable"
                }
            }
            .onFailure {
                kLog.w("OhosComposeMemory:", "releaseFontFacesForRss failed: ${it.message}")
            }
    }

    /**
     * Scheme C (phase-1): frequency-gated hard font RSS reclaim. A full FontMgr/FontCache destroy
     * is deferred; this path is strike purge + FaceRec release under [hardFontReclaimCooldownMs],
     * then the caller schedules TextSkiaReload.
     *
     * @return true if reclaim ran; false if skipped due to cooldown.
     */
    internal fun tryHardFontReclaim(reason: String): Boolean {
        kLog.i("MEMPROBE:", "tryHardFontReclaim reason=$reason") // MEMPROBE(remove)
        val nowMs = currentNanoTime() / 1_000_000L
        val elapsed = nowMs - lastHardFontReclaimMs
        if (lastHardFontReclaimMs != 0L && elapsed < hardFontReclaimCooldownMs) {
            composeMemoryReclaimLog {
                "tryHardFontReclaim skipped reason=$reason cooldownMs=$hardFontReclaimCooldownMs " +
                    "elapsedMs=$elapsed"
            }
            return false
        }
        lastHardFontReclaimMs = nowMs
        purgeProcessWideFontAndResourceCaches()
        composeMemoryReclaimLog { "tryHardFontReclaim executed reason=$reason" }
        return true
    }

    /** Iterate all active [OhosSkiaDirectContextSession]s and trigger a GPU cache trim. */
    private fun trimAllDirectContexts() {
        val controllers = OhosSkiaDirectContextRegistry.allSessions().keys
        kLog.i(
            "MEMPROBE:",
            "trimAllDirectContexts n=${controllers.size} ids=$controllers",
        ) // MEMPROBE(remove)
        for (controllerId in controllers) {
            trimDirectContextGpuCache(controllerId)
        }
    }

    private fun trimDirectContextGpuCache(controllerId: String) {
        kLog.i(
            "MEMPROBE:",
            "trimDirectContextGpuCache controllerId=$controllerId",
        ) // MEMPROBE(remove)
        if (!gpuPurgeEnabled) {
            kLog.d(
                "OhosComposeMemory:",
                "trimDirectContextGpuCache SKIP (gpuPurgeEnabled=false) controllerId=$controllerId",
            )
            return
        }
        // This path measures and purges through skiko-skia externals
        // (`SkiaMemoryCompat.resourceBytesOrNull` -> `DirectContext.getResourceBytes`,
        // `purgeUnlockedOrSqueeze` -> `flush/submit/purgeUnlockedResources`), and skia's
        // `DirectContext` never exists under fusion — gate before resolving a session so we do not
        // depend on the "directContextState is always null" invariant alone.
        if (!skikoGraphicsCallable) {
            composeMemoryReclaimLog {
                "trimDirectContextGpuCache skipped skiko DirectContext " +
                    "(backend=${resolveActiveRendererBackendId()}) controllerId=$controllerId"
            }
            return
        }
        // Active (visible) session: never hard-invalidate (L2/@gen) — that breaks live glyphs /
        // pinned bitmaps with no rebuild path. Still schedule a **soft** unlocked-only purge so
        // scroll-settle / trimAllDirectContexts are not a no-op under soak (foreground forever).
        if (BasicArkUIViewController.getController(controllerId)?.isActive() == true) {
            val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
            session.scheduleGpuPurgeSoft()
            kLog.i(
                "MEMPROBE:",
                "liveGpuPurge SOFT active session (unlocked only, no invalidate) " +
                    "controllerId=$controllerId",
            ) // MEMPROBE(remove)
            return
        }
        // A full unlocked-resource purge must not free textures Compose still references.
        OhosSkiaDirectContextRegistry.invalidateComposeGpuResourcesBeforePurge(controllerId)
        val session = OhosSkiaDirectContextRegistry.sessionFor(controllerId)
        val mainCtx = session.directContextState.value
        if (mainCtx == null) {
            // Parallel Skia: the DirectContext is render-thread owned and never published to the
            // session. A Main-thread flush/submit deadlocks or stalls input (>8s →
            // APP_INPUT_BLOCK), so only schedule the in-pipeline purge.
            session.scheduleGpuPurge()
            composeMemoryReclaimLog {
                "trimDirectContextGpuCache scheduled in-pipeline purge " +
                    "controllerId=$controllerId eglReady=${session.isEglReady} " +
                    "dcValid=${session.isDirectContextValid} " +
                    "(no Main GL; consume on next flush)"
            }
            return
        }
        // Same predicate as OhosImageMemoryPolicy hide + the ComposeSceneRender.flush drain
        // point: only do in-place GL/DC cleanup when EGL is current on **this** thread;
        // otherwise hand off to the frame-boundary safe point that guards EGL/DC/closed.
        // Fail-open when the hook is unregistered (keep old behavior).
        val eglCurrentHere =
            SelfRenderBackendHooks.isEglCurrentOnCallingThread?.invoke(controllerId)
        if (eglCurrentHere == false) {
            session.scheduleGpuPurge()
            kLog.i(
                "MEMPROBE:",
                "purgeOnEglCurrent DEFER egl not current here controllerId=$controllerId",
            ) // MEMPROBE(remove)
            return
        }
        runCatching {
                val beforeBytes = SkiaMemoryCompat.resourceBytesOrNull(mainCtx)
                // Inactive controller reclaim (not scroll-settle in-pipeline): may syncCpu so
                // unlocked GPU drops before hide returns. Foreground soft path stays async.
                val released =
                    SkiaMemoryCompat.purgeUnlockedOrSqueeze(
                        mainCtx,
                        syncCpu = gpuPurgeSubmitSyncCpu(foregroundInPipeline = false),
                    )
                kLog.i(
                    "MEMPROBE:",
                    "purgeUnlockedOrSqueeze controllerId=$controllerId released=$released " +
                        "before=${SkiaMemoryCompat.formatResourceBytes(beforeBytes)}",
                ) // MEMPROBE(remove)
                composeMemoryReclaimLog {
                    "trimDirectContextGpuCache controllerId=$controllerId " +
                        "released=$released bytes (before=${SkiaMemoryCompat.formatResourceBytes(beforeBytes)})"
                }
            }
            .onFailure {
                kLog.w("OhosComposeMemory:", "trimDirectContextGpuCache failed: ${it.message}")
            }
    }

    /**
     * Proactive GPU pressure probe. Called from
     * [androidx.compose.ui.window.ComposeArkUIViewContainer.onFrameDrawFinished] (present
     * completed, not the draw hot path). If the measured GPU resource bytes are over the soft
     * threshold, marks a pending GPU purge consumed later in-pipeline
     * ([androidx.compose.ui.scene.ComposeSceneRender] flush via
     * [OhosSkiaDirectContextSession.consumePendingGpuPurge]).
     *
     * **Gating:** the probe reads this session's **per-context** bytes and stays inert unless
     * [proactiveGpuBudgetProbeEnabled] is set (and [gpuResourceBytesSoftThreshold] > 0); it is
     * throttled by [gpuResourceProbeIntervalMs], and the purge by [gpuPurgeCooldownMs] with
     * [gpuResourceBytesLowThreshold] hysteresis.
     */
    internal fun maybeScheduleGpuPurgeIfOverBudget(controllerId: String) {
        // Both the probe below and the diagnostic read `DirectContext.getResourceBytes()` /
        // `resourceCacheLimit`, which are skiko-skia externals (see [skikoGraphicsCallable]).
        if (!skikoGraphicsCallable) return
        if (gpuResourceBytesSoftThreshold <= 0L) return
        if (!proactiveGpuBudgetProbeEnabled) return
        val now = currentNanoTime()
        if (now - lastGpuResourceProbeAtNanos < gpuResourceProbeIntervalMs * 1_000_000L) return
        lastGpuResourceProbeAtNanos = now

        val session = OhosSkiaDirectContextRegistry.peekSession(controllerId) ?: return
        if (!session.isDirectContextValid) return
        val ctx = session.resolveDirectContextForGpuProbe() ?: return
        val totalBytes = SkiaMemoryCompat.resourceBytesOrNull(ctx)
        if (totalBytes == null) {
            // Blind: byte soft-threshold cannot arm. Foreground maintenance reclaim
            // ([maybeForegroundMaintenanceGpuReclaim]) covers soak without getResourceBytes.
            if (!gpuBudgetProbeBlindLogged) {
                gpuBudgetProbeBlindLogged = true
                kLog.w(
                    "OhosComposeMemory:",
                    "gpuBudgetProbe bytes blind (no DirectContext.getResourceBytes) " +
                        "controllerId=$controllerId; relying on foregroundMaintenanceGpuReclaim " +
                        "(time/pin gates)",
                )
            }
            return
        }

        if (
            OHOS_GPU_PROBE_API_ENABLED &&
                gpuProbeDiagLoggingEnabled &&
                now - lastGpuResourceProbeLogAtNanos >= 5_000_000_000L
        ) {
            lastGpuResourceProbeLogAtNanos = now
            val softMb = gpuResourceBytesSoftThreshold / (1024L * 1024L)
            val totalMb = totalBytes / (1024L * 1024L)
            val limitMb = ctx.resourceCacheLimit / (1024L * 1024L)
            kLog.d(
                "OhosComposeMemory:",
                "gpuResourceProbe controllerId=$controllerId totalBytes=$totalBytes (${totalMb}MB) " +
                    "resourceCacheLimit=${ctx.resourceCacheLimit} (${limitMb}MB) softThreshold=${softMb}MB " +
                    "purgeEnabled=$gpuPurgeEnabled ${OhosImageCache.diagnosticSummary()} " +
                    OhosNoCopyImageBitmapPins.diagnosticSummary(),
            )
        }

        if (!gpuPurgeEnabled) return

        // Dual-threshold hysteresis: after a purge is scheduled, don't schedule again until bytes
        // fall back to the low-water mark (or hysteresis is disabled).
        if (!gpuPurgeArmed) {
            val lowThreshold = gpuResourceBytesLowThreshold
            if (lowThreshold > 0L && totalBytes > lowThreshold) return
            gpuPurgeArmed = true
        }

        if (totalBytes < gpuResourceBytesSoftThreshold) return

        if (now - lastGpuPurgeScheduleAtNanos < gpuPurgeCooldownMs * 1_000_000L) return
        lastGpuPurgeScheduleAtNanos = now
        gpuPurgeArmed = false

        session.scheduleGpuPurge()
        composeMemoryReclaimLog {
            "proactiveGpuPurge scheduled controllerId=$controllerId totalBytes=$totalBytes " +
                "softThreshold=${gpuResourceBytesSoftThreshold} " +
                "lowThreshold=${gpuResourceBytesLowThreshold}"
        }
    }

    /**
     * Called when a scroll gesture settles (fling end or drag stop). Schedules **soft** unlocked
     * GPU purges across sessions (including active): no invalidate / `@gen` bump, so Compose-pinned
     * textures stay; scratch / unlocked cache can drop. Throttled to avoid purge/recreate jitter.
     *
     * Also trims L2 entries past [OhosImageCache.recentWindowMs] via
     * [OhosImageCache.evictStaleRecent].
     */
    internal fun trimGpuCachesAfterScrollSettle() {
        if (!gpuPurgeEnabled) return
        val now = currentNanoTime()
        if (now - lastScrollSettleGpuPurgeAtNanos < scrollSettleGpuPurgeCooldownMs * 1_000_000L)
            return
        lastScrollSettleGpuPurgeAtNanos = now
        OhosImageCache.evictStaleRecent(now)
        trimAllDirectContexts()
    }

    /**
     * Present-path **foreground maintenance** soft reclaim (keeps the app foregrounded; DevEco GPU_LEAK /
     * gles×4MiB soak). Always on — not a demo/product toggle.
     *
     * Does not require `getResourceBytes`. Time gate and/or pin-count gate → L2 stale trim + soft
     * unlocked purge on this controller's session.
     */
    internal fun maybeForegroundMaintenanceGpuReclaim(controllerId: String) {
        if (!OhosImageMemoryPolicy.proactiveReclaimActive()) return
        if (!gpuPurgeEnabled) return
        if (!skikoGraphicsCallable) return
        if (controllerId.isBlank()) return

        val now = currentNanoTime()
        // Cheap cadence: do not evaluate pins every frame. Independent of budget-probe timestamp.
        if (now - lastForegroundMaintenanceProbeAtNanos < gpuResourceProbeIntervalMs * 1_000_000L) {
            return
        }
        lastForegroundMaintenanceProbeAtNanos = now

        val pins = OhosNoCopyImageBitmapPins.pinnedBitmapCount()
        val intervalNs =
            foregroundMaintenanceGpuReclaimIntervalMs.coerceAtLeast(1L) * 1_000_000L
        val pinMinNs =
            foregroundMaintenanceGpuReclaimPinMinIntervalMs.coerceAtLeast(1L) * 1_000_000L
        // First observe: arm the timer without reclaiming (unless pin gate already trips).
        if (lastForegroundMaintenanceReclaimAtNanos == 0L) {
            lastForegroundMaintenanceReclaimAtNanos = now
        }
        val elapsed = now - lastForegroundMaintenanceReclaimAtNanos
        val timeDue = elapsed >= intervalNs
        val pinsDue =
            pins >= foregroundMaintenanceGpuReclaimPinThreshold && elapsed >= pinMinNs
        if (!timeDue && !pinsDue) return
        if (now - lastGpuPurgeScheduleAtNanos < gpuPurgeCooldownMs * 1_000_000L) return

        val session = OhosSkiaDirectContextRegistry.peekSession(controllerId) ?: return
        if (!session.isDirectContextValid) return

        lastForegroundMaintenanceReclaimAtNanos = now
        lastGpuPurgeScheduleAtNanos = now

        OhosImageCache.evictStaleRecent(now)
        session.scheduleGpuPurgeSoft()
        val reason =
            when {
                pinsDue && timeDue -> "time+pins"
                pinsDue -> "pins"
                else -> "time"
            }
        composeMemoryReclaimLog {
            "foregroundMaintenanceGpuReclaim reason=$reason pinBitmaps=$pins " +
                "intervalMs=$foregroundMaintenanceGpuReclaimIntervalMs " +
                "pinThreshold=$foregroundMaintenanceGpuReclaimPinThreshold " +
                "controllerId=$controllerId"
        }
    }
}
