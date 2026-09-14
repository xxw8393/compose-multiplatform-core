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
/** Tab animation curves, parallax snap, and preload range helpers. */

package androidx.compose.ui.adaptive.tabs.content

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.ui.adaptive.tabs.model.AnimationMode
import androidx.compose.ui.adaptive.tabs.model.TabsRecommendedMaxPreloadCount
import kotlin.math.abs

/** Animation easing curve. */
sealed class AnimationCurve {
    abstract fun toEasing(): Easing

    data object Linear : AnimationCurve() {
        override fun toEasing(): Easing = LinearEasing
    }

    data object Ease : AnimationCurve() {
        override fun toEasing(): Easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
    }

    data object EaseIn : AnimationCurve() {
        override fun toEasing(): Easing = CubicBezierEasing(0.42f, 0f, 1f, 1f)
    }

    data object EaseOut : AnimationCurve() {
        override fun toEasing(): Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
    }

    data object EaseInOut : AnimationCurve() {
        override fun toEasing(): Easing = FastOutSlowInEasing
    }

    data object FastOutSlowIn : AnimationCurve() {
        override fun toEasing(): Easing = FastOutSlowInEasing
    }

    data object LinearOutSlowIn : AnimationCurve() {
        override fun toEasing(): Easing = LinearOutSlowInEasing
    }

    data class CubicBezier(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
    ) : AnimationCurve() {
        override fun toEasing(): Easing = CubicBezierEasing(x1, y1, x2, y2)
    }
}

/**
 * Clamps parallax offset so drag cannot enter pages blocked by content-will-change handlers.
 *
 * Does NOT globally coerce to [minOffset, maxOffset]: Spring rubber-band overscroll must
 * be preserved. [EdgeEffect.None]/[EdgeEffect.Fade] already clamp in [applyParallaxDragDelta].
 */
internal fun clampParallaxOffsetForContentWillChange(
    offsetPages: Float,
    selectedIndex: Int,
    pageCount: Int,
    canChangeTo: (fromIndex: Int, toIndex: Int) -> Boolean,
): Float {
    if (pageCount <= 0) return 0f
    val anchor = -selectedIndex.toFloat()
    var clamped = offsetPages
    if (clamped < anchor) {
        val next = selectedIndex + 1
        if (next < pageCount && !canChangeTo(selectedIndex, next)) {
            clamped = clamped.coerceAtLeast(anchor)
        }
    }
    if (clamped > anchor) {
        val prev = selectedIndex - 1
        if (prev >= 0 && !canChangeTo(selectedIndex, prev)) {
            clamped = clamped.coerceAtMost(anchor)
        }
    }
    return clamped
}

internal fun resolveParallaxSnapIndex(
    offsetPages: Float,
    pageCount: Int,
    threshold: Float = 0.3f,
): Int {
    if (pageCount <= 0) return 0
    val nearest = (-offsetPages).toInt().coerceIn(0, pageCount - 1)
    val fractional = offsetPages + nearest
    return when {
        fractional < -threshold && nearest < pageCount - 1 -> nearest + 1
        fractional > threshold && nearest > 0 -> nearest - 1
        else -> nearest
    }
}

/** Minimum fling velocity (pages/sec) to trigger page change regardless of drag distance. */
internal const val TabsFlingMinVelocityPagesPerSec = 0.5f

/**
 * Fling-aware snap target: strong velocity in either direction overrides the position threshold.
 *
 * @param selectedIndex The page index at drag start; fling advances one page from here in the
 *   velocity direction (NOT from [nearest] — which already shifts once you cross the halfway mark
 *   via [toInt] truncation, causing double-advance when combined with fling).
 * @param velocityPagesPerSec Signed pages/sec at drag end. Negative = toward next page (finger
 *   moved left/up, matching [detectHorizontalDragGestures]/[detectVerticalDragGestures] dragAmount
 *   sign on the dominant axis). Positive = toward previous page.
 */
internal fun resolveParallaxSnapIndexWithFling(
    offsetPages: Float,
    selectedIndex: Int,
    pageCount: Int,
    velocityPagesPerSec: Float = 0f,
    threshold: Float = 0.3f,
    flingThreshold: Float = TabsFlingMinVelocityPagesPerSec,
): Int {
    if (pageCount <= 0) return 0
    val nearest = (-offsetPages).toInt().coerceIn(0, pageCount - 1)

    val selectedOffset = -selectedIndex.toFloat()
    val displacementFromSelected = offsetPages - selectedOffset
    val flingMatchesDragDirection =
        if (velocityPagesPerSec < 0f) {
            displacementFromSelected < 0f
        } else {
            displacementFromSelected > 0f
        }

    if (abs(velocityPagesPerSec) > flingThreshold && flingMatchesDragDirection) {
        val flingTarget = if (velocityPagesPerSec < 0f) selectedIndex + 1 else selectedIndex - 1
        if (flingTarget in 0 until pageCount) {
            return flingTarget
        }
    }

    val fractional = offsetPages + nearest
    return when {
        fractional < -threshold && nearest < pageCount - 1 -> nearest + 1
        fractional > threshold && nearest > 0 -> nearest - 1
        else -> nearest
    }
}

/** Whether a long jump should snap through a neighboring page first (distance > 2 pages). */
internal fun parallaxJumpIntermediateOffset(
    currentOffset: Float,
    targetOffset: Float,
): Float? {
    val distance = abs(targetOffset - currentOffset)
    if (distance <= 2f) return null
    return if (targetOffset < currentOffset) targetOffset + 1f else targetOffset - 1f
}

internal fun AnimationMode.deferTargetContentUntilAnimationEnds(): Boolean =
    this == AnimationMode.ACTION_FIRST || this == AnimationMode.ACTION_FIRST_WITH_JUMP

internal fun parallaxVisiblePageRange(
    centerIndex: Int,
    lastIndex: Int,
    preloadRadius: Int,
): IntRange {
    val r = preloadRadius.coerceIn(0, TabsRecommendedMaxPreloadCount)
    return (centerIndex - r).coerceAtLeast(0)..(centerIndex + r).coerceAtMost(lastIndex)
}
