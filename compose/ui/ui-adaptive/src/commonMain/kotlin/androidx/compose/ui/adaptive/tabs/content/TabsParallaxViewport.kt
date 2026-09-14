/*
 * Copyright 2026 Eazytec Co., Ltd.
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
/** Parallax tab content viewport with drag-to-follow and adjacent page precomposition. */

package androidx.compose.ui.adaptive.tabs.content

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.adaptive.tabs.TabItem
import androidx.compose.ui.adaptive.tabs.model.AnimationMode
import androidx.compose.ui.adaptive.tabs.model.EdgeEffect
import androidx.compose.ui.adaptive.tabs.model.PageFlipMode
import androidx.compose.ui.adaptive.tabs.model.TabsAnimationEvent
import androidx.compose.ui.adaptive.tabs.model.TabsCacheMode
import androidx.compose.ui.adaptive.tabs.overscroll.OverscrollEdge
import androidx.compose.ui.adaptive.tabs.overscroll.ParallaxDragResult
import androidx.compose.ui.adaptive.tabs.overscroll.TabsContinuousScrollIdleMs
import androidx.compose.ui.adaptive.tabs.overscroll.applyParallaxDragDelta
import androidx.compose.ui.adaptive.tabs.overscroll.parallaxOverscrollFadeState
import androidx.compose.ui.adaptive.tabs.overscroll.resolveTabsOverscrollPageFillColor
import androidx.compose.ui.adaptive.tabs.overscroll.resolveTabsOverscrollShadowColor
import androidx.compose.ui.adaptive.tabs.overscroll.tabsPageFlipInput
import androidx.compose.ui.adaptive.tabs.overscroll.tabsParallaxOverscrollFadeEdge
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Fade arc release snap-back duration in milliseconds. */
private const val TabsFadeReleaseDurationMs = 160

