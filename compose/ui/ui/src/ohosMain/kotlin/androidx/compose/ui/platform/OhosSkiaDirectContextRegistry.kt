/*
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

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.AtomicReference
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosOffscreenGlobalCache
import androidx.compose.ui.internal.identityHashCode
import androidx.compose.ui.res.OhosImageCache
import androidx.compose.ui.res.OhosSessionBoundImageReloadScheduler
import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import org.jetbrains.skia.DirectContext
import org.jetbrains.skiko.currentNanoTime

/**
 * Per-controller Skia [DirectContext] session: EGL readiness, generation, and reactive state
 * for [androidx.compose.ui.platform.LocalOhosSkiaDirectContext].
 */
internal class OhosSkiaDirectContextSession(
    val controllerId: String,
) {
    private data class GpuSessionSnapshot(
        val lifecycleEpoch: Int = 0,
        val generation: Int = 0,
        val directContextReady: Boolean = false,
        val eglReady: Boolean = false,
        val cacheInvalidationVersion: Int = 0,
        /**
         * Bumped on every DirectContext create (serial or parallel). Survives parallel mode where
         * [directContextState] stays null so Main can still detect destroy→recreate.
         */
        val contextCreationSequence: Int = 0,
    )

    internal val directContextState = mutableStateOf<DirectContext?>(null)
    /**
     * Parallel Skia keeps [directContextState] null (CompositionLocal must not expose the
     * render-thread GL owner). Probe / soft-threshold / purge still need the live context —
     * held here without feeding [ProvideSkiaCompositionLocals].
     */
    @Volatile
    internal var renderDirectContext: DirectContext? = null

    internal val generationState = mutableStateOf(0)
    /** Bumped when GPU text caches are cleared so [LocalFontFamilyResolver] remeasures in the same frame. */
    internal val textLayoutRefreshEpochState = mutableStateOf(0)
    internal val eglReadyState = mutableStateOf(false)

    /**
     * Dedicated GL-owner dispatcher of the parallel render thread while it is alive.
     * Set by [androidx.compose.ui.platform.SkiaParallelRenderDispatcher] when the render scope is
     * created and cleared before that dispatcher is closed, so a DMA hop can no longer be scheduled
     * onto a dead owner (K/N MultiWorker schedule-after-close aborts the process).
     */
    @Volatile
    internal var glOwnerDispatcher: CoroutineDispatcher? = null

    /**
     * Stays true after [glOwnerDispatcher] is cleared on parallel close so DMA import must **not**
     * silently fall back to Main (Main is not the creator EGL owner for the parallel render thread).
     */
    @Volatile
    internal var dedicatedGlOwnerPublished: Boolean = false

    private val gpuSnapshot = AtomicReference(GpuSessionSnapshot())
    private var appliedLifecycleEpoch = 0
    private var appliedGeneration = 0
    private var appliedCacheInvalidationVersion = 0
    /** Dedupes [SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh] per generation bump. */
    @Volatile private var lastCompositionRefreshGeneration = -1
    /**
     * Set when generation bumps while the controller is inactive (hide cleanup). Consumed on the
     * next [markCompositionRefreshIfNeeded] so [onSurfaceShow] still refreshes text caches.
     */
    @Volatile private var pendingCompositionRefresh = false
    /**
     * Monotonic nanos recorded the moment EGL transitions to not-ready (controller hidden).
     * Reset to -1 when EGL becomes ready again. Used by [isWithinInactiveWindow] to bound
     * how long a peer session can defer the active controller's composition refresh.
     */
    @Volatile private var inactiveAtNanos: Long = -1L
    /**
     * Set by [blockEglRecoverUntilSurfaceShow] (native hide) so an in-flight parallel frame that
     * already `prepareDraw`'d cannot call [markEglReadyFromParallelRenderThread] and undo the
     * hide gate before native `InvalidateEglSurface` — that race SEGVs in `DirectContext.flush`.
     * Cleared on surface show when native EGL is ready again.
     */
    @Volatile private var eglRecoverBlockedUntilShow: Boolean = false

    /**
     * Set by [scheduleGpuPurge] / [scheduleGpuPurgeSoft]; consumed on the GL-owning path.
     * Hard = invalidate Compose GPU refs then purgeUnlocked; Soft = purgeUnlocked only (safe while
     * the session stays active / visible — scroll-settle / budget probe).
     */
    @Volatile private var pendingGpuPurgeHard = false
    @Volatile private var pendingGpuPurgeSoft = false

    /**
     * DirectContext identity at the last composition refresh. -1 when this session has not refreshed
     * yet. Diagnostic / serial-path complement to [lastRefreshContextCreationSequence].
     */
    @Volatile private var lastRefreshContextIdentity: Int = -1

    /**
     * [GpuSessionSnapshot.contextCreationSequence] recorded at the last composition refresh.
     * -1 when this session has not refreshed yet (first live context is not a recreation).
     */
    @Volatile private var lastRefreshContextCreationSequence: Int = -1

    /**
     * Set when Main publishes a non-null DirectContext that differs from [lastRefreshContextIdentity]
     * (serial Skia). Parallel Skia never publishes into [directContextState]; recreation there is
     * detected via [lastRefreshContextCreationSequence] vs the render-thread creation sequence.
     */
    @Volatile private var contextRepublishedSinceRefresh = false

    val isEglReady: Boolean get() = gpuSnapshot.get().eglReady

    val isDirectContextValid: Boolean
        get() = gpuSnapshot.get().let { it.eglReady && it.directContextReady }

    /** Current create-epoch; test / diagnostics. */
    internal fun contextCreationSequence(): Int = gpuSnapshot.get().contextCreationSequence

    /**
     * True when a **live** DirectContext was (re)published since the last composition refresh.
     *
     * Distinguishes:
     * - **First create:** [lastRefreshContextCreationSequence] still -1 → false (image_only OK).
     * - **Temporarily not ready:** [isDirectContextValid] false → false (caller must defer; do not
     *   force `full_text_image` / FontMgr on the hole before `ensureSurface`).
     * - **Destroy → recreate:** creation sequence advanced while a prior refresh recorded an older
     *   sequence → true (`full_text_image`). Works when parallel Skia keeps [directContextState]
     *   null and only [renderDirectContext] holds the new object.
     *
     * Prefer [captureDirectContextRefreshSnapshot] + [recordRefreshContextIdentity] with that
     * same snapshot when deciding soft vs full refresh — a parallel create between two separate
     * reads must not advance [lastRefreshContextCreationSequence] past the classified sequence.
     */
    internal fun directContextRecreatedSinceLastRefresh(): Boolean =
        captureDirectContextRefreshSnapshot().contextRecreated

    /**
     * Single-read classify + bookkeeping payload for composition refresh.
     *
     * Capture once, branch on [DirectContextRefreshSnapshot.contextRecreated], then pass the
     * **same** instance to [recordRefreshContextIdentity]. Re-reading [gpuSnapshot] at record time
     * would let a parallel recreate publish a newer creation sequence and mark it "already
     * refreshed" without ever running `full_text_image`.
     */
    internal fun captureDirectContextRefreshSnapshot(): DirectContextRefreshSnapshot {
        val snapshot = gpuSnapshot.get()
        val live = directContextState.value ?: renderDirectContext
        val identity = if (live != null) identityHashCode(live) else -1
        val valid = snapshot.eglReady && snapshot.directContextReady
        val recreated = when {
            !valid -> false
            contextRepublishedSinceRefresh -> true
            else -> isDirectContextCreationRecreated(
                creationSequence = snapshot.contextCreationSequence,
                lastRefreshCreationSequence = lastRefreshContextCreationSequence,
            )
        }
        return DirectContextRefreshSnapshot(
            contextRecreated = recreated,
            creationSequence = snapshot.contextCreationSequence,
            contextIdentity = identity,
        )
    }

    /**
     * Record create-epoch (+ optional Main/render DC identity) after a composition refresh.
     *
     * [snapshot] must be the value from [captureDirectContextRefreshSnapshot] used for the soft /
     * full branch — do not re-sample live GPU state here.
     */
    internal fun recordRefreshContextIdentity(snapshot: DirectContextRefreshSnapshot) {
        lastRefreshContextIdentity = snapshot.contextIdentity
        lastRefreshContextCreationSequence = snapshot.creationSequence
        contextRepublishedSinceRefresh = false
    }

    /**
     * Test helper: advance creation sequence / readiness without a Skia [DirectContext]
     * (mirrors parallel Skia keeping [directContextState] null).
     */
    internal fun testingSetGpuCreationState(
        creationSequence: Int,
        eglReady: Boolean = true,
        directContextReady: Boolean = true,
    ) {
        updateGpuSnapshot { current ->
            current.copy(
                lifecycleEpoch = current.lifecycleEpoch + 1,
                contextCreationSequence = creationSequence,
                eglReady = eglReady,
                directContextReady = directContextReady,
            )
        }
    }

    fun markEglReady(ready: Boolean, bumpGeneration: Boolean = true) {
        val snapshot = recordEglReadyTransition(ready, bumpGeneration) ?: return
        if (!ready) {
            inactiveAtNanos = currentNanoTime()
        } else {
            inactiveAtNanos = -1L
            eglRecoverBlockedUntilShow = false
        }
        applyGpuSnapshotOnMain(snapshot, directContextState.value)
        if (ready) {
            OhosSkiaDirectContextRegistry.clearImageCacheForInactiveSessions()
            LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
            // Wake SessionBound draws that skipped while EGL was down; a static frame would otherwise
            // keep showing the stale texture until something scrolls.
            OhosSessionBoundImageReloadScheduler.onEglBecameReady(controllerId)
            BasicArkUIViewController.getController(controllerId)?.takeIf { it.isActive() }?.invalidate()
        }
    }

    /** Hide path: force session off and block parallel-thread eglReady resurrection until show. */
    fun blockEglRecoverUntilSurfaceShow() {
        eglRecoverBlockedUntilShow = true
        markEglReady(ready = false, bumpGeneration = false)
    }

    fun allowEglRecoverAfterSurfaceShow() {
        eglRecoverBlockedUntilShow = false
    }

    /**
     * Publishes EGL recovery established by parallel `prepareDraw()` without mutating Compose state
     * from the render thread. The atomic snapshot is visible to the following picture replay;
     * observable state and cache cleanup are applied on the main dispatcher.
     */
    internal fun markEglReadyFromParallelRenderThread(): Boolean {
        if (eglRecoverBlockedUntilShow) {
            kLog.d("CMP.SkiaParallel.EglReadyRecoverBlocked", "controller=$controllerId")
            return false
        }
        val snapshot = recordEglReadyTransition(ready = true, bumpGeneration = false) ?: return false
        inactiveAtNanos = -1L
        dispatchSkiaParallelGpuSnapshot(
            snapshot = snapshot,
            clearInactiveImageCaches = true,
        )
        return true
    }

    /**
     * Returns true when this session became inactive (EGL not-ready) within the last [windowMs]
     * milliseconds. Used by [OhosSkiaDirectContextRegistry.shouldDeferCompositionRefreshForPeerTeardown]
     * to ensure that a hidden peer whose `disposeControllerSession` is never called cannot block
     * the active peer's GPU/text cache refresh indefinitely.
     */
    internal fun isWithinInactiveWindow(windowMs: Long = OhosSkiaDirectContextRegistry.PEER_DEFER_WINDOW_MS): Boolean {
        val t = inactiveAtNanos
        return t >= 0L && (currentNanoTime() - t) < windowMs * 1_000_000L
    }

    fun currentGeneration(): Int = gpuSnapshot.get().generation

    /**
     * Returns true once per generation value so image refresh + invalidate are not repeated from
     * SideEffect, [onDirectContextGenerationChanged], and [onSurfaceShow] in the same bump.
     *
     * This is image bookkeeping only: the text-layout refresh epoch is bumped by
     * [bumpTextLayoutRefreshEpoch] from the refreshes that actually invalidate text/font caches.
     */
    internal fun markPendingCompositionRefresh() {
        pendingCompositionRefresh = true
    }

    internal fun hasPendingCompositionRefresh(): Boolean = pendingCompositionRefresh

    internal fun markCompositionRefreshIfNeeded(): Boolean {
        val generation = currentGeneration()
        if (!pendingCompositionRefresh && lastCompositionRefreshGeneration == generation) {
            return false
        }
        pendingCompositionRefresh = false
        lastCompositionRefreshGeneration = generation
        return true
    }

    /** System font-weight scale changed; remeasure text without clearing global Skia caches. */
    internal fun notifyFontWeightConfigurationChanged() {
        bumpTextLayoutRefreshEpoch()
    }

    /**
     * Signals that text/font caches were invalidated (full text+image refresh) so the composition
     * rebuilds its font family resolver.
     *
     * Callers must NOT bump this for image-only refreshes: the resolver is recreated with a fresh
     * `FontCache`/`FontCollection` (`createFontFamilyResolver()`), which drops every resolved
     * typeface and makes text remeasure asynchronously — with an alive DirectContext that renders
     * glyph-less/smeared text on screen until the page is re-entered.
     *
     * Coalesced (~100ms): full_text_image bump + Critical [OhosTextSkiaReloadScheduler] refresh
     * would otherwise create two FontMgrs in the same reclaim.
     */
    internal fun bumpTextLayoutRefreshEpoch() {
        val now = currentNanoTime()
        val last = lastTextLayoutEpochBumpNanos
        if (last != 0L && now - last < TEXT_LAYOUT_EPOCH_COALESCE_NANOS) {
            return
        }
        lastTextLayoutEpochBumpNanos = now
        textLayoutRefreshEpochState.value++
    }

    private var lastTextLayoutEpochBumpNanos = 0L

    /** Coalesce full_text_image + Critical TextSkiaReload bumps in one reclaim (~6 frames). */
    private val TEXT_LAYOUT_EPOCH_COALESCE_NANOS = 100_000_000L

    fun onDirectContextCreated(context: DirectContext) {
        renderDirectContext = context
        val snapshot = recordDirectContextCreated()
        applyGpuSnapshotOnMain(snapshot, context)
    }

    internal fun onSkiaParallelDirectContextCreated(context: DirectContext) {
        // Do not publish into directContextState (Main CompositionLocal); probe uses renderDirectContext.
        renderDirectContext = context
        dispatchSkiaParallelGpuSnapshot(recordDirectContextCreated())
    }

    fun onDirectContextDisposed(bumpGeneration: Boolean = true) {
        val disposedContext = directContextState.value ?: renderDirectContext
        renderDirectContext = null
        val snapshot = recordDirectContextDisposed(bumpGeneration)
        applyGpuSnapshotOnMain(snapshot, null, disposedContext?.let(::identityHashCode))
    }

    internal fun onSkiaParallelDirectContextDisposed(
        bumpGeneration: Boolean,
        contextIdentity: Int,
    ) {
        renderDirectContext = null
        dispatchSkiaParallelGpuSnapshot(
            snapshot = recordDirectContextDisposed(bumpGeneration),
            orphanContextIdentity = contextIdentity,
        )
    }

    /** Shared EGL display: inactive instance teardown can invalidate active peers' GPU textures. */
    internal fun markPeerGpuTeardownPending() {
        markPendingCompositionRefresh()
    }

    /** Prefer composition Local context; fall back to parallel render-owned context. */
    internal fun resolveDirectContextOrNull(): DirectContext? =
        directContextState.value ?: renderDirectContext

    /**
     * Requests a **hard** unlocked-GPU purge (invalidate Compose GPU refs, then purgeUnlocked),
     * consumed later on the GL-owning path — never on Main (APP_INPUT_BLOCK risk).
     */
    fun scheduleGpuPurge() {
        pendingGpuPurgeHard = true
    }

    /**
     * Requests a **soft** unlocked-only purge (no invalidate / no `@gen` bump). Safe for active
     * sessions; locked textures stay; scratch / unlocked cache can drop.
     */
    fun scheduleGpuPurgeSoft() {
        pendingGpuPurgeSoft = true
    }

    /**
     * Consumes a pending GPU purge request. Hard wins over soft when both are set.
     * @return `null` if none; otherwise whether to invalidate before purgeUnlocked.
     */
    fun consumePendingGpuPurge(): Boolean? {
        if (pendingGpuPurgeHard) {
            pendingGpuPurgeHard = false
            pendingGpuPurgeSoft = false
            return true
        }
        if (pendingGpuPurgeSoft) {
            pendingGpuPurgeSoft = false
            return false
        }
        return null
    }

    /**
     * L2 clear only — no `@gen` bump.
     *
     * Route / Nav settle uses this while the destination stays composed: session-bound bitmaps
     * (e.g. home icons under a NavHost) keep drawing; leaving-route entries are dropped from L2 via
     * painter dispose. Bumping `@gen` here would force a mass async reload flash.
     */
    fun clearImageCacheKeepGeneration() {
        OhosImageCache.clearForController(controllerId)
    }

    /**
     * Clears L2 for this controller and bumps `@gen` without changing [isEglReady].
     * Use when GPU textures may be stale (Hide / peer teardown) and session-bound bitmaps must
     * recover via reload — not for ordinary forward/back Nav while the surface stays live.
     */
    fun invalidateImageCacheSession() {
        OhosImageCache.clearForController(controllerId)
        // One hide stacks several purge entry points (purgeUnlockedAndDrainOnOwnerThread,
        // abandonGpuResourcesLostContext, memory-trim, peer teardown). Each @gen bump forces
        // session-bound bitmaps through an async reload, so coalesce bumps to the first one in
        // the window. L2 clear still runs every time (idempotent, cheap). A very fast hide→show
        // still goes through recordDirectContextCreated (+1 epoch), so invalidation is not
        // missed. Worst case under concurrency is one extra bump; no atomics needed.
        val now = currentNanoTime()
        val last = lastInvalidateNanos
        if (last != 0L && now - last < INVALIDATE_COALESCE_WINDOW_NANOS) {
            return
        }
        lastInvalidateNanos = now
        val snapshot = updateGpuSnapshot { current ->
            current.copy(
                lifecycleEpoch = current.lifecycleEpoch + 1,
                generation = current.generation + 1,
            )
        }
        // Atomic gpuSnapshot is visible immediately for draw-time binding checks; Compose
        // mutableState must publish on Main. Callers include the parallel GL owner
        // (releaseGpuResourcesOnOwnerThread → disposeDirectContext → before-purge invalidate).
        dispatchSkiaParallelGpuSnapshot(
            snapshot = snapshot,
            preserveDirectContext = true,
        )
    }

    /** Coalesce window for @gen bumps across multiple purges in one hide (~6 frames). */
    private val INVALIDATE_COALESCE_WINDOW_NANOS = 100_000_000L

    private var lastInvalidateNanos = 0L

    private fun recordDirectContextCreated(): GpuSessionSnapshot =
        updateGpuSnapshot { current ->
            val nextSequence = current.contextCreationSequence + 1
            current.copy(
                lifecycleEpoch = current.lifecycleEpoch + 1,
                generation = current.generation + 1,
                directContextReady = true,
                contextCreationSequence = if (nextSequence <= 0) 1 else nextSequence,
            )
        }

    private fun recordDirectContextDisposed(bumpGeneration: Boolean): GpuSessionSnapshot =
        updateGpuSnapshot { current ->
            current.copy(
                lifecycleEpoch = current.lifecycleEpoch + 1,
                generation = current.generation + if (bumpGeneration) 1 else 0,
                directContextReady = false,
                cacheInvalidationVersion = current.cacheInvalidationVersion + 1,
            )
        }

    private fun recordEglReadyTransition(
        ready: Boolean,
        bumpGeneration: Boolean,
    ): GpuSessionSnapshot? {
        while (true) {
            val current = gpuSnapshot.get()
            if (current.eglReady == ready) return null
            val updated = current.copy(
                lifecycleEpoch = current.lifecycleEpoch + 1,
                generation = current.generation + if (!ready && bumpGeneration) 1 else 0,
                eglReady = ready,
                cacheInvalidationVersion =
                    current.cacheInvalidationVersion + if (!ready) 1 else 0,
            )
            if (gpuSnapshot.compareAndSet(current, updated)) return updated
        }
    }

    private inline fun updateGpuSnapshot(
        transform: (GpuSessionSnapshot) -> GpuSessionSnapshot,
    ): GpuSessionSnapshot {
        while (true) {
            val current = gpuSnapshot.get()
            val updated = transform(current)
            if (gpuSnapshot.compareAndSet(current, updated)) return updated
        }
    }

    private fun dispatchSkiaParallelGpuSnapshot(
        snapshot: GpuSessionSnapshot,
        orphanContextIdentity: Int? = null,
        clearInactiveImageCaches: Boolean = false,
        /**
         * When true, keep [directContextState] as-is (generation / eglReady-only publishes such as
         * [invalidateImageCacheSession]). Parallel create/dispose paths pass false and publish
         * `null` so CompositionLocal never exposes the render-thread GL owner.
         */
        preserveDirectContext: Boolean = false,
    ) {
        MainDispatcherFactory.getDispatcher().dispatch(
            EmptyCoroutineContext,
            Runnable {
                val context = if (preserveDirectContext) directContextState.value else null
                applyGpuSnapshotOnMain(snapshot, context, orphanContextIdentity)
                if (clearInactiveImageCaches) {
                    OhosSkiaDirectContextRegistry.clearImageCacheForInactiveSessions()
                    LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
                    // Parallel EGL recover: SessionBound may have skipped draws while eglReady=false.
                    OhosSessionBoundImageReloadScheduler.onEglBecameReady(controllerId)
                    BasicArkUIViewController.getController(controllerId)
                        ?.takeIf { it.isActive() }
                        ?.invalidate()
                }
            },
        )
    }

    private fun applyGpuSnapshotOnMain(
        snapshot: GpuSessionSnapshot,
        directContext: DirectContext?,
        orphanContextIdentity: Int? = null,
    ) {
        // Identity cleanup is idempotent and must survive stale events or session removal.
        orphanContextIdentity?.let(OhosImageCache::clearForOrphanContextIdentity)
        if (!OhosSkiaDirectContextRegistry.isCurrentSession(controllerId, this)) return
        if (snapshot.lifecycleEpoch != gpuSnapshot.get().lifecycleEpoch) return
        if (snapshot.lifecycleEpoch <= appliedLifecycleEpoch) return

        appliedLifecycleEpoch = snapshot.lifecycleEpoch
        // A publish that follows a refresh with a different context means the cleared GPU caches
        // belonged to a dead context → the next refresh must go full. First publish is not one.
        if (
            directContext != null &&
            lastRefreshContextIdentity != -1 &&
            identityHashCode(directContext) != lastRefreshContextIdentity
        ) {
            contextRepublishedSinceRefresh = true
        }
        directContextState.value = directContext
        eglReadyState.value = snapshot.eglReady
        generationState.value = snapshot.generation

        val previousGeneration = appliedGeneration
        appliedGeneration = snapshot.generation
        if (previousGeneration != snapshot.generation) {
            SelfRenderBackendHooks.onDirectContextGenerationChanged?.invoke(
                controllerId,
                previousGeneration,
                snapshot.generation,
            )
        }

        if (snapshot.cacheInvalidationVersion > appliedCacheInvalidationVersion) {
            appliedCacheInvalidationVersion = snapshot.cacheInvalidationVersion
            OhosImageCache.clearForController(controllerId)
        }
    }
}

