/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.LocalSplitPaneContentOffset
import androidx.compose.ui.LocalSplitPaneContentSize
import androidx.compose.ui.LocalSplitPaneContainerOffset
import androidx.compose.ui.LocalSplitPaneContainerSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.LocalPopupHostBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry

private val SplitDividerColorLight: Color = Color(0x33000000)
private val SplitDividerColorDark: Color = Color(0x33FFFFFF)

/**
 * Two-pane layout used by split mode scenes.
 *
 * The home pane stays stable through [key], while the detail pane animates
 * through [AnimatedContent].
 *
 * When [SplitModeConfig.enableReducedContainerSize] is true, each pane wraps its content
 * with [ProvideReducedConfiguration] so that [androidx.compose.ui.platform.LocalWindowInfo]
 * inside the pane reports the pane size instead of the full window size.
 */
@Composable
internal fun <T : Any> TwoPaneLayout(
    homeEntry: NavEntry<T>,
    detailEntry: NavEntry<T>?,
    currentEntry: NavEntry<T>,
    layoutMode: SplitModeLayoutMode,
    placeholder: @Composable () -> Unit,
    paneOptions: SplitPaneOptions,
    paneConfigurationKey: SplitModeWindowType,
    config: SplitModeConfig,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val isDarkTheme = isSystemInDarkTheme()
    val dividerColor = config.splitDividerColor?.let { customColor ->
        if (isDarkTheme) customColor.dark ?: customColor.light ?: SplitDividerColorDark
        else customColor.light ?: customColor.dark ?: SplitDividerColorLight
    } ?: if (isDarkTheme) SplitDividerColorDark else SplitDividerColorLight
    val dividerWidth = with(density) { 1.toDp() }
    val windowSize = LocalWindowInfo.current.containerSize
    // Surface bounds are the dialog frame. Its top is below the window top.
    val hostBounds = LocalPopupHostBounds.current
    val surfaceHeight = hostBounds?.height?.takeIf { it > 0 } ?: windowSize.height
    val surfaceTop = hostBounds?.top ?: 0
    val dividerWidthPx =
        if (config.disableDivider) 0 else with(density) { dividerWidth.toPx().toInt() }
    val isTwoPane = layoutMode == SplitModeLayoutMode.TwoPane

    val isSinglePane = layoutMode == SplitModeLayoutMode.SinglePane
    val isDetailFullScreen = layoutMode == SplitModeLayoutMode.DetailFullScreen
    var snappedRatio by remember(paneOptions, paneConfigurationKey, isTwoPane) {
        mutableStateOf(
            if (paneOptions.isDraggable) SplitModeConfig.SPLIT_RATIO else clampSplitRatio(paneOptions.ratio)
        )
    }
    var previewRatio by remember(paneOptions, paneConfigurationKey, isTwoPane) {
        mutableStateOf(snappedRatio)
    }
    var isDragging by remember(paneOptions, paneConfigurationKey, isTwoPane) {
        mutableStateOf(false)
    }

    // A size change is a new measurement boundary. Keep a confirmed snap point, but never
    // carry an in-progress pointer preview across a fold, rotation, or resize.
    LaunchedEffect(windowSize.width, paneConfigurationKey, isTwoPane) {
        previewRatio = snappedRatio
        isDragging = false
    }

    val effectiveRatio =
        if (isTwoPane && paneOptions.isDraggable) {
            if (isDragging) previewRatio else snappedRatio
        } else {
            clampSplitRatio(paneOptions.ratio)
        }
    val showHomeInSinglePane = isSinglePane && currentEntry.contentKey == homeEntry.contentKey
    val showDetailInSinglePane = isSinglePane && !showHomeInSinglePane
    val targetDividerWidth = if (isTwoPane && !config.disableDivider) dividerWidth else 0.dp


    var previousLayoutMode by remember { mutableStateOf(layoutMode) }
    val closingSplitToSinglePane =
        previousLayoutMode == SplitModeLayoutMode.TwoPane &&
            layoutMode == SplitModeLayoutMode.SinglePane
    val homeWidthAnimation = if (isDragging) snap<Dp>() else tween(durationMillis = 260)
    val detailWidthAnimation = if (isDragging) snap<Dp>() else tween(durationMillis = 260)
    val dividerWidthAnimation = tween<Dp>(durationMillis = 180)
    val animatedDividerWidth by animateDpAsState(
        targetValue = targetDividerWidth,
        animationSpec = dividerWidthAnimation,
        label = "split_divider_width"
    )
    SideEffect {
        previousLayoutMode = layoutMode
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Use actual container constraints instead of window size so that inner NavDisplays
        // (selected via homeNavigationId) compute pane widths from their real container size,
        // not the full window. For the outer NavDisplay, fillMaxSize makes constraints == window
        // size, so behavior is unchanged.
        // Guard against unbounded constraints (e.g. inside scrollable containers) by falling back
        // to window size, matching the original behavior.
        val containerWidthPx = if (maxWidth.value.isFinite()) with(density) { maxWidth.toPx().toInt() } else windowSize.width
        val containerHeightPx = if (maxHeight.value.isFinite()) with(density) { maxHeight.toPx().toInt() } else windowSize.height
        val containerWidth = if (maxWidth.value.isFinite()) maxWidth else with(density) { windowSize.width.toDp() }
        val paneHeightPx = containerHeightPx
        val splitHomeWidthPx = (containerWidthPx * effectiveRatio).toInt()
        val splitDetailWidthPx = maxOf(0, containerWidthPx - splitHomeWidthPx - dividerWidthPx)

        val targetHomePaneWidthPx =
            when {
                isDetailFullScreen || showDetailInSinglePane -> 0
                showHomeInSinglePane -> containerWidthPx
                else -> splitHomeWidthPx
            }
        val targetDetailPaneWidthPx =
            when {
                isDetailFullScreen || showDetailInSinglePane -> containerWidthPx
                showHomeInSinglePane -> 0
                else -> splitDetailWidthPx
            }
        val targetHomePaneWidth = with(density) { targetHomePaneWidthPx.toDp() }
        val targetDetailPaneWidth = with(density) { targetDetailPaneWidthPx.toDp() }

        val animatedHomePaneWidth by animateDpAsState(
            targetValue = targetHomePaneWidth,
            animationSpec = homeWidthAnimation,
            label = "split_home_width"
        )
        val animatedDetailPaneWidth by animateDpAsState(
            targetValue = targetDetailPaneWidth,
            animationSpec = detailWidthAnimation,
            label = "split_detail_width"
        )

        val homePaneWidth =
            if (closingSplitToSinglePane && showDetailInSinglePane) {
                0.dp
            } else {
                animatedHomePaneWidth
            }
        val detailPaneWidth =
            if (closingSplitToSinglePane && showHomeInSinglePane) {
                0.dp
            } else {
                animatedDetailPaneWidth
            }
        val dividerPaneWidth =
            if (homePaneWidth == 0.dp || detailPaneWidth == 0.dp) {
                0.dp
            } else {
                animatedDividerWidth
            }
        val homePaneWidthForConfig = with(density) { homePaneWidth.toPx().toInt() }
        val detailPaneWidthForConfig = with(density) { detailPaneWidth.toPx().toInt() }
        val keepHomeMeasuredAtSplitWidth =
            !showHomeInSinglePane &&
                !showDetailInSinglePane &&
                homePaneWidthForConfig < splitHomeWidthPx
        val homeContentWidthPx =
            if (keepHomeMeasuredAtSplitWidth) splitHomeWidthPx else homePaneWidthForConfig
        val homeContentWidth =
            if (keepHomeMeasuredAtSplitWidth) with(density) { homeContentWidthPx.toDp() } else null
        val shouldComposeHomePane =
            (!showDetailInSinglePane && !(isDetailFullScreen && homeEntry.contentKey == currentEntry.contentKey)) ||
                homePaneWidth > 0.dp
        val shouldComposeDetailPane =
            isDetailFullScreen || showDetailInSinglePane ||
                layoutMode == SplitModeLayoutMode.TwoPane ||
                detailPaneWidth > 0.dp

    // ── LinkedPaneStripHost state ──────────────────────────────────────────────
    var savedHomeEntry by remember { mutableStateOf(homeEntry) }
    var savedDetailEntry by remember { mutableStateOf(detailEntry) }
    var heldStrip by remember { mutableStateOf<LinkedPaneStrip<T>?>(null) }
    val stripAnimatable = remember { Animatable(1f) }

    LaunchedEffect(homeEntry.contentKey, detailEntry?.contentKey) {
        val prevHome = savedHomeEntry
        val prevDetail = savedDetailEntry
        val keysChanged = prevHome.contentKey != homeEntry.contentKey ||
            prevDetail?.contentKey != detailEntry?.contentKey
        if (keysChanged) {
            if (layoutMode == SplitModeLayoutMode.TwoPane) {
                val isReplaceTrans = config.isShoppingMode && (
                    (prevDetail != null && isTransPage(prevDetail, config)) ||
                    (detailEntry != null && isTransPage(detailEntry, config))
                )
                val leftInteracted =
                    SplitModePaneNavigationTracker.peekRecentInteractionPane() == SplitPane.Left
                val snapshot = SplitPaneSnapshot(
                    previousLeft = prevHome,
                    previousRight = prevDetail,
                    currentLeft = homeEntry,
                    currentRight = detailEntry,
                    isReplaceTransition = isReplaceTrans,
                    leftPaneInteracted = leftInteracted,
                )
                val motion = detectSplitPaneMotion(snapshot)
                val strip = linkedPaneStripOrNull(
                    motion, prevHome, prevDetail, homeEntry, detailEntry,
                )
                if (strip != null) {
                    heldStrip = strip
                    try {
                        stripAnimatable.snapTo(0f)
                        stripAnimatable.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
                    } finally {
                        // animateTo is cancellable: when the keys change mid-animation the
                        // LaunchedEffect is cancelled and this line is the only place that
                        // clears heldStrip. Without it the stale strip would keep
                        // stripActive permanently true and freeze the transition content.
                        heldStrip = null
                    }
                } else if (heldStrip != null) {
                    // Defensive: a cancelled animation that never entered try (snapTo was
                    // cancelled at its first suspension point) can leave a stale strip.
                    heldStrip = null
                    stripAnimatable.snapTo(1f)
                }
            }
            savedHomeEntry = homeEntry
            savedDetailEntry = detailEntry
        }
    }

    val stripActive = heldStrip != null && stripAnimatable.value < 1f
    val stripProgress = stripAnimatable.value

    val enterSlideAnimatable = remember { Animatable(1f) }
    LaunchedEffect(detailEntry?.contentKey) {
        if (!stripActive && layoutMode == SplitModeLayoutMode.TwoPane) {
            val prevDetail = savedDetailEntry
            val newDetail = detailEntry
            if (prevDetail != null && newDetail != null &&
                prevDetail.contentKey != newDetail.contentKey
            ) {
                enterSlideAnimatable.snapTo(0f)
                enterSlideAnimatable.animateTo(1f, tween(800, easing = FastOutSlowInEasing))
            }
        }
    }
    val enterSlideOffset = if (enterSlideAnimatable.value < 1f && !stripActive) {
        val slidePx = (splitDetailWidthPx * (1f - enterSlideAnimatable.value)).toInt()
        with(density) { slidePx.toDp() }
    } else 0.dp

    Box(modifier = Modifier.fillMaxSize()) {
        val strip = heldStrip
        if (stripActive && strip != null) {
            val placement = linkedPaneStripPlacement(
                progress = stripProgress,
                homeWidth = splitHomeWidthPx,
                detailWidth = splitDetailWidthPx,
                dividerWidth = dividerWidthPx,
                isPush = strip.isPush,
            )
            if (placement.firstWidth > 0) {
                PaneBox(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = with(density) { placement.firstOffset.toDp() })
                        .width(with(density) { placement.firstWidth.toDp() })
                        .fillMaxHeight()
                        .clipToBounds(),
                    enableReducedContainerSize = config.enableReducedContainerSize,
                    paneWidthPx = placement.firstWidth,
                    paneHeightPx = paneHeightPx,
                    originalWidthPx = windowSize.width,
                    originalHeightPx = windowSize.height,
                ) {
                    key(strip.first.contentKey) {
                        strip.first.Content()
                    }
                }
            }
            if (placement.secondWidth > 0) {
                PaneBox(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = with(density) { placement.secondOffset.toDp() })
                        .width(with(density) { placement.secondWidth.toDp() })
                        .fillMaxHeight()
                        .clipToBounds(),
                    enableReducedContainerSize = config.enableReducedContainerSize,
                    paneWidthPx = placement.secondWidth,
                    paneHeightPx = paneHeightPx,
                    originalWidthPx = windowSize.width,
                    originalHeightPx = windowSize.height,
                ) {
                    key(strip.second.contentKey) {
                        strip.second.Content()
                    }
                }
            }
            if (placement.thirdWidth > 0 && placement.thirdOffset < windowSize.width) {
                PaneBox(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = with(density) { placement.thirdOffset.toDp() })
                        .width(with(density) { placement.thirdWidth.toDp() })
                        .fillMaxHeight()
                        .clipToBounds(),
                    enableReducedContainerSize = config.enableReducedContainerSize,
                    paneWidthPx = placement.thirdWidth,
                    paneHeightPx = paneHeightPx,
                    originalWidthPx = windowSize.width,
                    originalHeightPx = windowSize.height,
                ) {
                    key(strip.third.contentKey) {
                        strip.third.Content()
                    }
                }
            }
            if (placement.secondWidth > 0 && placement.thirdWidth > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = with(density) {
                            (placement.secondOffset + placement.secondWidth).toDp()
                        })
                        .width(dividerWidth)
                        .fillMaxHeight()
                        .drawBehind { drawRect(dividerColor) }
                )
            }
        } else {
            // Pre-compute right pane size and offset from effectiveRatio at layout time so that
            // dialogs opened on the first frame already center correctly in the right pane,
        // without waiting for onSizeChanged / onGloballyPositioned callbacks.
        val precomputedRightPaneSize: IntSize
        val precomputedRightPaneOffset: IntOffset
        when {
            layoutMode == SplitModeLayoutMode.TwoPane -> {
                // The sheet is centered in this height, then shifted by the surface top.
                // Height must be the surface, and Y the surface origin, or the sheet sits high.
                precomputedRightPaneSize = IntSize(splitDetailWidthPx, surfaceHeight)
                precomputedRightPaneOffset = IntOffset(splitHomeWidthPx + dividerWidthPx, surfaceTop)
            }
            isDetailFullScreen || showDetailInSinglePane -> {
                precomputedRightPaneSize = IntSize(containerWidthPx, surfaceHeight)
                precomputedRightPaneOffset = IntOffset(0, surfaceTop)
            }
            else -> {
                precomputedRightPaneSize = IntSize.Zero
                precomputedRightPaneOffset = IntOffset.Zero
            }
        }

        // rightPaneSize / rightPaneOffset are kept in state so that animated width changes
        // (e.g. fold/unfold transitions) are reflected after the first frame.
        var leftPaneSize by remember {
            mutableStateOf(IntSize(targetHomePaneWidthPx, paneHeightPx))
        }
        var leftPaneOffset by remember { mutableStateOf(IntOffset.Zero) }
        var rightPaneSize by remember { mutableStateOf(precomputedRightPaneSize) }
        var rightPaneOffset by remember { mutableStateOf(precomputedRightPaneOffset) }

        // Sync precomputed values into state whenever layout mode or window size changes,
        // so the first frame of any new layout mode is always correct.
        SideEffect {
            leftPaneSize = IntSize(targetHomePaneWidthPx, paneHeightPx)
            rightPaneSize = precomputedRightPaneSize
            rightPaneOffset = precomputedRightPaneOffset
        }

        if (shouldComposeHomePane) {
            // Home pane also receives right-pane size/offset so its dialogs center in the right pane.
            PaneBox(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(homePaneWidth)
                    .fillMaxHeight()
                    .trackSplitPaneInteractions(SplitPane.Left)
                    .onSizeChanged { leftPaneSize = it }
                    .onGloballyPositioned { coords ->
                        val pos = coords.positionInWindow()
                        leftPaneOffset = IntOffset(pos.x.toInt(), pos.y.toInt())
                    },
                enableReducedContainerSize = config.enableReducedContainerSize,
                paneWidthPx = homePaneWidthForConfig,
                contentWidth = homeContentWidth,
                contentPaneWidthPx = homeContentWidthPx,
                paneHeightPx = paneHeightPx,
                originalWidthPx = windowSize.width,
                originalHeightPx = windowSize.height,
                splitPaneContainerSize = rightPaneSize,
                splitPaneContainerOffset = rightPaneOffset,
                splitPaneContentSize = leftPaneSize,
                splitPaneContentOffset = leftPaneOffset
            ) {
                key(homeEntry.contentKey) {
                    homeEntry.Content()
                }
            }
        }

        if (dividerPaneWidth > 0.dp) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = homePaneWidth)
                    .width(dividerPaneWidth)
                    .fillMaxHeight()
                    .drawBehind {
                        drawRect(dividerColor)
                    }
            )
        }

        if (shouldComposeDetailPane) {
            PaneBox(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(x = enterSlideOffset)
                    .width(detailPaneWidth.coerceAtLeast(0.dp).coerceAtMost(containerWidth))
                    .fillMaxHeight()
                    .trackSplitPaneInteractions(SplitPane.Right)
                    .onSizeChanged { rightPaneSize = it }
                    .onGloballyPositioned { coords ->
                        val pos = coords.positionInWindow()
                        rightPaneOffset = IntOffset(pos.x.toInt(), pos.y.toInt())
                    },
                enableReducedContainerSize = config.enableReducedContainerSize,
                paneWidthPx = detailPaneWidthForConfig,
                paneHeightPx = paneHeightPx,
                originalWidthPx = windowSize.width,
                originalHeightPx = windowSize.height,
                splitPaneContainerSize = rightPaneSize,
                splitPaneContainerOffset = rightPaneOffset,
                splitPaneContentSize = rightPaneSize,
                splitPaneContentOffset = rightPaneOffset
            ) {
                when {
                    isDetailFullScreen -> {
                        val fullscreenEntry = detailEntry ?: currentEntry
                        key(fullscreenEntry.contentKey) {
                            fullscreenEntry.Content()
                        }
                    }
                    showDetailInSinglePane -> {
                        key(currentEntry.contentKey) {
                            currentEntry.Content()
                        }
                    }
                    else -> {
                        // Shopping mode: skip AnimatedContent to avoid key conflict when
                        // old right page becomes new left page (decorator's key(contentKey)
                        // would appear in both home pane and AnimatedContent exiting content).
                        if (detailEntry != null) {
                            detailEntry.Content()
                        } else {
                            placeholder()
                        }
                    }
                }
            }
        }
        }

        val canDragDivider = isTwoPane && paneOptions.isDraggable && dividerPaneWidth > 0.dp
        if (canDragDivider) {
            val dragHotzoneWidth = 24.dp
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = homePaneWidth - (dragHotzoneWidth - dividerPaneWidth) / 2)
                    .width(dragHotzoneWidth)
                    .fillMaxHeight()
                    .pointerInput(paneOptions, paneConfigurationKey, containerWidthPx) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                previewRatio = snappedRatio
                                isDragging = true
                            },
                            onDragEnd = {
                                snappedRatio = snapSplitRatio(previewRatio)
                                previewRatio = snappedRatio
                                isDragging = false
                            },
                            onDragCancel = {
                                previewRatio = snappedRatio
                                isDragging = false
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                if (containerWidthPx > 0) {
                                    previewRatio = clampSplitRatio(
                                        previewRatio + dragAmount / containerWidthPx.toFloat()
                                    )
                                }
                            },
                        )
                    }
            )
        }
    }
    }
}