/** Parallax content viewport with drag tracking and adjacent page precomposition. */
@Composable
internal fun TabsParallaxViewport(
    tabs: List<TabItem>,
    selectedIndex: Int,
    vertical: Boolean,
    modifier: Modifier = Modifier,
    animationDurationMs: Int,
    animationCurve: AnimationCurve,
    animationMode: AnimationMode,
    preloadRadius: Int,
    cachedCount: Int,
    cacheMode: TabsCacheMode,
    latestSwitchedIndices: List<Int>,
    edgeEffect: EdgeEffect,
    pageFlipMode: PageFlipMode,
    onRequestSelect: (Int) -> Boolean,
    onContentWillChange: ((fromIndex: Int, toIndex: Int) -> Boolean)?,
    onAnimationStart: ((fromIndex: Int, toIndex: Int) -> Unit)?,
    onAnimationEnd: ((index: Int) -> Unit)?,
    onAnimationEndEvent: ((index: Int, TabsAnimationEvent) -> Unit)?,
    onGestureSwipe: ((currentIndex: Int, offsetFraction: Float) -> Unit)?,
) {
    if (tabs.isEmpty()) return

    val safeIndex = selectedIndex.coerceIn(0, tabs.lastIndex)
    val latestSelectedIndex = rememberUpdatedState(selectedIndex)
    val latestOnRequestSelect = rememberUpdatedState(onRequestSelect)
    val latestOnContentWillChange = rememberUpdatedState(onContentWillChange)
    val latestOnGestureSwipe = rememberUpdatedState(onGestureSwipe)
    val latestEdgeEffect = rememberUpdatedState(edgeEffect)
    val offsetPages = remember { Animatable(-safeIndex.toFloat()) }
    val fadeOverflowPages = remember { Animatable(0f) }
    var fadeEdge by remember { mutableStateOf<OverscrollEdge?>(null) }
    var fadeEdgeDisplacement by remember { mutableFloatStateOf(0.5f) }
    val scope = rememberCoroutineScope()
    var continuousScrollSnapJob by remember { mutableStateOf<Job?>(null) }
    val easing = animationCurve.toEasing()
    var contentComposeIndex by remember { mutableIntStateOf(safeIndex) }

    fun emitAnimationEnd(index: Int) {
        val fraction = offsetPages.value + index
        onAnimationEnd?.invoke(index)
        onAnimationEndEvent?.invoke(index, TabsAnimationEvent(index, index, fraction))
    }

    suspend fun resetFadeOverflow() {
        if (latestEdgeEffect.value != EdgeEffect.Fade) return
        if (fadeOverflowPages.value <= 0f && fadeEdge == null) return
        fadeOverflowPages.animateTo(
            targetValue = 0f,
            animationSpec = tween(TabsFadeReleaseDurationMs, easing = easing),
        )
        fadeEdge = null
        fadeEdgeDisplacement = 0.5f
    }

    fun canChangeTo(fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex == toIndex) return true
        return latestOnContentWillChange.value?.invoke(fromIndex, toIndex) != false
    }

    fun applyDragDeltaSync(delta: Float): Pair<ParallaxDragResult, Boolean> {
        val beforeOffset = offsetPages.value
        val beforeFade = fadeOverflowPages.value
        val rawResult =
            applyParallaxDragDelta(
                currentOffset = beforeOffset,
                delta = delta,
                pageCount = tabs.size,
                edgeEffect = latestEdgeEffect.value,
                currentFadeOverflow = beforeFade,
                vertical = vertical,
            )
        val current = latestSelectedIndex.value.coerceIn(0, tabs.lastIndex)
        val clampedOffset =
            clampParallaxOffsetForContentWillChange(
                offsetPages = rawResult.offsetPages,
                selectedIndex = current,
                pageCount = tabs.size,
                canChangeTo = ::canChangeTo,
            )
        val result =
            if (clampedOffset != rawResult.offsetPages) {
                rawResult.copy(offsetPages = clampedOffset, fadeOverflowPages = 0f, fadeEdge = null)
            } else {
                rawResult
            }
        val handled =
            abs(result.offsetPages - beforeOffset) > 1e-4f ||
                abs(result.fadeOverflowPages - beforeFade) > 1e-4f
        return result to handled
    }

    suspend fun commitParallaxDragResult(result: ParallaxDragResult) {
        offsetPages.snapTo(result.offsetPages)
        fadeOverflowPages.snapTo(result.fadeOverflowPages)
        fadeEdge = result.fadeEdge
        val idx = (-offsetPages.value).roundToInt().coerceIn(0, tabs.lastIndex)
        latestOnGestureSwipe.value?.invoke(idx, offsetPages.value + idx)
    }

    suspend fun commitParallaxWheelResult(result: ParallaxDragResult) {
        offsetPages.animateTo(
            targetValue = result.offsetPages,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessHigh,
            ),
        )
        fadeOverflowPages.snapTo(result.fadeOverflowPages)
        fadeEdge = result.fadeEdge
        val idx = (-offsetPages.value).roundToInt().coerceIn(0, tabs.lastIndex)
        latestOnGestureSwipe.value?.invoke(idx, offsetPages.value + idx)
    }

    suspend fun animateToIndex(index: Int, fromExternal: Boolean) {
        resetFadeOverflow()
        val target = -index.toFloat()
        val current = offsetPages.value
        val fromIndex = (-current).roundToInt().coerceIn(0, tabs.lastIndex)
        if (fromExternal) {
            onAnimationStart?.invoke(fromIndex, index)
            if (animationMode.deferTargetContentUntilAnimationEnds()) {
                contentComposeIndex = fromIndex
            }
        }
        when (animationMode) {
            AnimationMode.NO_ANIMATION -> offsetPages.snapTo(target)
            AnimationMode.CONTENT_FIRST_WITH_JUMP,
            AnimationMode.ACTION_FIRST_WITH_JUMP,
            -> {
                parallaxJumpIntermediateOffset(current, target)?.let { mid ->
                    offsetPages.snapTo(mid)
                }
                offsetPages.animateTo(
                    target,
                    animationSpec = tween(animationDurationMs, easing = easing),
                )
            }
            AnimationMode.CONTENT_FIRST,
            AnimationMode.ACTION_FIRST,
            -> {
                offsetPages.animateTo(
                    target,
                    animationSpec = tween(animationDurationMs, easing = easing),
                )
            }
        }
        contentComposeIndex = index
        emitAnimationEnd(index)
    }

    LaunchedEffect(safeIndex, tabs.size) {
        resetFadeOverflow()
        val target = -safeIndex.toFloat()
        if (kotlin.math.abs(offsetPages.value - target) > 0.001f) {
            animateToIndex(safeIndex, fromExternal = true)
        } else {
            contentComposeIndex = safeIndex
        }
    }

    val fadeState =
        parallaxOverscrollFadeState(
            fadeOverflowPages.value,
            fadeEdge,
            edgeEffect,
            fadeEdgeDisplacement,
        )

    suspend fun commitGestureSelection(targetIndex: Int) {
        val current = latestSelectedIndex.value.coerceIn(0, tabs.lastIndex)
        if (targetIndex == current) {
            animateToIndex(targetIndex, fromExternal = false)
            return
        }
        if (latestOnRequestSelect.value(targetIndex)) {
            // Animation continues in LaunchedEffect(safeIndex) after selectedIndex updates.
            return
        }
        animateToIndex(current, fromExternal = false)
    }

    fun launchSnapParallaxToNearestPage(velocityPagesPerSec: Float = 0f) {
        scope.launch {
            val current = latestSelectedIndex.value.coerceIn(0, tabs.lastIndex)
            val targetIndex =
                resolveParallaxSnapIndexWithFling(
                    offsetPages = offsetPages.value,
                    selectedIndex = current,
                    pageCount = tabs.size,
                    velocityPagesPerSec = velocityPagesPerSec,
                )
            commitGestureSelection(targetIndex)
        }
    }

    fun onParallaxDragEnd(velocityPagesPerSec: Float = 0f) {
        launchSnapParallaxToNearestPage(velocityPagesPerSec)
    }

    /**
     * Mouse Wheel used to perform continuous scrolling.
     */
    fun scheduleSnapAfterContinuousScroll() {
        continuousScrollSnapJob?.cancel()
        continuousScrollSnapJob =
            scope.launch {
                delay(TabsContinuousScrollIdleMs.milliseconds)
                launchSnapParallaxToNearestPage()
            }
    }

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxSize()
                .tabsPageFlipInput(
                    pageFlipMode = pageFlipMode,
                    vertical = vertical,
                    selectedIndex = safeIndex,
                    pageCount = tabs.size,
                    onSinglePageChange = { index ->
                        scope.launch {
                            commitGestureSelection(index)
                        }
                    },
                    onContinuousDelta = { delta ->
                        val (result, handled) = applyDragDeltaSync(delta)
                        scope.launch {
                            commitParallaxWheelResult(result)
                        }
                        if (handled && pageFlipMode == PageFlipMode.CONTINUOUS) {
                            scheduleSnapAfterContinuousScroll()
                        }
                        handled
                    },
                    isAnimating = { offsetPages.isRunning },
                )
                .clipToBounds()
                .pointerInput(tabs.size, vertical, animationDurationMs, edgeEffect) {
                    if (vertical) {
                        var velocityTracker = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = { _ -> velocityTracker = VelocityTracker() },
                            onDragEnd = {
                                val velocity = velocityTracker.calculateVelocity()
                                val pageSizePx = size.height.coerceAtLeast(1).toFloat()
                                onParallaxDragEnd(velocity.y / pageSizePx)
                            },
                            onDragCancel = { onParallaxDragEnd() },
                            onVerticalDrag = { change, dragAmount ->
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val pageSize = size.height.toFloat()
                                val crossSize = size.width.toFloat()
                                if (pageSize > 0f) {
                                    if (crossSize > 0f) {
                                        fadeEdgeDisplacement =
                                            (change.position.x / crossSize).coerceIn(0f, 1f)
                                    }
                                    val (result, handled) = applyDragDeltaSync(dragAmount / pageSize)
                                    if (handled) {
                                        change.consume()
                                    }
                                    scope.launch {
                                        commitParallaxDragResult(result)
                                    }
                                }
                            },
                        )
                    } else {
                        var velocityTracker = VelocityTracker()
                        detectHorizontalDragGestures(
                            onDragStart = { _ -> velocityTracker = VelocityTracker() },
                            onDragEnd = {
                                val velocity = velocityTracker.calculateVelocity()
                                val pageSizePx = size.width.coerceAtLeast(1).toFloat()
                                onParallaxDragEnd(velocity.x / pageSizePx)
                            },
                            onDragCancel = { onParallaxDragEnd() },
                            onHorizontalDrag = { change, dragAmount ->
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val pageSize = size.width.toFloat()
                                val crossSize = size.height.toFloat()
                                if (pageSize > 0f) {
                                    if (crossSize > 0f) {
                                        fadeEdgeDisplacement =
                                            (change.position.y / crossSize).coerceIn(0f, 1f)
                                    }
                                    val (result, handled) = applyDragDeltaSync(dragAmount / pageSize)
                                    if (handled) {
                                        change.consume()
                                    }
                                    scope.launch {
                                        commitParallaxDragResult(result)
                                    }
                                }
                            },
                        )
                    }
                },
    ) {
        val pageSizePx =
            if (vertical) constraints.maxHeight.toFloat() else constraints.maxWidth.toFloat()
        if (pageSizePx <= 0f) return@BoxWithConstraints

        val centerIndex =
            (-offsetPages.value).roundToInt().coerceIn(0, tabs.lastIndex)
        val tab = tabs[centerIndex]
        val shadowColor = resolveTabsOverscrollShadowColor(tab.contentEdgeGlowColor)
        val pageFillColor =
            resolveTabsOverscrollPageFillColor(
                tab.contentEdgeFadePageColor,
                tab.contentEdgeGlowColor,
            )
        val range =
            resolveTabsComposePageRange(
                focusIndex = centerIndex,
                selectedIndex = safeIndex,
                lastIndex = tabs.lastIndex,
                preloadRadius = preloadRadius,
                cachedCount = cachedCount,
                cacheMode = cacheMode,
                latestSwitchedIndices = latestSwitchedIndices,
            )

        for (pageIndex in range) {
            val pageOffset = offsetPages.value + pageIndex
            val shouldComposeContent =
                if (animationMode.deferTargetContentUntilAnimationEnds()) {
                    pageIndex == contentComposeIndex || pageIndex == centerIndex
                } else {
                    true
                }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .offset {
                            if (vertical) {
                                IntOffset(0, (pageOffset * pageSizePx).roundToInt())
                            } else {
                                IntOffset((pageOffset * pageSizePx).roundToInt(), 0)
                            }
                        },
            ) {
                if (shouldComposeContent) {
                    tabs[pageIndex].content()
                }
            }
        }

        if (fadeState.edge != null) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .tabsParallaxOverscrollFadeEdge(
                            fadeState = fadeState,
                            pageSizePx = pageSizePx,
                            pageFillColor = pageFillColor,
                            shadowColor = shadowColor,
                        ),
            )
        }
    }
}
