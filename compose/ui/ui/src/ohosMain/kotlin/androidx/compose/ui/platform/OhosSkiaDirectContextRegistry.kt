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
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.internal.identityHashCode
import androidx.compose.ui.res.OhosImageCache
import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext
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
    )

    internal val directContextState = mutableStateOf<DirectContext?>(null)
    internal val generationState = mutableStateOf(0)
    /** Bumped when GPU text caches are cleared so [LocalFontFamilyResolver] remeasures in the same frame. */
    internal val textLayoutRefreshEpochState = mutableStateOf(0)
    internal val eglReadyState = mutableStateOf(false)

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

    val isEglReady: Boolean get() = gpuSnapshot.get().eglReady

    val isDirectContextValid: Boolean
        get() = gpuSnapshot.get().let { it.eglReady && it.directContextReady }

    fun markEglReady(ready: Boolean, bumpGeneration: Boolean = true) {
        val snapshot = recordEglReadyTransition(ready, bumpGeneration) ?: return
        if (!ready) {
            inactiveAtNanos = currentNanoTime()
        } else {
            inactiveAtNanos = -1L
        }
        applyGpuSnapshotOnMain(snapshot, directContextState.value)
        if (ready) OhosSkiaDirectContextRegistry.clearImageCacheForInactiveSessions()
    }

    /**
     * Publishes EGL recovery established by parallel `prepareDraw()` without mutating Compose state
     * from the render thread. The atomic snapshot is visible to the following picture replay;
     * observable state and cache cleanup are applied on the main dispatcher.
     */
    internal fun markEglReadyFromParallelRenderThread(): Boolean {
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
     * Returns true once per generation value so text/image refresh + invalidate are not repeated
     * from SideEffect, [onDirectContextGenerationChanged], and [onSurfaceShow] in the same bump.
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
        textLayoutRefreshEpochState.value++
        return true
    }

    /** System font-weight scale changed; remeasure text without clearing global Skia caches. */
    internal fun notifyFontWeightConfigurationChanged() {
        textLayoutRefreshEpochState.value++
    }

    fun onDirectContextCreated(context: DirectContext) {
        val snapshot = recordDirectContextCreated()
        applyGpuSnapshotOnMain(snapshot, context)
    }

    internal fun onSkiaParallelDirectContextCreated() {
        dispatchSkiaParallelGpuSnapshot(recordDirectContextCreated())
    }

    fun onDirectContextDisposed(bumpGeneration: Boolean = true) {
        val disposedContext = directContextState.value
        val snapshot = recordDirectContextDisposed(bumpGeneration)
        applyGpuSnapshotOnMain(snapshot, null, disposedContext?.let(::identityHashCode))
    }

    internal fun onSkiaParallelDirectContextDisposed(
        bumpGeneration: Boolean,
        contextIdentity: Int,
    ) {
        dispatchSkiaParallelGpuSnapshot(
            snapshot = recordDirectContextDisposed(bumpGeneration),
            orphanContextIdentity = contextIdentity,
        )
    }

    /** Shared EGL display: inactive instance teardown can invalidate active peers' GPU textures. */
    internal fun markPeerGpuTeardownPending() {
        markPendingCompositionRefresh()
    }

    private fun recordDirectContextCreated(): GpuSessionSnapshot =
        updateGpuSnapshot { current ->
            current.copy(
                lifecycleEpoch = current.lifecycleEpoch + 1,
                generation = current.generation + 1,
                directContextReady = true,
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
    ) {
        MainDispatcherFactory.getDispatcher().dispatch(
            EmptyCoroutineContext,
            Runnable {
                applyGpuSnapshotOnMain(snapshot, null, orphanContextIdentity)
                if (clearInactiveImageCaches) {
                    OhosSkiaDirectContextRegistry.clearImageCacheForInactiveSessions()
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
