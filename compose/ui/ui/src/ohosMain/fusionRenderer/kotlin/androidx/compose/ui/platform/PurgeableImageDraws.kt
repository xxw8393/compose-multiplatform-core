/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.compose.ui.platform

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.window.isForeground
import androidx.compose.ui.geometry.MutableRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.node.GraphicsLayerOwnerLayer
import androidx.compose.ui.node.ImageDrawObserver
import androidx.compose.ui.node.LayoutNode
import androidx.compose.ui.node.NodeCoordinator
import androidx.compose.ui.node.requireOwner
import androidx.compose.ui.res.OhosImageDisplaySet
import androidx.compose.ui.res.OhosPurgeableImageUsage
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.impl.SkikoOverlayExports
import org.jetbrains.skia.mapPurgeableBounds

/** One owner, including both passes of parallel rendering. A recording is not a displayed frame. */
internal class PurgeableImageDraws(
    private val controller: InternalArkUIViewController,
) : ImageDrawObserver {
    private sealed interface Command

    private class Child(
        val node: NodeCoordinator,
    ) : Command

    private class Cover(
        val bounds: Rect,
    ) : Command

    private class Pixels(
        val usage: OhosPurgeableImageUsage,
        val bounds: Rect?,
        val emitted: Boolean,
    ) : Command {
        fun visibleIn(
            node: NodeCoordinator,
            covers: List<Rect>,
        ): Boolean {
            val rect = bounds?.let { node.mapToRoot(it, cover = false) } ?: return true
            return !rect.isEmpty && !rect.coveredBy(covers)
        }
    }

    private val records = mutableMapOf<NodeCoordinator, List<Command>>()
    private val displayed = OhosImageDisplaySet()
    private val needed = mutableSetOf<OhosPurgeableImageUsage>()
    private val covers = mutableListOf<Rect>()
    private val imageLayers = mutableSetOf<NodeCoordinator>()
    private var recording: Recording? = null
    private var replaying = false
    private var rebuilding = false

    private val scope = CoroutineScope(MainDispatcherFactory.getDispatcher())
    private var pendingHide: Job? = null
    private var hidden = false
    private var windowForeground = true
    private val stopWatchingWindow =
        (controller as? BasicArkUIViewController)?.windowStageManager?.onWindowStageEvent { event ->
            windowForeground = event.isForeground
            if (!windowForeground) pendingHide?.cancel()
        }

    private val surface = controller.imageSurfaceVisibility
    private val stopWatchingSurface =
        surface.observe {
            if (surface.outside) {
                scheduleHide()
            } else if (windowForeground) {
                pendingHide?.cancel()
                if (hidden) {
                    hidden = false
                    if (controller.isActive()) {
                        controller.invalidate()
                    } else {
                        // One bounded refresh for a partially exposed page, without waking
                        // its animation clock or changing its navigation state.
                        (controller as? ComposeArkUIViewContainer)?.frameDispatcher?.requestHiddenConfigurationRefresh()
                    }
                }
            }
        }

    private val lifecycleObserver =
        LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    scheduleHide()
                }

                Lifecycle.Event.ON_START -> {
                    pendingHide?.cancel()
                    hidden = false
                }

                Lifecycle.Event.ON_DESTROY -> {
                    pendingHide?.cancel()
                }

                else -> {
                    Unit
                }
            }
        }

    init {
        controller.lifecycle.addObserver(lifecycleObserver)
    }

    private val pageActive
        get() = controller.isActive() && controller.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private val trackFrame
        get() = pageActive || hidden || surface.partiallyVisible

    private val canHide
        get() =
            windowForeground && !hidden && !surface.partiallyVisible &&
                (surface.outside || !controller.isActive())

    private fun scheduleHide() {
        if (pendingHide?.isActive == true) return
        pendingHide =
            scope.launch {
                // Page and window notifications can arrive in either order. Let the outgoing
                // transition drain before releasing a display list that no longer gets frames.
                delay(HIDE_GRACE_MS)
                if (!canHide || recording != null || replaying) return@launch
                hidden = true
                if (displayed.isEmpty) return@launch
                // The surface can become visible before the host delivers ON_START. Drain
                // retained image commands while their buffers are still protected. Otherwise
                // RenderService may sample discarded pages and keep that result in its cache.
                beginFrame()
                for (layer in records.keys.toList()) refresh(layer)
                val dispatcher = (controller as? ComposeArkUIViewContainer)?.frameDispatcher
                if (controller.isActive()) {
                    controller.invalidate()
                } else if (dispatcher?.requestHiddenConfigurationRefresh() != true) {
                    // A stopped surface without a frame dispatcher cannot run afterReplay.
                    displayed.releaseUnused(needed)
                }
            }
    }

    private inner class Recording(
        val node: NodeCoordinator,
        val canvas: org.jetbrains.skia.Canvas,
    ) : SkikoOverlayExports.RecordingObserver {
        val parent = recording
        val commands = mutableListOf<Command>()
        private val bounds = floatArrayOf(0f, 0f, 0f, 0f)
        private var complex = false

        override fun saveLayer() {
            // A saved layer can apply opacity, filters or a different blend when restored.
            complex = true
        }

        private fun map(
            rect: org.jetbrains.skia.Rect,
            paint: Paint?,
            cover: Boolean,
        ): Rect? {
            bounds[0] = rect.left
            bounds[1] = rect.top
            bounds[2] = rect.right
            bounds[bounds.lastIndex] = rect.bottom
            if (complex || !canvas.mapPurgeableBounds(bounds, paint, cover)) return null
            return Rect(bounds[0], bounds[1], bounds[2], bounds.last())
        }

        override fun drawRect(
            dst: org.jetbrains.skia.Rect,
            paint: Paint,
        ) {
            val rect = map(dst, paint, cover = true) ?: return
            commands.add(Cover(rect))
        }

        override fun drawImage(
            image: Image,
            dst: org.jetbrains.skia.Rect,
            paint: Paint?,
        ): Boolean {
            val usage = image.displayUsage ?: return true
            val rect = map(dst, paint, cover = false)
            // An unrelated invalidation of an already hidden image must not pin it for a
            // single recording. The replay pass checks its new bounds before using it.
            val wasHidden =
                !displayed.holds(usage) && records[node]?.any {
                    it is Pixels && it.usage === usage && !it.emitted
                } == true
            val draw = if (rebuilding || hidden) usage in needed else !wasHidden
            val emitted = draw && displayed.protect(usage)
            if (emitted && node.layer !is GraphicsLayerOwnerLayer) needed.add(usage)
            commands.add(Pixels(usage, rect, emitted))
            return emitted
        }
    }

    override fun beginRecording(
        node: NodeCoordinator,
        canvas: Canvas,
    ) {
        val next = Recording(node, canvas.skiaCanvas)
        recording = next
        SkikoOverlayExports.observeRecording(next.canvas, next)
    }

    override fun endRecording() {
        val current = checkNotNull(recording)
        SkikoOverlayExports.observeRecording(current.canvas, null)
        recording = current.parent
        records[current.node] = current.commands
    }

    override fun beforeReplay() {
        replaying = true
        if (trackFrame) beginFrame()
    }

    private fun beginFrame() {
        needed.clear()
        // A reusable slot is not displayed. Keep valid commands for the next visit,
        // but let afterReplay release images that no visible layer used this frame.
        records.keys.removeAll { !it.isValidOwnerScope }
    }

    override fun drawLayer(
        node: NodeCoordinator,
        top: Boolean,
    ) {
        val parent = recording
        if (parent != null) {
            parent.commands.add(Child(node))
        } else if (top && replaying && trackFrame) {
            // The root may itself still be dirty. Resolve the current display list before playback.
            node.layer?.updateDisplayList()
            covers.clear()
            imageLayers.clear()
            visit(node)
            // Never leave an unprotected pixel read in a retained display list. Record only
            // layers crossing a visibility boundary, removing or restoring their image commands.
            for (layer in imageLayers) refresh(layer)
        }
    }

    private fun refresh(node: NodeCoordinator) {
        if (!node.isValidOwnerScope || node.layoutNode.isDeactivatedInReusableSlot()) return
        val commands = records[node] ?: return
        var changed = false
        for (command in commands) {
            if (command !is Pixels) continue
            val visible = command.usage in needed
            val ready = visible && displayed.protect(command.usage)
            if (visible && !ready) node.invalidateLayer()
            if (ready != command.emitted) changed = true
        }
        if (changed) {
            rebuilding = true
            try {
                node.invalidateLayer()
                node.layer?.updateDisplayList()
            } finally {
                rebuilding = false
            }
        }
    }

    private fun visit(node: NodeCoordinator) {
        val commands = records[node] ?: return
        val layoutNode = node.layoutNode
        if (!node.isValidOwnerScope || !layoutNode.isPlaced || layoutNode.isDeactivatedInReusableSlot()) return
        for (i in commands.indices.reversed()) {
            when (val command = commands[i]) {
                is Child -> {
                    visit(command.node)
                }

                is Cover -> {
                    val rect = node.mapToRoot(command.bounds, cover = true)
                    if (rect != null && !rect.isEmpty) covers.add(rect)
                }

                is Pixels -> {
                    if (!hidden && command.visibleIn(node, covers)) needed.add(command.usage)
                    imageLayers.add(node)
                }
            }
        }
    }

    override fun afterReplay() {
        replaying = false
        if (trackFrame && (!hidden || windowForeground)) displayed.releaseUnused(needed)
    }

    override fun dispose() {
        scope.cancel()
        controller.lifecycle.removeObserver(lifecycleObserver)
        stopWatchingWindow?.invoke()
        stopWatchingSurface()
        records.clear()
        needed.clear()
        displayed.dispose(allowReclaim = pageActive || hidden)
    }

    private companion object {
        const val HIDE_GRACE_MS = 240L
    }
}

