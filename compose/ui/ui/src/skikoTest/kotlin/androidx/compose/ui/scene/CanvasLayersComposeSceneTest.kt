/*
 * Copyright 2024 The Android Open Source Project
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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.material.Text
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfoImpl
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Surface

class CanvasLayersComposeSceneTest {

    @Test
    fun popupPositioningUsesWindowCoordinatesForEmbeddedWindow() = runTest(StandardTestDispatcher()) {
        val frameRecomposer = FrameRecomposer(coroutineContext)
        var windowOffset = Offset(40f, 30f)
        val convertedWindowPositions = mutableListOf<Offset>()
        val emptyPlatformContext = PlatformContext.Empty().also {
            (it.windowInfo as WindowInfoImpl).containerSize = IntSize(300, 300)
        }
        val platformContext = object : PlatformContext by emptyPlatformContext {
            override fun convertLocalToWindowPosition(localPosition: Offset): Offset =
                localPosition + windowOffset

            override fun convertWindowToLocalPosition(positionInWindow: Offset): Offset {
                convertedWindowPositions.add(positionInWindow)
                return positionInWindow - windowOffset
            }
        }
        val recordedAnchorBounds = mutableListOf<IntRect>()
        val recordedWindowSizes = mutableListOf<IntSize>()
        val recordingPositionProvider = object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                recordedAnchorBounds.add(anchorBounds)
                recordedWindowSizes.add(windowSize)
                return IntOffset(
                    x = anchorBounds.left.coerceIn(
                        0,
                        (windowSize.width - popupContentSize.width).coerceAtLeast(0),
                    ),
                    y = anchorBounds.top,
                )
            }
        }
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(300, 300),
            platformContext = platformContext,
        ).use { scene ->
            scene.setContent {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.offset(100.dp, 20.dp).size(50.dp)) {
                        Popup(popupPositionProvider = recordingPositionProvider) {
                            Box(Modifier.size(250.dp, 10.dp))
                        }
                    }
                }
            }
            scene.measureAndLayout()
            Snapshot.sendApplyNotifications()
            testScheduler.runCurrent()
            scene.measureAndLayout()
            assertEquals(IntOffset(140, 50), recordedAnchorBounds.last().topLeft)
            assertEquals(IntSize(300, 300), recordedWindowSizes.last())
            assertEquals(Offset(50f, 50f), convertedWindowPositions.last())

            windowOffset = Offset(80f, 60f)
            scene.invalidatePositionInWindow()
            Snapshot.sendApplyNotifications()
            testScheduler.runCurrent()
            scene.measureAndLayout()

            assertEquals(
                IntOffset(180, 80),
                recordedAnchorBounds.last().topLeft,
                "recordedAnchorBounds=$recordedAnchorBounds",
            )
            assertEquals(Offset(50f, 80f), convertedWindowPositions.last())
        }
        frameRecomposer.close()
    }

    @Test
    fun positionInvalidationUpdatesAttachedLayerOwner() = runTest(StandardTestDispatcher()) {
        val frameRecomposer = FrameRecomposer(coroutineContext)
        var windowOffset = Offset(40f, 30f)
        val platformContext = object : PlatformContext by PlatformContext.Empty() {
            override fun convertLocalToWindowPosition(localPosition: Offset): Offset =
                localPosition + windowOffset
        }
        var layerPosition = Offset.Unspecified
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(100, 100),
            platformContext = platformContext,
        ).use { scene ->
            scene.setContent {
                val layer = rememberComposeSceneLayer()
                layer.Content {
                    Box(
                        Modifier.fillMaxSize().onGloballyPositioned {
                            layerPosition = it.positionInWindow()
                        }
                    )
                }
            }
            scene.measureAndLayout()
            assertEquals(Offset(40f, 30f), layerPosition)

            windowOffset = Offset(80f, 60f)
            scene.invalidatePositionInWindow()

            assertEquals(Offset(80f, 60f), layerPosition)
        }
        frameRecomposer.close()
    }

    @Test
    fun layerConvertsWindowPositionThroughPlatformContext() = runTest(StandardTestDispatcher()) {
        val frameRecomposer = FrameRecomposer(coroutineContext)
        val windowOffset = Offset(40f, 30f)
        val platformContext = object : PlatformContext by PlatformContext.Empty() {
            override fun convertWindowToLocalPosition(positionInWindow: Offset): Offset =
                positionInWindow - windowOffset
        }
        var layer: ComposeSceneLayer? = null
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(100, 100),
            platformContext = platformContext,
        ).use { scene ->
            scene.setContent {
                layer = rememberComposeSceneLayer()
            }

            assertEquals(
                IntOffset(60, 50),
                layer!!.calculateLocalPosition(IntOffset(100, 80)),
            )
        }
        frameRecomposer.close()
    }

    @Test
    fun sceneSizeChangeTriggersInvalidation() = runTest(StandardTestDispatcher()) {
        var invalidationCount = 0
        val frameRecomposer = FrameRecomposer(coroutineContext)
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(100, 100),
            invalidateLayout = { invalidationCount++ },
            invalidateDraw = { invalidationCount++ },
        ).use { scene ->
            scene.setContent { Box(Modifier.fillMaxSize()) }

            assertEquals(2, invalidationCount)
            scene.size = IntSize(120, 120)
            assertEquals(4, invalidationCount)
        }
        frameRecomposer.close()
    }

    @Test
    fun cancelClickForGestureOwner() = runTest(StandardTestDispatcher()) {
        var rootCancelled = false
        var popupCancelled = false
        val frameRecomposer = FrameRecomposer(coroutineContext)
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(100, 100),
        ).use { scene ->
            scene.setContent {
                Box(modifier = Modifier.fillMaxSize().onCancel { rootCancelled = true })

                Dialog(onDismissRequest = {}, properties = DialogProperties()) {
                    Box(modifier = Modifier.fillMaxSize().onCancel { popupCancelled = true })
                }
            }

            scene.sendPointerEvent(PointerEventType.Press, Offset(10f, 10f))
            scene.cancelPointerInput()

            assertFalse(rootCancelled)
            assertTrue(popupCancelled)
        }
        frameRecomposer.close()
    }

    @Test
    fun detachingLayerRequestsDrawPass() = runTest(StandardTestDispatcher()) {
        var drawInvalidations = 0
        var layer: ComposeSceneLayer? = null
        val frameRecomposer = FrameRecomposer(coroutineContext)
        val surface = Surface.makeRasterN32Premul(100, 100)
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(100, 100),
            invalidateDraw = { drawInvalidations++ },
        ).use { scene ->
            scene.setContent {
                Box(Modifier.fillMaxSize())
                layer = rememberComposeSceneLayer(focusable = true)
            }

            // Settle measure/layout/draw so every owner's pending-draw flag is cleared; otherwise
            // the close below would invalidate simply because an owner was still dirty.
            scene.measureAndLayout()
            scene.draw(surface.canvas.asComposeCanvas())
            assertFalse(scene.hasPendingMeasureOrLayout)
            assertFalse(scene.hasPendingDraw)

            val drawInvalidationsBeforeClose = drawInvalidations
            layer!!.close()

            assertTrue(scene.hasPendingMeasureOrLayout)
            assertTrue(scene.hasPendingDraw)
            assertTrue(
                drawInvalidations > drawInvalidationsBeforeClose,
                "Detaching a layer must request a draw pass to repaint the scene without it",
            )
        }
        frameRecomposer.close()
    }

    @Test
    fun disposedLayersAreIgnoredInMeasureAndLayout() = runTest(StandardTestDispatcher()) {
        val frameRecomposer = FrameRecomposer(coroutineContext)
        val surface = Surface.makeRasterN32Premul(100, 100)
        var popupComposed = false
        var popupDisposed = false
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(100, 100),
        ).use { scene ->
            scene.setContent {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    if (constraints.maxWidth > 50) {
                        Popup {
                            popupComposed = true
                            DisposableEffect(Unit) {
                                onDispose { popupDisposed = true }
                            }
                            Text("Hello, World!")
                        }
                    }
                }
            }

            scene.measureAndLayout()
            scene.draw(surface.canvas.asComposeCanvas())
            // The regression only reproduces if the popup owner exists before the resize;
            // assert it so the test fails loudly instead of passing vacuously if the popup
            // stops being composed during the first measure pass.
            assertTrue(popupComposed)

            scene.size = IntSize(49, 49)  // Cause `BoxWithConstraints` content to be recomposed

            scene.measureAndLayout()
            scene.draw(surface.canvas.asComposeCanvas())
            // The popup must leave composition synchronously inside the measure loop above
            // (not merely at scene close) for the stale-owner crash path to be exercised.
            assertTrue(popupDisposed)
        }
        frameRecomposer.close()
    }
}
