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
/** Parallax drag overscroll and fade edge state for tab content. */

package androidx.compose.ui.adaptive.tabs.overscroll

import androidx.compose.ui.adaptive.tabs.model.EdgeEffect
import androidx.compose.ui.graphics.Color
import kotlin.math.abs

/** Rubber-band factor for first/last page overscroll (Spring layout and Fade arc intensity). */
internal const val TabsEdgeOverscrollRubberBand = 0.35f

/** Maximum Fade overscroll in pages. */
internal const val TabsFadeOverscrollMaxPages = 0.28f

/** Overscroll edge in content viewport coordinates. */
internal enum class OverscrollEdge {
    Start,
    End,
    Top,
    Bottom,
}

/** Result of one parallax drag frame. */
internal data class ParallaxDragResult(
    val offsetPages: Float,
    val fadeOverflowPages: Float,
    val fadeEdge: OverscrollEdge?,
)

/** Whether [applyParallaxDragDelta] would move layout or fade overflow for this delta. */
internal fun parallaxDeltaWouldBeConsumed(
    currentOffset: Float,
    currentFadeOverflow: Float,
    delta: Float,
    pageCount: Int,
    edgeEffect: EdgeEffect,
    vertical: Boolean,
): Boolean {
    val result =
        applyParallaxDragDelta(
            currentOffset = currentOffset,
            delta = delta,
            pageCount = pageCount,
            edgeEffect = edgeEffect,
            currentFadeOverflow = currentFadeOverflow,
            vertical = vertical,
        )
    return abs(result.offsetPages - currentOffset) > 1e-4f ||
        abs(result.fadeOverflowPages - currentFadeOverflow) > 1e-4f
}

/** SINGLE wheel: can still flip toward [wheelAccum] direction from [selectedIndex]. */
internal fun singleModeWheelCanConsume(
    selectedIndex: Int,
    pageCount: Int,
    wheelAccum: Float,
): Boolean {
    if (wheelAccum == 0f || pageCount <= 0) return false
    val direction = if (wheelAccum > 0f) -1 else 1
    val next = (selectedIndex + direction).coerceIn(0, pageCount - 1)
    return next != selectedIndex
}

/** [EdgeEffect.Fade] edge shadow arc state. */
internal data class ParallaxOverscrollFadeState(
    val edge: OverscrollEdge?,
    /** Overscroll amount in pages (0 = none). */
    val overflowPages: Float,
    /** Touch position along the edge (0–1); drawing uses a full-height symmetric arc. */
    val edgeDisplacement: Float = 0.5f,
)

/**
 * Clamps continuous page offset and applies [EdgeEffect] overscroll (layout offset only).
 *
 * [EdgeEffect.Fade] uses the same hard boundary as [EdgeEffect.None]; arc glow is tracked separately.
 *
 * @param offsetPages Page 0 at 0, page n at -n.
 */
internal fun clampParallaxOffsetWithEdgeEffect(
    offsetPages: Float,
    pageCount: Int,
    edgeEffect: EdgeEffect,
): Float {
    if (pageCount <= 0) return 0f
    val minOffset = -(pageCount - 1).toFloat()
    val maxOffset = 0f
    return when (edgeEffect) {
        EdgeEffect.None,
        EdgeEffect.Fade,
        -> offsetPages.coerceIn(minOffset, maxOffset)
        EdgeEffect.Spring,
        -> {
            when {
                offsetPages > maxOffset ->
                    maxOffset + rubberBand(offsetPages - maxOffset)
                offsetPages < minOffset ->
                    minOffset + rubberBand(offsetPages - minOffset)
                else -> offsetPages
            }
        }
    }
}

/** Applies one drag frame: updates layout [offsetPages]; Fade mode accumulates arc intensity without translating content. */
internal fun applyParallaxDragDelta(
    currentOffset: Float,
    delta: Float,
    pageCount: Int,
    edgeEffect: EdgeEffect,
    currentFadeOverflow: Float,
    vertical: Boolean,
): ParallaxDragResult {
    if (pageCount <= 0) return ParallaxDragResult(0f, 0f, null)
    val minOffset = -(pageCount - 1).toFloat()
    val maxOffset = 0f
    val proposed = currentOffset + delta

    return when (edgeEffect) {
        EdgeEffect.Spring -> {
            ParallaxDragResult(
                offsetPages = applySpringDragDelta(currentOffset, delta, minOffset, maxOffset),
                fadeOverflowPages = 0f,
                fadeEdge = null,
            )
        }
        EdgeEffect.None -> {
            ParallaxDragResult(
                offsetPages = proposed.coerceIn(minOffset, maxOffset),
                fadeOverflowPages = 0f,
                fadeEdge = null,
            )
        }
        EdgeEffect.Fade -> {
            val clamped = proposed.coerceIn(minOffset, maxOffset)
            val rawOverflow =
                when {
                    proposed > maxOffset -> proposed - maxOffset
                    proposed < minOffset -> minOffset - proposed
                    else -> 0f
                }
            if (rawOverflow <= 0f) {
                ParallaxDragResult(
                    offsetPages = clamped,
                    fadeOverflowPages = 0f,
                    fadeEdge = null,
                )
            } else {
                val edge =
                    when {
                        proposed > maxOffset ->
                            if (vertical) OverscrollEdge.Top else OverscrollEdge.Start
                        else ->
                            if (vertical) OverscrollEdge.Bottom else OverscrollEdge.End
                    }
                ParallaxDragResult(
                    offsetPages = clamped,
                    fadeOverflowPages =
                        accumulateFadeOverflow(currentFadeOverflow, rawOverflow),
                    fadeEdge = edge,
                )
            }
        }
    }
}