// Active nodes skip the ancestor walk. Deactivated content outside the pool can still be visible.
private fun LayoutNode.isDeactivatedInReusableSlot(): Boolean = isDeactivated && inReusableSlot()

/** Advance across each fully covered strip. Even a narrow gap keeps the image visible. */
private fun Rect.coveredBy(covers: List<Rect>): Boolean {
    var y = top
    while (y < bottom) {
        var x = left
        var nextY = bottom
        while (x < right) {
            val cover = covers.firstOrNull { Offset(x, y) in it } ?: return false
            x = cover.right
            nextY = minOf(nextY, cover.bottom)
        }
        y = nextY
    }
    return true
}

private fun GraphicsLayer.canMapBounds(cover: Boolean): Boolean {
    val rotated = rotationX != 0f || rotationY != 0f || rotationZ != 0f
    val opaque = alpha == 1f && colorFilter == null && blendMode == BlendMode.SrcOver
    val simpleCover = opaque && (!clip || outline is Outline.Rectangle)
    return !rotated && renderEffect == null && (!cover || simpleCover)
}

private fun GraphicsLayer.clipToVisibleBounds(bounds: MutableRect) {
    if (alpha <= 0f) bounds.intersect(0f, 0f, 0f, 0f)
    if (clip) {
        with(outline.bounds) { bounds.intersect(left, top, right, bottom) }
    }
}

/** Empty is definitely invisible. Null is uncertain and therefore keeps protection. */
private fun NodeCoordinator.mapToRoot(
    rect: Rect,
    cover: Boolean,
): Rect? {
    val root = layoutNode.requireOwner().root
    val bounds = MutableRect(rect.left, rect.top, rect.right, rect.bottom)
    var node: NodeCoordinator? = this
    while (node != null && !bounds.isEmpty) {
        val layer = node.layer
        if (layer != null) {
            val graphics = (layer as? GraphicsLayerOwnerLayer)?.graphicsLayer
            if (graphics == null || !graphics.canMapBounds(cover)) return null
            graphics.clipToVisibleBounds(bounds)
        }
        if (!bounds.isEmpty) node.rectInParent(bounds, clipBounds = false)
        node = node.wrappedBy
    }
    bounds.intersect(0f, 0f, root.width.toFloat(), root.height.toFloat())
    return bounds.toRect()
}