/**
 * Values captured once for soft/`full_text_image` selection and the matching
 * [OhosSkiaDirectContextSession.recordRefreshContextIdentity] write.
 */
internal data class DirectContextRefreshSnapshot(
    val contextRecreated: Boolean,
    val creationSequence: Int,
    val contextIdentity: Int,
)

/**
 * Pure recreate probe for composition-refresh tier selection.
 *
 * @param lastRefreshCreationSequence -1 means no refresh has run yet on this session.
 */
internal fun isDirectContextCreationRecreated(
    creationSequence: Int,
    lastRefreshCreationSequence: Int,
): Boolean {
    if (lastRefreshCreationSequence < 0) return false
    return creationSequence != lastRefreshCreationSequence
}

/**
 * Keyed registry of Skia [DirectContext] sessions, one per [controllerId] / render instance.
 *
 * Used by [androidx.compose.ui.scene.ComposeSceneRender], [ComposeArkUIViewContainer],
 * [androidx.compose.ui.res.loadImageBitmap], and [androidx.compose.ui.graphics.SkiaNativeImageDecoder].
 */
internal object OhosSkiaDirectContextRegistry {
    /**
     * Maximum time a hidden peer session can block the active peer's composition refresh defer.
     * Set to 3 000 ms (2 s hide-cleanup delay + 1 s margin) so normal teardown is never
     * impacted, but a stuck/undisposed peer self-heals.
     */
    internal const val PEER_DEFER_WINDOW_MS = 3_000L