/**
 * A pane container that always wraps content with [ProvideReducedConfiguration] to keep
 * the Composable structure stable across frames.
 *
 * When [enableReducedContainerSize] is true, provides the actual pane pixel dimensions
 * computed from the window size and split ratio. Otherwise falls back to the original
 * window size so behaviour is unchanged.
 */
@Composable
private fun PaneBox(
    modifier: Modifier,
    enableReducedContainerSize: Boolean,
    paneWidthPx: Int,
    contentWidth: Dp? = null,
    contentPaneWidthPx: Int = paneWidthPx,
    paneHeightPx: Int,
    originalWidthPx: Int,
    originalHeightPx: Int,
    splitPaneContainerSize: IntSize = IntSize.Zero,
    splitPaneContainerOffset: IntOffset = IntOffset.Zero,
    splitPaneContentSize: IntSize = IntSize.Zero,
    splitPaneContentOffset: IntOffset = IntOffset.Zero,
    content: @Composable () -> Unit
) {
    val effectiveWidthPx = if (enableReducedContainerSize) contentPaneWidthPx else originalWidthPx
    val effectiveHeightPx = if (enableReducedContainerSize) paneHeightPx else originalHeightPx
    Box(modifier.clipToBounds()) {
        val contentModifier =
            if (contentWidth != null) {
                Modifier
                    .requiredWidth(contentWidth)
                    .fillMaxHeight()
            } else {
                Modifier.fillMaxSize()
            }
        CompositionLocalProvider(
            LocalSplitPaneContainerSize provides splitPaneContainerSize,
            LocalSplitPaneContainerOffset provides splitPaneContainerOffset,
            LocalSplitPaneContentSize provides splitPaneContentSize,
            LocalSplitPaneContentOffset provides splitPaneContentOffset,
        ) {
            Box(contentModifier) {
                ProvideReducedConfiguration(
                    paneWidthPx = effectiveWidthPx,
                    paneHeightPx = effectiveHeightPx
                ) {
                    content()
                }
            }
        }
    }
}

