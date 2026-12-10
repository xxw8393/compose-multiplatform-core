/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

package androidx.compose.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateLayer
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val LocalMotionClock = staticCompositionLocalOf<MonotonicFrameClock?> { null }

/** Uses the owning controller's animation clock, including the CMP ShortPath clock. */
@Composable
fun rememberMotionFrameClock(): MonotonicFrameClock =
    LocalMotionClock.current
        ?: remember {
            object : MonotonicFrameClock {
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
                    androidx.compose.runtime.withFrameNanos(onFrame)
            }
        }

internal interface LinearMotionBackend {
    fun clear(layer: GraphicsLayer, x: Float, y: Float)

    fun animate(
        layer: GraphicsLayer,
        canvas: Canvas,
        targetX: Float,
        targetY: Float,
        durationMillis: Int,
    ): Boolean
}

internal val LocalLinearMotionBackend = staticCompositionLocalOf<LinearMotionBackend?> { null }

/**
 * Places timeline-driven content using the controller's creation-time animation mode. Official uses
 * ordinary placement, ShortPath reuses CMP property frames, and ArkUINative submits a linear
 * translation relative to the item's initial layout position.
 */
@Composable
fun Modifier.linearMotion(state: LinearMotionState): Modifier {
    val backend = LocalLinearMotionBackend.current
    val placement = LinearMotionElement(state, backend)
    if (backend == null) return then(placement)
    // Observe the canvas that receives the placed layer, outside the layer's own recording.
    return drawWithContent {
        drawContent()
        state.onDraw?.invoke(drawContext.canvas)
    }.then(placement)
}

private data class LinearMotionElement(
    val state: LinearMotionState,
    val backend: LinearMotionBackend?,
) : ModifierNodeElement<LinearMotionNode>() {
    override fun create() = LinearMotionNode(state, backend)

    override fun update(node: LinearMotionNode) = node.update(state, backend)

    override fun InspectorInfo.inspectableProperties() {
        name = "linearMotion"
    }
}

private class LinearMotionNode(var state: LinearMotionState, var backend: LinearMotionBackend?) :
    Modifier.Node(), LayoutModifierNode {
    // SubcomposeLayout can retain this Node after forgetting its composition. A layer from
    // rememberGraphicsLayer() would already be in the pool, possibly owned by another item,
    // when this Node's onAttach runs before Element.update. Own the layer for exactly this
    // attachment instead, and discard every reference before returning it to the pool.
    private var layer: GraphicsLayer? = null
    private var layerContext: GraphicsContext? = null

    private var driver: NativeLinearMotionDriver? = null
    private var submissionJob: Job? = null
    private var readyToSubmit = false

    private fun stopMotion() {
        submissionJob?.cancel()
        submissionJob = null
        readyToSubmit = false
        val motion = driver ?: return
        val ownedLayer = layer ?: return
        motion.stop(state, state.elapsedMillis) { x, y -> backend?.clear(ownedLayer, x, y) }
        driver = null
    }

    private val updateCallback: (Boolean) -> Unit = { reset ->
        if (reset) {
            stopMotion()
            if (layer == null) acquireLayer()
            invalidatePlacement()
            invalidateLayer()
        } else if (layer == null) {
            invalidatePlacement()
        }
    }

    override fun onAttach() {
        acquireLayer()
        attachState()
    }

    private fun acquireLayer() {
        if (backend == null) return
        val context = requireGraphicsContext()
        layerContext = context
        layer = context.createGraphicsLayer()
    }

    private fun releaseLayer() {
        stopMotion()
        val ownedLayer = layer ?: return
        layer = null
        val context = checkNotNull(layerContext)
        layerContext = null
        context.releaseGraphicsLayer(ownedLayer)
    }

    private fun detachState() {
        if (state.onUpdate === updateCallback) {
            state.onUpdate = null
            state.onDraw = null
        }
    }

    private fun attachState() {
        check(state.onUpdate == null) { "LinearMotionState is already attached" }
        state.onUpdate = updateCallback
        state.onDraw = ::onLayerDrawn
    }

    override fun onDetach() {
        detachState()
        releaseLayer()
    }

    fun update(next: LinearMotionState, nextBackend: LinearMotionBackend?) {
        if (state !== next || backend !== nextBackend) {
            detachState()
            releaseLayer()
            state = next
            backend = nextBackend
            if (isAttached) {
                acquireLayer()
                attachState()
            }
            invalidatePlacement()
            invalidateLayer()
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val child = measurable.measure(constraints)
        return layout(child.width, child.height) {
            val graphicsLayer = layer
            if (graphicsLayer == null) {
                child.placeWithLayer(state.x.roundToInt(), state.y.roundToInt())
            } else {
                val motion =
                    driver ?: NativeLinearMotionDriver(state.positionAt(state.elapsedMillis)).also {
                        driver = it
                    }
                child.placeWithLayer(motion.originX, motion.originY, graphicsLayer)
            }
        }
    }

    private fun onLayerDrawn(canvas: Canvas) {
        val motion = driver ?: return
        val native = backend ?: return
        val graphicsLayer = layer ?: return
        if (!motion.needsSubmission || !state.running) return
        if (!readyToSubmit) {
            if (submissionJob == null) {
                // Draw the ordinary placement before submitting a target on the following frame.
                submissionJob = coroutineScope.launch(Dispatchers.Main) {
                    submissionJob = null
                    readyToSubmit = true
                    invalidateLayer()
                }
            }
            return
        }
        readyToSubmit = false
        val accepted = motion.update(
            state,
            state.elapsedMillis,
            submit = { x, y, duration ->
                native.animate(graphicsLayer, canvas, x, y, duration)
            },
            place = { x, y -> native.clear(graphicsLayer, x, y) },
        )
        if (!accepted) {
            releaseLayer()
            state.onNativeFallback?.invoke()
            invalidatePlacement()
            invalidateLayer()
        }
    }
}