    private val sessions = mutableMapOf<String, OhosSkiaDirectContextSession>()
    private val importSessionFactories = mutableMapOf<String, () -> OhosGlImportSession>()
    private val lock = platformLockObject()

    fun sessionFor(controllerId: String): OhosSkiaDirectContextSession = synchronized(lock) {
        sessions.getOrPut(controllerId) { OhosSkiaDirectContextSession(controllerId) }
    }

    /** Read-only lookup; does not create sessions (draw / validation hot path). */
    fun peekSession(controllerId: String): OhosSkiaDirectContextSession? = synchronized(lock) {
        sessions[controllerId]
    }

    internal fun isCurrentSession(
        controllerId: String,
        session: OhosSkiaDirectContextSession,
    ): Boolean = synchronized(lock) {
        sessions[controllerId] === session
    }

    /** Lock-free draw-time binding check backed by the session's atomic GPU snapshot. */
    fun isSessionBindingValidForDraw(controllerId: String, expectedGeneration: Int): Boolean {
        val session = peekSession(controllerId) ?: return false
        if (!session.isEglReady) return false
        if (session.currentGeneration() != expectedGeneration) return false
        return session.isDirectContextValid
    }

    fun removeSession(controllerId: String) {
        synchronized(lock) {
            sessions.remove(controllerId)
        }
        OhosImageCache.clearForController(controllerId)
    }