/** Default placeholder shown when no detail page is available. */
@Composable
internal fun DefaultPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.White) },
        contentAlignment = Alignment.Center
    ) {
        SplitModePlaceholderIcon(
            modifier = Modifier
                .size(64.dp)
                .alpha(1.0f)
        )
    }
}

/**
 * Provides a reduced container size for parallel view split mode.
 *
 * Replaces [LocalWindowInfo.containerSize] with the actual pane size so that
 * components inside the pane perceive the pane width instead of the full window width.
 */
@Composable
private fun ProvideReducedConfiguration(
    paneWidthPx: Int,
    paneHeightPx: Int,
    content: @Composable () -> Unit
) {
    val originalWindowInfo = LocalWindowInfo.current
    val reducedWindowInfo = remember(originalWindowInfo, paneWidthPx, paneHeightPx) {
        ReducedWindowInfo(
            original = originalWindowInfo,
            reducedSize = IntSize(width = paneWidthPx, height = paneHeightPx)
        )
    }
    CompositionLocalProvider(LocalWindowInfo provides reducedWindowInfo) {
        content()
    }
}

private class ReducedWindowInfo(
    private val original: WindowInfo,
    private val reducedSize: IntSize
) : WindowInfo {
    override val isWindowFocused: Boolean get() = original.isWindowFocused
    override val keyboardModifiers: PointerKeyboardModifiers get() = original.keyboardModifiers
    override val containerSize: IntSize get() = reducedSize

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReducedWindowInfo) return false
        return original === other.original && reducedSize == other.reducedSize
    }

    override fun hashCode(): Int {
        var result = reducedSize.hashCode()
        result = 31 * result + original.hashCode()
        return result
    }
}