private fun rubberBand(overflow: Float): Float {
    val sign = if (overflow >= 0f) 1f else -1f
    val absOverflow = abs(overflow)
    return sign * absOverflow * TabsEdgeOverscrollRubberBand / (1f + absOverflow * 0.5f)
}

/**
 * Incremental Spring drag: damps only the portion of [delta] that goes beyond the boundary,
 * accumulating onto [current] (which may already be rubber-banded). This avoids the
 * re-application jitter that occurs when rubber-banding the full [current + delta] each frame.
 */
private fun applySpringDragDelta(
    current: Float,
    delta: Float,
    minOffset: Float,
    maxOffset: Float,
): Float {
    return when {
        current > maxOffset -> {
            if (delta > 0f) {
                val overflow = current - maxOffset
                (current + delta * springDampFactor(overflow))
            } else {
                current + delta
            }
        }
        current < minOffset -> {
            if (delta < 0f) {
                val overflow = minOffset - current
                (current + delta * springDampFactor(overflow))
            } else {
                current + delta
            }
        }
        current + delta > maxOffset -> {
            val toEdge = maxOffset - current
            val beyond = delta - toEdge
            (maxOffset + beyond * springDampFactor(0f))
        }
        current + delta < minOffset -> {
            val toEdge = current - minOffset
            val beyond = -delta - toEdge
            (minOffset - beyond * springDampFactor(0f))
        }
        else -> current + delta
    }
}

private fun springDampFactor(overflow: Float): Float {
    val absOverflow = abs(overflow)
    return TabsEdgeOverscrollRubberBand / (1f + absOverflow * 0.5f)
}

private fun accumulateFadeOverflow(current: Float, increment: Float): Float {
    return (current + increment).coerceIn(0f, TabsFadeOverscrollMaxPages)
}

/** Builds edge shadow state from Fade-specific overscroll amount. */
internal fun parallaxOverscrollFadeState(
    fadeOverflowPages: Float,
    fadeEdge: OverscrollEdge?,
    edgeEffect: EdgeEffect,
    edgeDisplacement: Float,
): ParallaxOverscrollFadeState {
    if (edgeEffect != EdgeEffect.Fade || fadeEdge == null || fadeOverflowPages <= 0f) {
        return ParallaxOverscrollFadeState(edge = null, overflowPages = 0f)
    }
    return ParallaxOverscrollFadeState(
        edge = fadeEdge,
        overflowPages = fadeOverflowPages,
        edgeDisplacement = edgeDisplacement.coerceIn(0f, 1f),
    )
}

/** Fade concave arc fill color; prefers page background over container default. */
internal fun resolveTabsOverscrollPageFillColor(
    contentEdgeFadePageColor: Color?,
    contentEdgeGlowColor: Color?,
): Color {
    if (contentEdgeFadePageColor != null && contentEdgeFadePageColor != Color.Unspecified) {
        return contentEdgeFadePageColor
    }
    val shadow = resolveTabsOverscrollShadowColor(contentEdgeGlowColor)
    return Color(
        red = shadow.red * 0.55f + 0.45f,
        green = shadow.green * 0.55f + 0.45f,
        blue = shadow.blue * 0.55f + 0.45f,
        alpha = 1f,
    )
}

/** Fade edge shadow base color; slightly darkened page/glow color for SrcOver fade. */
internal fun resolveTabsOverscrollShadowColor(contentEdgeGlowColor: Color?): Color {
    val base =
        if (contentEdgeGlowColor != null && contentEdgeGlowColor != Color.Unspecified) {
            contentEdgeGlowColor
        } else {
            Color(0xFF757575)
        }
    val darken = 0.14f
    return Color(
        red = base.red * (1f - darken),
        green = base.green * (1f - darken),
        blue = base.blue * (1f - darken),
        alpha = 1f,
    )
}