    fun findControllerIdForContext(context: DirectContext): String? = synchronized(lock) {
        sessions.entries.firstOrNull { it.value.directContextState.value === context }?.key
    }

    fun sessionForContext(context: DirectContext): OhosSkiaDirectContextSession? {
        val controllerId = findControllerIdForContext(context) ?: return null
        return sessionFor(controllerId)
    }

    /**
     * Prefer the registry owner of [directContext] over [callerControllerId].
     * Callers (Demo / Coil) may still pass legacy ids like `Compose_Main` while the active
     * Skia surface uses auto-allocated `Compose_0`.
     */
    fun resolveGlSessionControllerId(
        directContext: DirectContext,
        callerControllerId: String?,
    ): String? = findControllerIdForContext(directContext) ?: callerControllerId

    internal fun registerImportSessionFactory(
        controllerId: String,
        factory: () -> OhosGlImportSession,
    ) {
        synchronized(lock) {
            importSessionFactories[controllerId] = factory
        }
    }

    internal fun unregisterImportSessionFactory(controllerId: String) {
        synchronized(lock) {
            importSessionFactories.remove(controllerId)
        }
    }

    internal fun glImportSessionFor(
        directContext: DirectContext,
        callerControllerId: String?,
    ): OhosGlImportSession? {
        val controllerId = resolveGlSessionControllerId(directContext, callerControllerId) ?: return null
        return synchronized(lock) {
            importSessionFactories[controllerId]?.invoke()
        }
    }

