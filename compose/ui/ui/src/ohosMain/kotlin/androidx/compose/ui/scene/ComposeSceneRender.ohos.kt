/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

package androidx.compose.ui.scene

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.internal.identityHashCode
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.platform.OhosSkiaMemoryTrim
import androidx.compose.ui.platform.SelfRenderBackendHooks
import androidx.compose.ui.platform.SkiaMemoryCompat
import androidx.compose.ui.platform.composeMemoryReclaimLog
import androidx.compose.ui.platform.directPurgeUnlockedResources
import androidx.compose.ui.platform.gpuPurgeSubmitSyncCpu
import androidx.compose.ui.res.OhosNoCopyImageBitmapPins
import org.jetbrains.skia.BackendRenderTarget
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Graphics
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.PixelGeometry
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.SurfaceColorFormat
import org.jetbrains.skia.SurfaceOrigin
import org.jetbrains.skia.SurfaceProps
import org.jetbrains.skia.drainOhosSurfaceBufferReleases

class ComposeSceneRender(
    private val controllerId: String,
    private val skiaParallelRendering: Boolean = false,
    /**
     * Hide/teardown EGL bind that must **not** go through [BasicArkUIViewController.getController]
     * — Unregister often races ahead of dispose on the owner thread (skip→abandon).
     * The renderer strategy injects the live container's GPU-teardown bind.
     */
    private val bindEglForGpuTeardown: () -> Boolean = { false },
    /** Same Unregister-race rule as [bindEglForGpuTeardown]. */
    private val isEglCurrentOnOwner: () -> Boolean = { false },
    val onDraw: (canvas: Canvas, timestamp: Long) -> Unit,
) {
    private val skiaSession by lazy { OhosSkiaDirectContextRegistry.sessionFor(controllerId) }
    private var directContext: DirectContext? = null
    private var renderTarget: BackendRenderTarget? = null
    private var surface: Surface? = null
    private var surfaceCanvas: Canvas? = null
    private var pictureRecorder: PictureRecorder? = null
    private var renderRect = Rect(0f, 0f, 0f, 0f)
    var width: Int = 0
    var height: Int = 0

    fun setSize(width: Int, height: Int) {
        if (this.width != width || this.height != height) {
            this.width = width
            this.height = height
            this.renderRect = Rect(0f, 0f, width.toFloat(), height.toFloat())
            clearSurface()
            clearRecorder()
        }
    }

    fun resetSurface(clearRecording: Boolean = true) {
        releaseGpuResourcesOnOwnerThread(bumpGeneration = false)
        // Parallel→serial GL handoff must not clearRecording: latchAfterPresent already composed
        // the mixed page; wipe + skipComposePrepare painted empty for one beat (remount lag).
        if (clearRecording) clearRecorder()
    }

    /**
     * Owner-thread unlock purge + DMA drain **without** abandoning [DirectContext].
     * Used on surface hide while EGL can still be bound for teardown via [bindEglForGpuTeardown].
     */
    fun purgeUnlockedAndDrainOnOwnerThread() {
        invalidateComposeGpuResourcesBeforePurge()
        val forceClosed = OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)
        val context = directContext
        if (context == null) {
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            // Ungated: the reclaim log is DCE'd when its gate is off; capture/hilog must still see
            // the hide probe.
            kLog.w(
                "Skia render[$controllerId]: purgeUnlockedAndDrain forceClosed=$forceClosed " +
                    "(noContext)"
            )
            return
        }
        if (context.isClosed) {
            // submit(purge) on a peer-closed context touches freed driver state; drain only.
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            kLog.w(
                "Skia render[$controllerId]: purgeUnlockedAndDrain skipped (ctx isClosed) " +
                    "forceClosed=$forceClosed"
            )
            return
        }
        val beforeBytes = SkiaMemoryCompat.resourceBytesOrNull(context)
        // The caller usually already bound for teardown; if EGL is not current here, rebind once.
        val eglCurrent = when {
            isEglCurrentOnOwner() -> true
            else -> SelfRenderBackendHooks.isEglCurrentOnCallingThread?.invoke(controllerId)
        }
        if (eglCurrent == false) {
            if (!tryBindAndPurgeUnlockedForTeardown(context, forceClosed)) {
                kLog.w(
                    "Skia render[$controllerId]: purgeUnlockedAndDrain rebindFailed " +
                        "forceClosed=$forceClosed before=$beforeBytes"
                )
            } else {
                val afterBytes = SkiaMemoryCompat.resourceBytesOrNull(context)
                kLog.w(
                    "Skia render[$controllerId]: purgeUnlockedAndDrain rebindOk " +
                        "forceClosed=$forceClosed before=$beforeBytes after=$afterBytes"
                )
            }
            return
        }
        runCatching { context.submit(syncCpu = false) }
        runCatching { directPurgeUnlockedResources(context) }
        Graphics.purgeResourceCache()
        SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
            ?: runCatching { drainOhosSurfaceBufferReleases() }
        val afterBytes = SkiaMemoryCompat.resourceBytesOrNull(context)
        // Ungated hide/teardown probe (composeMemoryReclaimLog is DCE'd when its gate is false).
        kLog.w(
            "Skia render[$controllerId]: purgeUnlockedAndDrain onOwner " +
                "forceClosed=$forceClosed before=$beforeBytes after=$afterBytes " +
                OhosNoCopyImageBitmapPins.diagnosticSummary()
        )
    }

    /**
     * Draws one frame into the current surface.
     *
     * @return true when the frame was drawn; false when the surface/EGL is not ready yet and the
     *   frame was skipped (caller is expected to request another frame).
     */
    fun draw(timestamp: Long): Boolean {
        ensureSurface()
        val canvas = surfaceCanvas
        if (canvas == null) {
            // Design-intended state, not an invariant violation: a vsync can be dispatched before the
            // XComponent surface/EGL exists (startup: first vsync precedes OnSurfaceCreated) or during
            // hide teardown. The other entry points (drawByPictureRecorder / renderPicture) already
            // tolerate it via `surface?.`; avoid bare `!!` here.
            kLog.w("Skia render[$controllerId]: draw skipped, surface not ready")
            return false
        }
        // Some OHOS devices may reuse the previous frame buffer content without clearing it.
        // If the current frame doesn't fully cover the surface (e.g. due to transparency),
        // it can lead to visible trails/ghosting during scrolling. Clear explicitly to make
        // rendering deterministic across devices.
        surface?.canvas?.apply {
            clear(Color.TRANSPARENT)
            resetMatrix()
        }
        onDraw(canvas, timestamp)
        flush()
        return true
    }

    fun drawWithCanvas(canvas: org.jetbrains.skia.Canvas, timestamp: Long) {
        onDraw(canvas.asComposeCanvas(), timestamp)
    }

    fun drawByPictureRecorder(timestamp: Long) {
        ensureRecorder()
        val recorderCanvas = pictureRecorder!!.beginRecording(renderRect)
        recorderCanvas.clear(Color.TRANSPARENT)
        recorderCanvas.resetMatrix()
        onDraw(recorderCanvas.asComposeCanvas(), timestamp)

        ensureSurface()
        surface?.canvas?.drawPicture(pictureRecorder!!.finishRecordingAsPicture())
        flush()
    }

    fun recordPicture(timestamp: Long): Picture {
        ensureRecorder()
        val recorderCanvas = pictureRecorder!!.beginRecording(renderRect)
        recorderCanvas.clear(Color.TRANSPARENT)
        recorderCanvas.resetMatrix()
        onDraw(recorderCanvas.asComposeCanvas(), timestamp)
        return pictureRecorder!!.finishRecordingAsPicture()
    }

    fun renderPicture(picture: Picture) {
        ensureSurface()
        surface?.canvas?.apply {
            clear(Color.TRANSPARENT)
            resetMatrix()
            drawPicture(picture)
        }
        flush()
    }

    fun close() {
        releaseGpuResourcesOnOwnerThread(bumpGeneration = true)
        clearRecorder()
    }

    /**
     * Drop the Picture recorder after GPU teardown completed on the owner thread (or via
     * [abandonGpuResourcesLostContext]). Safe on Main — no GL calls.
     */
    fun clearRecordingAfterGpuTeardown() {
        clearRecorder()
    }

    /**
     * Releases GPU objects on their current GL owner thread without touching the main-thread recorder.
     * The caller must prevent concurrent GPU access while ownership is being released.
     */
    fun releaseGpuResourcesOnOwnerThread(bumpGeneration: Boolean) {
        // Purge/dispose while EGL can still be (re)bound for teardown. clearSurface() first would
        // close the Skia wrappers and make the following dispose path more likely to hit
        // abandon-without-purge (Graph sticky — 1.log disposeDirectContext skip).
        disposeDirectContext(bumpGeneration)
        clearSurface()
    }

    /**
     * Drop Skia GPU objects when the GL owner thread is unavailable and EGL is not current on this
     * thread. Avoids flush/purge/glGetError (lifecycle Main freeze). Prefer
     * [releaseGpuResourcesOnOwnerThread] when the parallel owner is ACTIVE.
     *
     * Always [DirectContext.close] after `abandon`: nulling the Kotlin ref alone defers native
     * `~GrDirectContext` / `~GrGLProgram` to the K/N Finalizer ("Main GC thread"), which
     * DeleteProgram's with a null/abandoned GPU and SIGSEGVs at +0x8.
     */
    fun abandonGpuResourcesLostContext(bumpGeneration: Boolean = false) {
        // Even without GL current: unpin + drain NWB so Graph PrivateDirty can drop when
        // prepareDraw failed (teardownPending) and we never reached disposeDirectContext purge.
        invalidateComposeGpuResourcesBeforePurge()
        val forceClosed = OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)
        val context = directContext
        // The owner may already have closed this DirectContext (_ptr=0) while the Kotlin ref is
        // still set — a later abandon then SIGSEGVs at ldr [x0] (crash.log Build-ID 22e0be2a…).
        if (context == null || context.isClosed) {
            directContext = null
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            if (forceClosed > 0) {
                composeMemoryReclaimLog {
                    "abandonGpuResourcesLostContext forceClosed=$forceClosed for $controllerId " +
                        "(alreadyClosedOrNull)"
                }
            }
            runCatching { clearSurface() }
            return
        }
        // Prefer bind+purge before abandon: otherwise BorrowTexture stays in GrResourceCache and
        // OhosTextureReleaseProc never runs → Graph/DMA PrivateDirty sticky (1.log hide path).
        if (tryBindAndPurgeUnlockedForTeardown(context, forceClosed)) {
            composeMemoryReclaimLog {
                "abandonGpuResourcesLostContext purgedThenAbandon for $controllerId " +
                    "forceClosed=$forceClosed"
            }
        } else {
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
        }
        if (skiaParallelRendering) {
            skiaSession.onSkiaParallelDirectContextDisposed(
                bumpGeneration = bumpGeneration,
                contextIdentity = identityHashCode(context),
            )
        } else {
            skiaSession.onDirectContextDisposed(bumpGeneration)
        }
        // Abandon first so ProgramCache zeros fProgramID before delete; then close on this thread
        // so the Finalizer never owns the GL dtor. Clear surfaces after the context is gone.
        abandonAndCloseDirectContext(context)
        directContext = null
        kLog.d(
            "Skia render[$controllerId]: abandonGpuResourcesLostContext " +
                "(parallel=$skiaParallelRendering bump=$bumpGeneration forceClosed=$forceClosed)",
        )
        runCatching { clearSurface() }
    }

    fun peekDirectContext(): DirectContext? = directContext

    /**
     * Ensures EGL is current ([prepareGl]) and Skia [DirectContext] (and optionally full surface) exist.
     *
     * @param directContextOnly when true, only creates [DirectContext] (enough for DMA import);
     *   when false, also creates backend render target and [Surface] for compose draw.
     */
    fun ensureGpuSessionReady(
        prepareGl: () -> Boolean,
        directContextOnly: Boolean = false,
    ): DirectContext? {
        var ctx = directContext
        if (ctx != null && (ctx.isClosed || !skiaSession.isDirectContextValid)) {
            // A closed / invalidated DirectContext cannot flush or record; reusing it makes Skia
            // touch a freed GL iface. Drop the reference (and the surface that depended on it) and
            // rebuild below.
            kLog.w("Skia render[$controllerId]: directContext was closed or invalid, clearing reference")
            clearSurface()
            directContext = null
            ctx = null
        }
        if (!skiaSession.isEglReady) {
            kLog.d("Skia render[$controllerId]: skip DirectContext creation, EGL not ready")
            return null
        }
        if (!prepareGl()) {
            return null
        }
        if (ctx == null) {
            // Skia MakeGL parses glGetString via sscanf; a null string SIGSEGVs in strlen (seen
            // when ensureSurface ran after prepareDraw was skipped, or after releaseEglCurrent
            // unbound while eglReady stayed true). prepareGl() above already ran, but a stale
            // eglReady flag can outlive the binding — refuse while EGL is not current here.
            val eglCurrent = when {
                isEglCurrentOnOwner() -> true
                else -> SelfRenderBackendHooks.isEglCurrentOnCallingThread?.invoke(controllerId)
            }
            if (eglCurrent == false) {
                kLog.e("Skia render[$controllerId]: refuse DirectContext.makeGL (EGL not current)")
                return null
            }
            val context = DirectContext.makeGL()
            directContext = context
            // These budgets are documented as "read when a DirectContext is created" but nothing
            // applied them, so a configured GPU/CPU cache limit was silently ignored on every new
            // context (only applyResourceCacheLimitToLiveContexts() reached existing ones).
            val gpuLimit = OhosSkiaMemoryTrim.defaultGpuResourceCacheLimitBytes
            if (gpuLimit > 0) context.resourceCacheLimit = gpuLimit
            val cpuLimit = OhosSkiaMemoryTrim.defaultCpuResourceCacheLimitBytes
            if (cpuLimit > 0) Graphics.resourceCacheTotalLimit = cpuLimit.toInt()
            ctx = context
            if (skiaParallelRendering) {
                skiaSession.onSkiaParallelDirectContextCreated(context)
            } else {
                skiaSession.onDirectContextCreated(context)
            }
            kLog.d(
                "Skia render[$controllerId]: DirectContext created, generationId=${skiaSession.currentGeneration()}"
            )
        }
        if (!directContextOnly) {
            ensureRenderTargetAndSurface()
        }
        return ctx
    }

    fun ensureSurface() {
        // prepareDraw is already invoked in ArkUIViewController.onFrameInner before onDraw reaches here.
        ensureGpuSessionReady(prepareGl = { true }, directContextOnly = false)
    }

    private fun ensureRenderTargetAndSurface() {
        if (renderTarget == null) {
            // NOTE:
            // We don't currently query the real EGL surface stencil bits from the OHOS XComponent.
            // Some devices appear to have 0 stencil bits; passing a non-zero value here can cause
            // undefined behavior in Skia's internal assumptions on certain GPU/driver combinations.
            // Prefer a conservative value to improve cross-device determinism.
            renderTarget = BackendRenderTarget.makeGL(width, height, 1, 0, 0, 0x8058)
        }
        if (surface == null) {
            surface = Surface.makeFromBackendRenderTarget(
                directContext!!, // Safe: confined to the active rendering owner thread.
                renderTarget!!,
                // Self-render (XComponent/GL) uses OpenGL backend where the framebuffer origin is bottom-left.
                // Using TOP_LEFT here will flip the output vertically (appears rotated/inverted on screen).
                SurfaceOrigin.BOTTOM_LEFT,
                SurfaceColorFormat.RGBA_8888,
                ColorSpace.sRGB,
                SurfaceProps(pixelGeometry = PixelGeometry.UNKNOWN)
            )
            surfaceCanvas = surface?.canvas?.asComposeCanvas()
            // Sign for test: grep "Skia render init" to verify Skia rendering is ready
            kLog.d("Skia render init: Surface and DirectContext created (ComposeSceneRender)")
        }
    }

    private fun disposeDirectContext(bumpGeneration: Boolean = true) {
        val context = directContext
        if (context != null && context.isClosed) {
            // A peer already closed this context (owner teardown raced with a Main remount). Drop
            // the Kotlin ref, but still release compose-side refs and drain the NWB queues.
            directContext = null
            invalidateComposeGpuResourcesBeforePurge()
            OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            return
        }
        if (context != null) {
            if (skiaParallelRendering) {
                skiaSession.onSkiaParallelDirectContextDisposed(
                    bumpGeneration = bumpGeneration,
                    contextIdentity = identityHashCode(context),
                )
            } else {
                skiaSession.onDirectContextDisposed(bumpGeneration)
            }
            kLog.d("Skia render[$controllerId]: DirectContext disposed")
        }
        // Drop this controller's L2 images and pinned no-copy refs *before* the context goes away,
        // otherwise BorrowTextureFrom textures stay locked and their OhosTextureReleaseProc
        // (eglDestroyImage + DestroyNWB) never runs, leaving Graph PrivateDirty behind.
        invalidateComposeGpuResourcesBeforePurge()
        val forceClosed = OhosNoCopyImageBitmapPins.forceReleaseBackingsForController(controllerId)
        if (context == null) {
            if (forceClosed > 0) {
                composeMemoryReclaimLog {
                    "disposeDirectContext forceClosed=$forceClosed for $controllerId (noContext) " +
                        OhosNoCopyImageBitmapPins.diagnosticSummary()
                }
            }
            return
        }
        // flush/submit need a live GL interface. Owner-exit / hide can reach here after
        // InvalidateEglSurface — GrGLGpu::onSubmitToGpu then SIGSEGVs at +0x8 (crash.log 2026-09-22).
        val nativeReady =
            BasicArkUIViewController.getController(controllerId)?.isEglReady() == true
        // Prefer the injected probe — getController is often null after Unregister.
        val eglCurrent = when {
            isEglCurrentOnOwner() -> true
            else -> SelfRenderBackendHooks.isEglCurrentOnCallingThread?.invoke(controllerId)
        }
        // The teardown bind (EglBindForGpuTeardown) may makeCurrent after the surface was
        // invalidated — isEglReady() is false but GL is still current; allow purgeUnlocked+drain.
        // null probe → do not block; false → GL not current on this thread.
        val canSubmitGl = eglCurrent == true ||
            (skiaSession.isEglReady && nativeReady && eglCurrent != false)
        // Hide: the teardown mark makes nativeReady=false and the caller's bind may already be
        // released. Rebind for purge only, so BorrowTexture → OhosTextureReleaseProc runs before
        // abandon instead of leaving Graph/DMA PrivateDirty sticky.
        if (!canSubmitGl && tryBindAndPurgeUnlockedForTeardown(context, forceClosed)) {
            composeMemoryReclaimLog {
                "disposeDirectContext purgedThenAbandon for $controllerId forceClosed=$forceClosed"
            }
            abandonAndCloseDirectContext(context)
            directContext = null
            return
        }
        if (!canSubmitGl) {
            kLog.d(
                "Skia render[$controllerId]: disposeDirectContext skip flush/submit " +
                    "(eglReady=${skiaSession.isEglReady} nativeReady=$nativeReady " +
                    "eglCurrent=$eglCurrent) → abandon+close"
            )
            abandonAndCloseDirectContext(context)
            directContext = null
            // Hide often hits this path; still drain the NWB queues (freeing a NativeWindowBuffer
            // needs no EGL) so Graph PrivateDirty can drop while peers keep the shared display.
            SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                ?: runCatching { drainOhosSurfaceBufferReleases() }
            return
        }
        try {
            val beforeBytes = SkiaMemoryCompat.resourceBytesOrNull(context)
            // Do NOT flush() on teardown: the teardown bind can succeed while the GrDirectContext
            // GPU iface is already null → SIGSEGV at flush ldr [x0] (crash.log 2026-09-23
            // CMPRender_* @ GrDirectContext::flush). submit(syncCpu=false)+purgeUnlocked is enough
            // to unlock BorrowTexture / DMA.
            if (context.isClosed) {
                composeMemoryReclaimLog {
                    "disposeDirectContext alreadyClosed for $controllerId → abandon only"
                }
            } else if (OhosSkiaMemoryTrim.gpuPurgeEnabled) {
                // Teardown path (close / hide → eglDestroyContext): must purgeUnlocked so
                // OhosTextureReleaseProc runs (eglDestroyImage + DestroyNWB) BEFORE abandon.
                // Idle-only performDeferredCleanup left EGLImages alive; maleoon then Unref'd
                // NativeWindowBuffer during eglDestroyContext → SIGSEGV (crash.log 2026-09-17).
                // syncCpu=false: syncCpu=true → glGetError stall on Main (APP_INPUT_BLOCK).
                runCatching { context.submit(syncCpu = false) }
                runCatching { directPurgeUnlockedResources(context) }
                Graphics.purgeResourceCache()
                SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
                    ?: runCatching { drainOhosSurfaceBufferReleases() }
                val afterBytes = SkiaMemoryCompat.resourceBytesOrNull(context)
                composeMemoryReclaimLog {
                    "disposeDirectContext purgeUnlocked+drain for $controllerId " +
                        "(parallel=$skiaParallelRendering forceClosed=$forceClosed " +
                        "before=$beforeBytes after=$afterBytes " +
                        OhosNoCopyImageBitmapPins.diagnosticSummary() + ")"
                }
            } else if (forceClosed > 0) {
                composeMemoryReclaimLog {
                    "disposeDirectContext forceClosed=$forceClosed for $controllerId " +
                        "(purgeDisabled) " + OhosNoCopyImageBitmapPins.diagnosticSummary()
                }
            }
        } catch (_: Throwable) {}
        abandonAndCloseDirectContext(context)
        directContext = null
    }

    /**
     * Hide/teardown: the teardown mark makes the controller report `isEglReady=false`, so the
     * normal `canSubmitGl` gate often fails even while the EGL context still exists. Rebind through
     * the injected [bindEglForGpuTeardown], purgeUnlocked so the DMA BorrowTexture ReleaseProc runs,
     * then drain the NWB queues. Returns false when the bind failed (the caller abandons instead).
     */
    private fun tryBindAndPurgeUnlockedForTeardown(
        context: DirectContext,
        forceClosed: Int,
    ): Boolean {
        // Prefer captured container bind — getController is often null after Unregister.
        val bound = when {
            isEglCurrentOnOwner() -> true
            bindEglForGpuTeardown() -> true
            else -> false
        }
        if (!bound) {
            kLog.w(
                "Skia render[$controllerId]: teardownBind failed forceClosed=$forceClosed " +
                    "(no EGL current / bindForGpuTeardown false)"
            )
            return false
        }
        if (context.isClosed) {
            kLog.w(
                "Skia render[$controllerId]: teardownBind skipped purge " +
                    "(DirectContext already closed) forceClosed=$forceClosed"
            )
            return false
        }
        val beforeBytes = SkiaMemoryCompat.resourceBytesOrNull(context)
        runCatching { context.submit(syncCpu = false) }
        runCatching { directPurgeUnlockedResources(context) }
        Graphics.purgeResourceCache()
        SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases?.invoke()
            ?: runCatching { drainOhosSurfaceBufferReleases() }
        val afterBytes = SkiaMemoryCompat.resourceBytesOrNull(context)
        // Ungated: gate-false DCE's composeMemoryReclaimLog; hide-path capture needs before/after.
        kLog.w(
            "Skia render[$controllerId]: teardownBind+purgeUnlocked forceClosed=$forceClosed " +
                "before=$beforeBytes after=$afterBytes " +
                OhosNoCopyImageBitmapPins.diagnosticSummary()
        )
        return true
    }

    /**
     * Abandons the GPU resources and then releases the [DirectContext] itself. Closing matters:
     * a context that is only abandoned keeps its native object alive until the GC finalizer runs,
     * which is both a leak and a source of finalizer-time crashes.
     */
    private fun abandonAndCloseDirectContext(context: DirectContext) {
        if (context.isClosed) {
            return
        }
        runCatching { context.abandon() }
        runCatching {
            if (!context.isClosed) {
                context.close()
            }
        }
    }

    private fun invalidateComposeGpuResourcesBeforePurge() {
        OhosSkiaDirectContextRegistry.invalidateComposeGpuResourcesBeforePurge(controllerId)
    }

    private fun clearSurface() {
        renderTarget?.close()
        renderTarget = null
        surface?.close()
        surface = null
        surfaceCanvas = null
    }

    private fun ensureRecorder() {
        if (pictureRecorder == null) {
            pictureRecorder = PictureRecorder()
        }
    }

    private fun clearRecorder() {
        pictureRecorder?.close()
        pictureRecorder = null
    }

    private fun flush() {
        val ctx = directContext ?: return
        if (ctx.isClosed) {
            kLog.d("Skia render[$controllerId]: skip DirectContext.flush (ctx isClosed)")
            return
        }
        // Hide must InvalidateEglSurface before the Kotlin-side sync (see OnSurfaceHideCB).
        // Otherwise isEglReady stays true and DirectContext.flush enters a driver path with a null
        // entry point (Maleoon memcpy null, crash.log @0xeb0). SIGSEGV is not catchable via
        // runCatching — prevention only.
        if (!skiaSession.isEglReady) {
            kLog.d("Skia render[$controllerId]: skip DirectContext.flush (egl not ready)")
            return
        }
        if (!skiaSession.isDirectContextValid) {
            kLog.d("Skia render[$controllerId]: skip DirectContext.flush (directContext invalid)")
            return
        }
        // Peer teardown: the session flag can lag the native surface destroy, or the controller may
        // already be unregistered.
        val nativeReady =
            BasicArkUIViewController.getController(controllerId)?.isEglReady() ?: false
        if (!nativeReady) {
            kLog.d("Skia render[$controllerId]: skip DirectContext.flush (native egl not ready)")
            return
        }
        val eglCurrent = when {
            isEglCurrentOnOwner() -> true
            else -> SelfRenderBackendHooks.isEglCurrentOnCallingThread?.invoke(controllerId)
        }
        if (eglCurrent == false) {
            kLog.d("Skia render[$controllerId]: skip DirectContext.flush (EGL not current)")
            return
        }
        OhosTrace.traceSync("ComposeSceneRender:directContextFlush") {
            ctx.flush()
        }
        // Consume a reclaim-requested unlocked-GPU purge here, on the GL-owning path. Never do this
        // on Main: a Main-thread GL flush/submit stalls input (>8s → APP_INPUT_BLOCK) and a
        // render-owned DirectContext is not published to the session at all.
        // Hard (invalidateFirst=true): drop Compose GPU refs then purgeUnlocked.
        // Soft (false): purgeUnlocked only — safe while the session stays active/visible.
        when (val invalidateFirst = skiaSession.consumePendingGpuPurge()) {
            null -> Unit
            else -> {
                if (skiaSession.isEglReady && skiaSession.isDirectContextValid && !ctx.isClosed) {
                    OhosTrace.traceSync("ComposeSceneRender:gpuPurge") {
                        if (invalidateFirst) {
                            OhosSkiaDirectContextRegistry.invalidateComposeGpuResourcesBeforePurge(
                                controllerId
                            )
                        }
                        // Soft (and hard) in-pipeline: never syncCpu — this runs inside flush
                        // on Main (serial) or render thread (parallel).
                        val released =
                            SkiaMemoryCompat.purgeUnlockedOrSqueeze(
                                ctx,
                                syncCpu = gpuPurgeSubmitSyncCpu(foregroundInPipeline = true),
                            )
                        kLog.i(
                            "MEMPROBE:",
                            "gpuPurge controllerId=$controllerId soft=${!invalidateFirst} " +
                                "released=$released syncCpu=false",
                        ) // MEMPROBE(remove)
                    }
                } else {
                    kLog.i(
                        "MEMPROBE:",
                        "gpuPurge controllerId=$controllerId skipped egl=${skiaSession.isEglReady} " +
                            "dc=${skiaSession.isDirectContextValid} closed=${ctx.isClosed}",
                    ) // MEMPROBE(remove)
                }
            }
        }
        // Do not drain per-frame — races with live no-copy ImageBitmaps on screen (multi-image
        // white flash). Drain via [SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases]:
        // [ComposeArkUIViewContainer.onSurfaceHide], [releaseHideCleanup] (onHideCleanup),
        // [OhosDeferredNoCopySkiaImageRelease] after reload close; route-back trim on automem branch.
    }
}
