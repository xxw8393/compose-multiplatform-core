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

@file:OptIn(
    androidx.compose.runtime.InternalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package androidx.compose.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.LocalSplitPaneContentOffset
import androidx.compose.ui.LocalSplitPaneContentSize
import androidx.compose.ui.LocalSplitPaneRootInsets
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalPlatformInsetsHolder
import androidx.compose.ui.platform.PlatformAvoidArea
import androidx.compose.ui.platform.PlatformAvoidRect
import androidx.compose.ui.platform.PlatformInsetsValues
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.LocalWindowDecorManager

private val ZeroInsets = WindowInsets(0, 0, 0, 0)

private fun PlatformInsetsValues.toWindowInsets(): WindowInsets =
    WindowInsets(left = left, top = top, right = right, bottom = bottom)

/**
 * The insets that include areas where content may be covered by other drawn content.
 * This includes all [systemBars], [displayCutout], [ime], and window decoration.
 *
 * Note: [systemBars] are immersive-aware (Zero in non-immersive mode). [displayCutout]
 * keeps raw side/bottom cutout values, but suppresses top cutout when a visible status bar
 * already reserves that area in non-immersive mode.
 *
 * safeDrawing naturally adapts:
 * - Immersive: systemBars union ime union displayCutout.only(Top) union decor = full avoidance
 * - Non-immersive: Zero union ime union displayCutout.only(Top) union decor = no duplicate top avoidance
 */
@OptIn(InternalComposeApi::class)
@Composable
private fun immersiveAwareInsets(
    rawValue: PlatformInsetsValues,
): WindowInsets {
    val decorManager = LocalWindowDecorManager.current
    return if (decorManager.isImmersiveLayout) rawValue.toWindowInsets() else ZeroInsets
}

actual val WindowInsets.Companion.captionBar: WindowInsets
    @Composable
    get() = ZeroInsets

actual val WindowInsets.Companion.displayCutout: WindowInsets
    @Composable
    @OptIn(InternalComposeApi::class)
    get() {
        val holder = LocalPlatformInsetsHolder.current
        val paneSize = LocalSplitPaneContentSize.current
        val paneOffset = LocalSplitPaneContentOffset.current
        val isSplitPaneRoot = LocalSplitPaneRootInsets.current
        val containerSize = holder.containerSize
        val isImmersiveLayout = LocalWindowDecorManager.current.isImmersiveLayout
        val cutoutInsets =
            if (paneSize.width > 0 && paneSize.height > 0) {
                holder.displayCutoutArea.toPaneInsets(
                    paneOffset,
                    paneSize,
                    containerSize,
                    holder.statusBars,
                    holder.navigationBars,
                    isImmersiveLayout
                )
            } else if (isSplitPaneRoot && containerSize.width > 0 && containerSize.height > 0) {
                holder.displayCutoutArea.toSplitPaneRootInsets(
                    containerSize,
                    holder.statusBars,
                    holder.navigationBars,
                    isImmersiveLayout
                )
            } else if (containerSize.width > 0 && containerSize.height > 0) {
                holder.displayCutoutArea.toPaneInsets(
                    IntOffset.Zero,
                    containerSize,
                    containerSize,
                    holder.statusBars,
                    holder.navigationBars,
                    isImmersiveLayout
                )
            } else {
                holder.displayCutout
            }
        val afterTop = cutoutInsets.excludeTopCoveredByStatusBar(holder.statusBars)
        val afterBottom = afterTop.excludeBottomCoveredByNavigationBar(holder.navigationBars)
        return afterBottom.toWindowInsets()
    }

actual val WindowInsets.Companion.ime: WindowInsets
    @Composable
    @OptIn(InternalComposeApi::class)
    get() = LocalPlatformInsetsHolder.current.ime.toWindowInsets()

actual val WindowInsets.Companion.mandatorySystemGestures: WindowInsets
    @Composable
    get() = ZeroInsets

actual val WindowInsets.Companion.navigationBars: WindowInsets
    @Composable
    @OptIn(InternalComposeApi::class)
    get() = immersiveAwareInsets(LocalPlatformInsetsHolder.current.navigationBars)

actual val WindowInsets.Companion.statusBars: WindowInsets
    @Composable
    @OptIn(InternalComposeApi::class)
    get() = immersiveAwareInsets(LocalPlatformInsetsHolder.current.statusBars)

actual val WindowInsets.Companion.systemBars: WindowInsets
    @Composable
    get() = statusBars.union(navigationBars)

actual val WindowInsets.Companion.systemGestures: WindowInsets
    @Composable
    @OptIn(InternalComposeApi::class)
    get() = immersiveAwareInsets(LocalPlatformInsetsHolder.current.systemGestures)

actual val WindowInsets.Companion.tappableElement: WindowInsets
    @Composable
    get() = navigationBars

actual val WindowInsets.Companion.waterfall: WindowInsets
    @Composable
    get() = ZeroInsets

actual val WindowInsets.Companion.cutoutPath: Path?
    @Composable
    get() = null

actual val WindowInsets.Companion.safeDrawing: WindowInsets
    @OptIn(InternalComposeApi::class)
    @Composable get() {
        val holder = LocalPlatformInsetsHolder.current
        val decorManager = LocalWindowDecorManager.current
        val density = LocalDensity.current
        val titleButtonInsets = holder.windowTitleButton
        val decorInsets = holder.windowDecor
        val isDecorVisible = decorManager.isDecorVisible
        val windowDecorAvoidance = when {
            isDecorVisible -> ZeroInsets
            titleButtonInsets.top == 0 -> ZeroInsets
            else -> with(density) {
                WindowInsets(
                    left = 0.dp,
                    top = decorInsets.top.toDp(),
                    right = 0.dp,
                    bottom = 0.dp
                )
            }
        }
        return systemBars
            .union(ime)
            .union(displayCutout.only(WindowInsetsSides.Top))
            .union(windowDecorAvoidance)
    }

actual val WindowInsets.Companion.safeGestures: WindowInsets
    @Composable
    get() = tappableElement.union(mandatorySystemGestures).union(systemGestures).union(waterfall)

actual val WindowInsets.Companion.safeContent: WindowInsets
    @Composable
    get() = safeDrawing.union(safeGestures)

private fun PlatformAvoidArea.toPaneInsets(
    paneOffset: IntOffset,
    paneSize: IntSize,
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean
): PlatformInsetsValues {
    val paneBounds = EffectivePaneBounds.from(paneOffset, paneSize, containerSize)
        ?: return PlatformInsetsValues.Zero

    val top = topRect.intersect(paneBounds)?.let {
        it.bottom - paneBounds.top
    } ?: 0
    val left = leftRect.intersect(paneBounds)?.let {
        it.right - paneBounds.left
    } ?: 0
    val right = rightRect.toNonImmersiveRightInset(
        paneBounds,
        containerSize,
        statusBars,
        navigationBars,
        isImmersiveLayout
    ) ?: rightRect.intersect(paneBounds)?.let {
        paneBounds.right - it.left
    } ?: 0
    val bottom = bottomRect.toNonImmersiveBottomInset(
        paneBounds,
        containerSize,
        statusBars,
        navigationBars,
        isImmersiveLayout
    ) ?: bottomRect.intersect(paneBounds)?.let {
        paneBounds.bottom - it.top
    } ?: 0

    return PlatformInsetsValues(left = left, top = top, right = right, bottom = bottom)
}

private fun PlatformAvoidArea.toSplitPaneRootInsets(
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean
): PlatformInsetsValues {
    val paneBounds = EffectivePaneBounds.from(IntOffset.Zero, containerSize, containerSize)
        ?: return PlatformInsetsValues.Zero

    val top = topRect.intersect(paneBounds)?.let {
        it.bottom - paneBounds.top
    } ?: 0
    val bottom = bottomRect.toNonImmersiveBottomInset(
        paneBounds,
        containerSize,
        statusBars,
        navigationBars,
        isImmersiveLayout
    ) ?: bottomRect.intersect(paneBounds)?.let {
        paneBounds.bottom - it.top
    } ?: 0

    return PlatformInsetsValues(left = 0, top = top, right = 0, bottom = bottom)
}

@Composable
private fun PlatformInsetsValues.excludeTopCoveredByStatusBar(
    statusBars: PlatformInsetsValues
): PlatformInsetsValues {
    val decorManager = LocalWindowDecorManager.current
    val adjustedTop = if (!decorManager.isImmersiveLayout && top > 0 && statusBars.top > 0) {
        (top - statusBars.top).coerceAtLeast(0)
    } else {
        top
    }
    return if (adjustedTop == top) this else PlatformInsetsValues(left, adjustedTop, right, bottom)
}

@Composable
private fun PlatformInsetsValues.excludeBottomCoveredByNavigationBar(
    navigationBars: PlatformInsetsValues
): PlatformInsetsValues {
    val decorManager = LocalWindowDecorManager.current
    val adjustedBottom = if (!decorManager.isImmersiveLayout && bottom > 0 && navigationBars.bottom > 0) {
        (bottom - navigationBars.bottom).coerceAtLeast(0)
    } else {
        bottom
    }
    return if (adjustedBottom == bottom) this else PlatformInsetsValues(left, top, right, adjustedBottom)
}

private fun PlatformAvoidRect.toNonImmersiveRightInset(
    paneBounds: EffectivePaneBounds,
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean
): Int? {
    if (isImmersiveLayout || width <= 0 || height <= 0) {
        return null
    }
    val verticalReferenceTop = (paneBounds.top - statusBars.top.coerceAtLeast(0)).coerceAtLeast(0)
    val verticalReferenceBottom = paneBounds.bottom + navigationBars.bottom.coerceAtLeast(0)
    val overlapsPaneVertically =
        maxOf(top, verticalReferenceTop) < minOf(bottom, verticalReferenceBottom)
    if (!overlapsPaneVertically) {
        return 0
    }
    val containerRight = containerSize.width.takeIf { it > 0 } ?: paneBounds.right
    val visibleRightBar = navigationBars.right.coerceAtLeast(0)
    val rightEdgeReference = (containerRight - visibleRightBar).coerceAtLeast(0)
    val isRightEdgePane = paneBounds.right >= rightEdgeReference
    val overlapsPaneHorizontally = maxOf(left, paneBounds.left) < minOf(right, paneBounds.right)
    if (!isRightEdgePane && !overlapsPaneHorizontally) {
        return 0
    }
    val physicalRight = if (right <= containerRight) {
        containerRight
    } else {
        (containerRight + visibleRightBar).coerceAtLeast(right)
    }
    if (left >= physicalRight || (!isRightEdgePane && left >= paneBounds.right)) {
        return 0
    }
    val effectivePaneRight = if (isRightEdgePane) physicalRight else paneBounds.right
    return (effectivePaneRight - left).coerceAtLeast(0)
}

private fun PlatformAvoidRect.toNonImmersiveBottomInset(
    paneBounds: EffectivePaneBounds,
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean
): Int? {
    if (isImmersiveLayout || width <= 0 || height <= 0) {
        return null
    }
    val overlapsPaneHorizontally = maxOf(left, paneBounds.left) < minOf(right, paneBounds.right)
    if (!overlapsPaneHorizontally) {
        return 0
    }
    val containerBottom = containerSize.height.takeIf { it > 0 } ?: paneBounds.bottom
    val physicalBottom = if (bottom <= containerBottom) {
        containerBottom
    } else {
        val visibleBarsHeight = statusBars.top.coerceAtLeast(0) + navigationBars.bottom.coerceAtLeast(0)
        (containerBottom + visibleBarsHeight).coerceAtLeast(bottom)
    }
    if (top >= physicalBottom) {
        return 0
    }
    return (physicalBottom - top).coerceAtLeast(0)
}

private fun PlatformAvoidRect.intersect(paneBounds: EffectivePaneBounds): IntersectRect? {
    if (width <= 0 || height <= 0) {
        return null
    }

    val intersectionLeft = maxOf(left, paneBounds.left)
    val intersectionTop = maxOf(top, paneBounds.top)
    val intersectionRight = minOf(right, paneBounds.right)
    val intersectionBottom = minOf(bottom, paneBounds.bottom)
    if (intersectionLeft >= intersectionRight || intersectionTop >= intersectionBottom) {
        return null
    }

    return IntersectRect(
        left = intersectionLeft,
        top = intersectionTop,
        right = intersectionRight,
        bottom = intersectionBottom
    )
}

private data class EffectivePaneBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    companion object {
        fun from(
            paneOffset: IntOffset,
            paneSize: IntSize,
            containerSize: IntSize
        ): EffectivePaneBounds? {
            if (paneSize.width <= 0 || paneSize.height <= 0) {
                return null
            }

            val rawLeft = paneOffset.x
            val rawTop = paneOffset.y
            val rawRight = rawLeft + paneSize.width
            val rawBottom = rawTop + paneSize.height
            val containerRight = if (containerSize.width > 0) containerSize.width else rawRight
            val containerBottom = if (containerSize.height > 0) containerSize.height else rawBottom

            val left = maxOf(rawLeft, 0)
            val top = maxOf(rawTop, 0)
            val right = minOf(rawRight, containerRight)
            val bottom = minOf(rawBottom, containerBottom)
            if (left >= right || top >= bottom) {
                return null
            }

            return EffectivePaneBounds(left = left, top = top, right = right, bottom = bottom)
        }
    }
}

private data class IntersectRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)