    /**
     * K/N closeable dispatcher / MultiWorker schedule after `close()` surfaces as
     * IllegalStateException (or process abort if unchecked). Shared by the DMA GL-owner hop and the
     * parallel `warmEglOnRenderThread` hop.
     */
    internal fun isClosedOwnerScheduleFailure(t: Throwable): Boolean {
        val msg = t.message.orEmpty()
        return msg.contains("was closed") ||
            msg.contains("attempted to schedule") ||
            msg.contains("MultiWorkerDispatcher")
    }

    /**
     * Run [block] on the GL-owner thread with a [DirectContext] that is ready for DMA import.
     *
     * Parallel: hops to the published render dispatcher and uses its import session
     * ([OhosGlImportSession.ensureReadyForImport]); serial: Main is the GL owner and the published
     * [OhosSkiaDirectContextSession.directContextState] is used.
     *
     * Returns `null` when the owner is gone or the context is unavailable — callers must treat that
     * as "not drained" instead of assuming the Main thread can take over: after a dedicated parallel
     * owner was published, Main is not the creator EGL context.
     */
    /**
     * Fallback for display-wide `EGLImage` / `OhosSurfaceBuffer` release queue drains when the
     * creator [controllerId] already tore down its EGL context. `EGLImage` is scoped to the shared
     * `EGLDisplay`, so any live sibling session on the same display can make its context current and
     * run `DrainOhosReleaseQueueOnCurrentGLThread`.
     */
    internal suspend fun <T> withAnyLiveGlOwnerForDrain(
        excludeControllerId: String,
        block: suspend (DirectContext) -> T,
    ): T? {
        val candidateIds =
            synchronized(lock) {
                sessions.entries
                    .filter { (id, session) ->
                        id != excludeControllerId &&
                            session.resolveDirectContextOrNull() != null
                    }
                    .map { it.key }
            }
        for (candidateId in candidateIds) {
            val result = withGlOwnerForDmaImport(candidateId, block = block)
            if (result != null) return result
        }
        return null
    }

