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

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.internal.identityHashCode
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import org.jetbrains.skia.BackendRenderTarget
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.PixelGeometry
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.SurfaceColorFormat
import org.jetbrains.skia.SurfaceOrigin
import org.jetbrains.skia.SurfaceProps

class ComposeSceneRender(
    private val controllerId: String,
    private val skiaParallelRendering: Boolean = false,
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

    fun resetSurface() {
        releaseGpuResourcesOnOwnerThread(bumpGeneration = false)
        clearRecorder()
    }

    fun draw(timestamp: Long) {
        ensureSurface()
        // Some OHOS devices may reuse the previous frame buffer content without clearing it.
        // If the current frame doesn't fully cover the surface (e.g. due to transparency),
        // it can lead to visible trails/ghosting during scrolling. Clear explicitly to make
        // rendering deterministic across devices.
        surface?.canvas?.apply {
            clear(Color.TRANSPARENT)
            resetMatrix()
        }
        onDraw(surfaceCanvas!!, timestamp)
        flush()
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
     * Releases GPU objects on their current GL owner thread without touching the main-thread recorder.
     * The caller must prevent concurrent GPU access while ownership is being released.
     */
    fun releaseGpuResourcesOnOwnerThread(bumpGeneration: Boolean) {
        clearSurface()
        disposeDirectContext(bumpGeneration)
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
        if (!skiaSession.isEglReady) {
            kLog.d("Skia render[$controllerId]: skip DirectContext creation, EGL not ready")
            return null
        }
        if (!prepareGl()) {
            return null
        }
        if (directContext == null) {
            val context = DirectContext.makeGL()
            directContext = context
            if (skiaParallelRendering) {
                skiaSession.onSkiaParallelDirectContextCreated()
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
        return directContext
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
        context?.abandon()
        directContext = null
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
        OhosTrace.traceSync("ComposeSceneRender:directContextFlush") {
            ctx.flush()
        }
        // Do not drain per-frame — races with live no-copy ImageBitmaps on screen (multi-image
        // white flash). Drain via [SelfRenderBackendHooks.drainNativeDmaSurfaceBufferReleases]:
        // [ComposeArkUIViewContainer.onSurfaceHide], [releaseHideCleanup] (onHideCleanup),
        // [OhosDeferredNoCopySkiaImageRelease] after reload close; route-back trim on automem branch.
    }
}
