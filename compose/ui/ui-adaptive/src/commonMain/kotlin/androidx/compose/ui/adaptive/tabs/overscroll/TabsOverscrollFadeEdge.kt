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
/** Drawing Fade overscroll concave arcs on tab content edges. */

package androidx.compose.ui.adaptive.tabs.overscroll

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp

/** Maximum concave arc bulge depth at the edge. */
private val TabsFadeArcMaxBulge = 36.dp

private const val TabsFadeArcMaxBulgeRatio = 0.12f

internal fun Modifier.tabsParallaxOverscrollFadeEdge(
    fadeState: ParallaxOverscrollFadeState,
    pageSizePx: Float,
    pageFillColor: Color,
    shadowColor: Color,
): Modifier {
    val edge = fadeState.edge ?: return this
    if (fadeState.overflowPages <= 0f || pageSizePx <= 0f) return this
    return this.then(
        Modifier.drawWithContent {
            drawContent()
            drawParallaxOverscrollFadeEdge(
                edge = edge,
                overflowPages = fadeState.overflowPages,
                pageSizePx = pageSizePx,
                pageFillColor = pageFillColor,
                shadowColor = shadowColor,
            )
        },
    )
}

private fun DrawScope.drawParallaxOverscrollFadeEdge(
    edge: OverscrollEdge,
    overflowPages: Float,
    pageSizePx: Float,
    pageFillColor: Color,
    shadowColor: Color,
) {
    val intensity = (overflowPages / TabsFadeOverscrollMaxPages).coerceIn(0f, 1f)
    if (intensity <= 0f) return

    val overflowPx = overflowPages * pageSizePx
    val span = size.minDimension
    val bulgeCap = kotlin.math.max(TabsFadeArcMaxBulge.toPx(), span * TabsFadeArcMaxBulgeRatio)
    val bulgeDepth =
        (10.dp.toPx() + overflowPx * 0.5f).coerceAtMost(bulgeCap) * (0.4f + 0.6f * intensity)

    when (edge) {
        OverscrollEdge.Start ->
            drawUniformEdgeFadeArc(
                path = buildSymmetricStartArcPath(bulgeDepth),
                horizontal = true,
                fromStart = true,
                bulgeDepth = bulgeDepth,
                pageFillColor = pageFillColor,
                shadowColor = shadowColor,
                intensity = intensity,
            )
        OverscrollEdge.End ->
            drawUniformEdgeFadeArc(
                path = buildSymmetricEndArcPath(bulgeDepth),
                horizontal = true,
                fromStart = false,
                bulgeDepth = bulgeDepth,
                pageFillColor = pageFillColor,
                shadowColor = shadowColor,
                intensity = intensity,
            )
        OverscrollEdge.Top ->
            drawUniformEdgeFadeArc(
                path = buildSymmetricTopArcPath(bulgeDepth),
                horizontal = false,
                fromStart = true,
                bulgeDepth = bulgeDepth,
                pageFillColor = pageFillColor,
                shadowColor = shadowColor,
                intensity = intensity,
            )
        OverscrollEdge.Bottom ->
            drawUniformEdgeFadeArc(
                path = buildSymmetricBottomArcPath(bulgeDepth),
                horizontal = false,
                fromStart = false,
                bulgeDepth = bulgeDepth,
                pageFillColor = pageFillColor,
                shadowColor = shadowColor,
                intensity = intensity,
            )
    }
}

/** Full-height symmetric concave arc with control point at center (not finger-tracking). */
private fun DrawScope.buildSymmetricStartArcPath(bulgeDepth: Float): Path =
    Path().apply {
        val h = size.height
        val bow = bulgeDepth * 1.12f
        moveTo(0f, 0f)
        lineTo(0f, h)
        quadraticTo(bow, h * 0.5f, 0f, 0f)
        close()
    }

private fun DrawScope.buildSymmetricEndArcPath(bulgeDepth: Float): Path =
    Path().apply {
        val w = size.width
        val h = size.height
        val bow = bulgeDepth * 1.12f
        moveTo(w, 0f)
        lineTo(w, h)
        quadraticTo(w - bow, h * 0.5f, w, 0f)
        close()
    }

private fun DrawScope.buildSymmetricTopArcPath(bulgeDepth: Float): Path =
    Path().apply {
        val w = size.width
        val bow = bulgeDepth * 1.12f
        moveTo(0f, 0f)
        lineTo(w, 0f)
        quadraticTo(w * 0.5f, bow, 0f, 0f)
        close()
    }

private fun DrawScope.buildSymmetricBottomArcPath(bulgeDepth: Float): Path =
    Path().apply {
        val w = size.width
        val h = size.height
        val bow = bulgeDepth * 1.12f
        moveTo(0f, h)
        lineTo(w, h)
        quadraticTo(w * 0.5f, h - bow, 0f, h)
        close()
    }

/** Linear fade along the arc normal (uniform full height); same-color shadow arc without radial glow. */
private fun DrawScope.drawUniformEdgeFadeArc(
    path: Path,
    horizontal: Boolean,
    fromStart: Boolean,
    bulgeDepth: Float,
    pageFillColor: Color,
    shadowColor: Color,
    intensity: Float,
) {
    val edgeAlpha = (0.14f + 0.26f * intensity).coerceIn(0f, 0.4f)
    val midAlpha = (0.06f + 0.12f * intensity).coerceIn(0f, 0.2f)
    val edgeColor = shadowColor.copy(alpha = edgeAlpha)
    val midColor = pageFillColor.copy(alpha = midAlpha)
    val fadeExtent = bulgeDepth * 1.15f

    val brush =
        if (horizontal) {
            if (fromStart) {
                Brush.horizontalGradient(
                    listOf(edgeColor, midColor, Color.Transparent),
                    startX = 0f,
                    endX = fadeExtent,
                )
            } else {
                Brush.horizontalGradient(
                    listOf(Color.Transparent, midColor, edgeColor),
                    startX = size.width - fadeExtent,
                    endX = size.width,
                )
            }
        } else {
            if (fromStart) {
                Brush.verticalGradient(
                    listOf(edgeColor, midColor, Color.Transparent),
                    startY = 0f,
                    endY = fadeExtent,
                )
            } else {
                Brush.verticalGradient(
                    listOf(Color.Transparent, midColor, edgeColor),
                    startY = size.height - fadeExtent,
                    endY = size.height,
                )
            }
        }

    drawPath(path = path, brush = brush)
}