    suspend fun <T> withGlOwnerForDmaImport(
        controllerId: String,
        preferredDirectContext: DirectContext? = null,
        block: suspend (DirectContext) -> T,
    ): T? {
        if (controllerId.isBlank()) {
            val dc = preferredDirectContext ?: return null
            return block(dc)
        }
        val session = peekSession(controllerId)
        val dedicated = session?.glOwnerDispatcher
        val dispatcher = when {
            dedicated != null -> dedicated
            session?.dedicatedGlOwnerPublished == true -> {
                kLog.d(
                    "OhosComposeMemory:",
                    "withGlOwnerForDmaImport refuse Main fallback after parallel GL owner " +
                        "released controllerId=$controllerId",
                )
                return null
            }
            else -> MainDispatcherFactory.getDispatcher()
        }
        return try {
            kotlinx.coroutines.withContext(dispatcher) {
                // Re-check after the hop: the dispatcher may have been closed/replaced mid-flight.
                if (session != null &&
                    session.glOwnerDispatcher != null &&
                    session.glOwnerDispatcher !== dispatcher
                ) {
                    kLog.d(
                        "OhosComposeMemory:",
                        "withGlOwnerForDmaImport dispatcher replaced controllerId=$controllerId",
                    )
                    return@withContext null
                }
                if (session != null &&
                    session.glOwnerDispatcher == null &&
                    dispatcher !== MainDispatcherFactory.getDispatcher()
                ) {
                    kLog.d(
                        "OhosComposeMemory:",
                        "withGlOwnerForDmaImport dispatcher closed controllerId=$controllerId",
                    )
                    return@withContext null
                }
                val factory = synchronized(lock) { importSessionFactories[controllerId] }
                if (factory != null) {
                    val importSession = factory.invoke()
                    // Drain/purge variant: hide-phase drains run after releaseEGL, so they need the
                    // teardown bind instead of the strict frame-time prepareDraw gate.
                    if (!importSession.ensureReadyForDrain()) {
                        kLog.d(
                            "OhosComposeMemory:",
                            "withGlOwnerForDmaImport ensureReady failed controllerId=$controllerId",
                        )
                        return@withContext null
                    }
                    return@withContext block(importSession.directContext)
                }
                val dc = preferredDirectContext ?: session?.directContextState?.value ?: session?.renderDirectContext
                if (dc == null) {
                    kLog.d(
                        "OhosComposeMemory:",
                        "withGlOwnerForDmaImport no DirectContext controllerId=$controllerId",
                    )
                    return@withContext null
                }
                block(dc)
            }
        } catch (e: IllegalStateException) {
            if (isClosedOwnerScheduleFailure(e)) {
                kLog.d(
                    "OhosComposeMemory:",
                    "withGlOwnerForDmaImport skipped closed dispatcher controllerId=$controllerId " +
                        "msg=${e.message}",
                )
                null
            } else {
                throw e
            }
        }
    }

