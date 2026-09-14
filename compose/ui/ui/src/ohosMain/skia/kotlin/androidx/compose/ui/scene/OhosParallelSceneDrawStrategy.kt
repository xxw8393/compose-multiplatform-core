/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.scene

import androidx.compose.runtime.ComposeTabService
import androidx.compose.runtime.CrashReporter
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.node.OhosParallelRenderConfiguration
import androidx.compose.ui.node.RootNodeOwner
import androidx.compose.ui.text.TextLayoutCacheConfig
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.useLegacyRenderNodeLayers
import androidx.compose.ui.util.trace
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * OHOS Skia two-step parallel recording, extracted out of [CanvasLayersComposeScene]:
 * records the main owner on a sub-thread while the single overlay is recorded on the main thread,
 * joins, then replays both; falls back to single-pass otherwise. Registered per-scene via
 * [SceneDrawStrategyRegistry] so each instance owns its [RenderSubThread].
 */
internal class OhosParallelSceneDrawStrategy : SceneDrawStrategy {
    private val renderSubThread = RenderSubThread()

    init {
        OhosParallelRenderConfiguration.isEnabled = {
            ComposeTabService.ohosParallelRenderEnable
        }
        TextLayoutCacheConfig.multiParagraphCacheEnabled = ComposeTabService.drawCullingEnable
    }

    override fun draw(owners: List<RootNodeOwner>, canvas: Canvas, drawSinglePass: () -> Unit) {
        val overlay = singleOverlayOrNull(owners)
        if (overlay == null ||
                !ComposeTabService.ohosParallelRenderEnable ||
                // Legacy layers replay directly and cannot record through NoOpCanvas.
                ComposeUiFlags.useLegacyRenderNodeLayers ||
                !overlay.isTopLayerInvalid()
        ) {
            drawSinglePass()
            return
        }

        val mainOwner = owners[MAIN_OWNER_INDEX]
        // Both record into NoOpCanvas: only display lists are built, neither thread touches the real
        // canvas (no race); the real canvas is painted once below by drawPicture.
        trace("parallel:submit") {
            renderSubThread.submitTask {
                trace("parallel:recording") { mainOwner.drawRecording(NoOpCanvas) }
            }
        }

        var recorded = true
        try {
            overlay.drawRecording(NoOpCanvas)
        } finally {
            // Always join (even on overlay-record failure) and always clear the flag.
            trace("parallel:wait") { recorded = renderSubThread.wait() }
            overlay.setTopLayerInvalid(false)
        }

        if (recorded) {
            for (owner in owners) { owner.drawPicture(canvas) }
        } else {
            drawSinglePass() // don't replay a half-built display list
        }
    }

    /**
     * The lone overlay when exactly one is open, else null. owners = [main] + one per overlay; the
     * two-step path supports only a single overlay (capability limit, not a threshold) — other counts
     * fall back to single-pass.
     */
    private fun singleOverlayOrNull(owners: List<RootNodeOwner>): RootNodeOwner? {
        if (owners.isEmpty()) return null
        val overlayCount = owners.size - 1
        return if (overlayCount == SUPPORTED_OVERLAY_COUNT) owners[FIRST_OVERLAY_INDEX] else null
    }

    override fun dispose() {
        renderSubThread.dispose()
    }

    private companion object {
        private const val MAIN_OWNER_INDEX = 0
        private const val FIRST_OVERLAY_INDEX = 1

        /** Overlays the two-step path can record concurrently with the main owner: a single overlay. */
        private const val SUPPORTED_OVERLAY_COUNT = 1
    }
}

/** Per-scene recording sub-thread (not a global object) so currentJob is never shared across scenes/windows. */
private class RenderSubThread {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private var currentJob: Job? = null

    // SupervisorJob + join() don't rethrow a child failure, so capture it explicitly.
    @Volatile private var recordingFailure: Throwable? = null

    fun submitTask(block: () -> Unit) {
        check(currentJob == null) { "RenderSubThread.submitTask called with a recording still in flight" }
        recordingFailure = null
        currentJob = scope.launch {
            try {
                block()
            } catch (t: Throwable) {
                recordingFailure = t
            }
        }
    }

    /** Blocks until the recording finishes; returns false if it threw (caller falls back to single-pass). */
    fun wait(): Boolean {
        val job = currentJob ?: return true
        runBlocking { job.join() }
        currentJob = null
        val failure = recordingFailure
        recordingFailure = null
        if (failure != null) {
            println("RenderSubThread: subthread recording failed, fall back to single-pass: $failure")
            CrashReporter.reportThrowable(failure) // non-fatal telemetry; caller falls back to single-pass
            return false
        }
        return true
    }

    fun dispose() {
        scope.cancel()
    }
}

/** Recording-pass target: only the display list matters, draw ops are discarded. Stateless → shareable. */
private object NoOpCanvas : Canvas {
    override fun save() {}
    override fun restore() {}
    override fun saveLayer(bounds: Rect, paint: Paint) {}
    override fun translate(dx: Float, dy: Float) {}
    override fun scale(sx: Float, sy: Float) {}
    override fun rotate(degrees: Float) {}
    override fun skew(sx: Float, sy: Float) {}
    override fun concat(matrix: Matrix) {}
    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, clipOp: ClipOp) {}
    override fun clipPath(path: Path, clipOp: ClipOp) {}
    override fun drawLine(p1: Offset, p2: Offset, paint: Paint) {}
    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {}
    override fun drawRoundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radiusX: Float,
        radiusY: Float,
        paint: Paint,
    ) {}
    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {}
    override fun drawCircle(center: Offset, radius: Float, paint: Paint) {}
    override fun drawArc(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
        useCenter: Boolean,
        paint: Paint,
    ) {}
    override fun drawPath(path: Path, paint: Paint) {}
    override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) {}
    override fun drawImageRect(
        image: ImageBitmap,
        srcOffset: IntOffset,
        srcSize: IntSize,
        dstOffset: IntOffset,
        dstSize: IntSize,
        paint: Paint,
    ) {}
    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) {}
    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) {}
    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) {}
    override fun enableZ() {}
    override fun disableZ() {}
}