    fun registeredControllerIds(): List<String> = synchronized(lock) {
        sessions.keys.toList()
    }

    /**
     * True while another registered controller is hidden but not yet disposed (multi-instance page
     * pop). Defer GPU composition refresh on the active peer until teardown completes so L2/text
     * caches are not cleared while ArkTS provider / EGL pipeline is still winding down.
     */
    internal fun shouldDeferCompositionRefreshForPeerTeardown(controllerId: String): Boolean {
        return registeredControllerIds().any { peerId ->
            if (peerId == controllerId) return@any false
            val peer = BasicArkUIViewController.getController(peerId) ?: return@any false
            // Defer only while the peer is within the expected teardown window. Once the
            // window expires the active controller's refresh must proceed regardless, so a
            // hidden peer that is never disposed cannot stall caches indefinitely.
            !peer.isActive() && sessionFor(peerId).isWithinInactiveWindow()
        }
    }

    /** Re-arm frame pump on active controllers holding a deferred composition refresh. */
    internal fun invalidateActiveControllersWithPendingCompositionRefresh(
        excludingControllerId: String,
    ) {
        for (id in registeredControllerIds()) {
            if (id == excludingControllerId) continue
            val controller = BasicArkUIViewController.getController(id) ?: continue
            if (!controller.isActive()) continue
            if (!sessionFor(id).hasPendingCompositionRefresh()) continue
            controller.invalidate()
        }
    }

    /**
     * Clears L2 GPU cache for sessions that are not in an active EGL/DirectContext window.
     * EGL hide ([markEglReady] false) already clears L2 and bumps `@gen` for the active controller.
     * In-app route leave while EGL stays ready relies on session-bound bitmap reload; proactive
     * L2 invalidate on route dispose ships on the automem follow-up branch.
     */
    fun clearImageCacheForInactiveSessions() {
        synchronized(lock) {
            sessions.values.forEach { session ->
                if (!session.isEglReady || !session.isDirectContextValid) {
                    OhosImageCache.clearForController(session.controllerId)
                }
            }
        }
    }

    /** Snapshot of every registered session, keyed by controller id. */
    fun allSessions(): Map<String, OhosSkiaDirectContextSession> = synchronized(lock) {
        sessions.toMap()
    }

    /** Schedules an unlocked-GPU purge on every session that still owns a live EGL/DirectContext. */
    fun scheduleGpuPurgeForActiveSessions() {
        allSessions().values.forEach { session ->
            if (session.isEglReady && session.isDirectContextValid) {
                session.scheduleGpuPurge()
            }
        }
    }

    /**
     * L2 clear only (no `@gen` bump) for one controller.
     * See [OhosSkiaDirectContextSession.clearImageCacheKeepGeneration].
     */
    fun clearImageCacheKeepGeneration(controllerId: String) {
        sessionFor(controllerId).clearImageCacheKeepGeneration()
    }

    /**
     * L2 clear + `@gen` bump for one controller while EGL readiness is unchanged.
     * Gate callers ([OhosImageMemoryPolicy]) so reclaim-off builds stay inert.
     */
    fun invalidateImageCacheSession(controllerId: String) {
        sessionFor(controllerId).invalidateImageCacheSession()
    }

    /**
     * Compose-side invalidation that must run *before* a full unlocked-resource GPU purge: drops
     * this controller's L2 images, and bumps `@gen` **only when the DirectContext was actually
     * replaced** (so session-bound no-copy bitmaps reload instead of drawing stale textures), then
     * clears offscreen snapshots and layer pools.
     */
    fun invalidateComposeGpuResourcesBeforePurge(controllerId: String) {
        val session = sessionFor(controllerId)
        // Bump `@gen` only after the DirectContext was really replaced (same predicate as
        // `contextRecreated=` in the composition-refresh log). During hide/route/settle
        // purge the DirectContext and textures are still alive
        // (`nativeSurfaceHasBeenDestroyed=false`); bumping only blanks on-screen bitmaps and
        // async reload cannot catch the next frame → empty list images. A real recreate
        // already +1s generation in `recordDirectContextCreated` (and pushes a full refresh),
        // so invalidation is not missed.
        val controller = BasicArkUIViewController.getController(controllerId)
        val surfaceDestroyed = (controller as? ComposeArkUIViewContainer)?.nativeSurfaceHasBeenDestroyed == true
        if (
            surfaceDestroyed || session.directContextRecreatedSinceLastRefresh()
        ) {
            invalidateImageCacheSession(controllerId)
        } else {
            session.clearImageCacheKeepGeneration()
        }
        OhosOffscreenGlobalCache.clearSnapshotEntriesIfInstalled()
        LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
    }

    /**
     * After [teardownControllerId] terminates the shared EGL display, reset GPU session on active
     * peers and defer text/image refresh until DirectContext is recreated on the next frame.
     */
    internal fun notifyActivePeersAfterSessionGpuTeardown(teardownControllerId: String) {
        forEachActivePeer(teardownControllerId) { peerId, session, controller ->
            kLog.d(
                "SkiaSession($peerId) peer GPU teardown from $teardownControllerId, " +
                    "resetting GPU session"
            )
            SelfRenderBackendHooks.resetSkiaGpuSessionForPeerTeardown?.invoke(peerId)
            session.markPeerGpuTeardownPending()
            controller.invalidate()
        }
    }

    /**
     * When hide cleanup keeps the shared EGL display, avoid disposing peer DirectContext (black
     * frames on scroll) but still schedule a pre-draw composition refresh to drop stale GPU caches.
     */
    internal fun notifyActivePeersAfterPeerHideCleanupLight(teardownControllerId: String) {
        forEachActivePeer(teardownControllerId) { peerId, session, controller ->
            kLog.d(
                "SkiaSession($peerId) peer hide cleanup light refresh from $teardownControllerId"
            )
            session.markPeerGpuTeardownPending()
            controller.invalidate()
        }
    }

    private inline fun forEachActivePeer(
        teardownControllerId: String,
        action: (peerId: String, session: OhosSkiaDirectContextSession, controller: BasicArkUIViewController) -> Unit,
    ) {
        val peerIds = synchronized(lock) {
            sessions.keys.filter { it != teardownControllerId }.toList()
        }
        for (peerId in peerIds) {
            runCatching {
                val controller = BasicArkUIViewController.getController(peerId) ?: return@runCatching
                if (!controller.isActive()) return@runCatching
                val session = sessionFor(peerId)
                if (!session.isEglReady) return@runCatching
                action(peerId, session, controller)
            }.onFailure { e ->
                kLog.w(
                    "SkiaSession($peerId) forEachActivePeer skipped: ${e.message}"
                )
            }
        }
    }
}
