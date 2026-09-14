/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.ui.adaptive.sidebar.internal.AnimationController
import androidx.compose.ui.adaptive.sidebar.internal.GestureHandler
import androidx.compose.ui.adaptive.sidebar.internal.LayoutCalculator
import androidx.compose.ui.adaptive.sidebar.internal.utils.DisplayModeCalculator
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Default icons for the sidebar control button. */
object DefaultIcons {
    val Menu: ImageVector by lazy {
        ImageVector.Builder("DefaultMenu", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 6f); horizontalLineTo(21f); verticalLineTo(8f); horizontalLineTo(3f); close()
                moveTo(3f, 11f); horizontalLineTo(21f); verticalLineTo(13f); horizontalLineTo(3f); close()
                moveTo(3f, 16f); horizontalLineTo(21f); verticalLineTo(18f); horizontalLineTo(3f); close()
            }
        }.build()
    }
    val Close: ImageVector by lazy {
        ImageVector.Builder("DefaultClose", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(19f, 6.41f); lineTo(17.59f, 5f); lineTo(12f, 10.59f)
                lineTo(6.41f, 5f); lineTo(5f, 6.41f); lineTo(10.59f, 12f)
                lineTo(5f, 17.59f); lineTo(6.41f, 19f); lineTo(12f, 13.41f)
                lineTo(17.59f, 19f); lineTo(19f, 17.59f); lineTo(13.41f, 12f); close()
            }
        }.build()
    }
    /** Arrow-left icon, used as switching/transition indicator. */
    val ArrowLeft: ImageVector by lazy {
        ImageVector.Builder("DefaultArrowLeft", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(15.41f, 7.41f); lineTo(14f, 6f); lineTo(8f, 12f)
                lineTo(14f, 18f); lineTo(15.41f, 16.59f); lineTo(10.83f, 12f); close()
            }
        }.build()
    }
}

/** Whether the sidebar is on the physical left edge of the container. */
private fun isSidebarOnPhysicalLeft(
    sideBarPosition: SideBarPosition,
    layoutDirection: LayoutDirection,
): Boolean = when (layoutDirection) {
    LayoutDirection.Ltr -> sideBarPosition == SideBarPosition.Start
    LayoutDirection.Rtl -> sideBarPosition == SideBarPosition.End
}

/** Maps physical sidebar edge to gesture / slide direction. */
private fun gesturePositionFor(sidebarOnLeft: Boolean): SideBarPosition =
    if (sidebarOnLeft) SideBarPosition.Start else SideBarPosition.End

/**
 * Sidebar container component, matching HarmonyOS SideBarContainer capabilities.
 *
 * @param modifier Modifier for the container
 * @param type Display type (Embed/Overlay/Auto)
 * @param state State holder, contains showSideBar and width state
 * @param showControlButton Whether to show the toggle button
 * @param sideBarPosition Sidebar position (Start/End)
 * @param divider Divider style configuration, null to hide
 * @param controlButton Control button style configuration
 * @param onChange Callback when sidebar visibility changes
 * @param sideBarContent Sidebar content slot
 * @param content Main content slot
 */
@Composable
fun SideBarContainer(
    modifier: Modifier = Modifier,
    type: SideBarContainerType = SideBarContainerType.Embed,
    state: SideBarContainerState = rememberSideBarContainerState(),
    showControlButton: Boolean = true,
    sideBarPosition: SideBarPosition = SideBarPosition.Start,
    divider: DividerStyle? = null,
    controlButton: ButtonStyle = ButtonStyle(),
    onChange: ((Boolean) -> Unit)? = null,
    sideBarContent: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    val layoutCalculator = remember { LayoutCalculator() }
    val animationController = remember { AnimationController() }

    val layoutDirection = LocalLayoutDirection.current
    val sidebarOnLeft = isSidebarOnPhysicalLeft(sideBarPosition, layoutDirection)
    val gesturePosition = gesturePositionFor(sidebarOnLeft)

    // Track whether this is the first composition to suppress initial onChange
    val isFirstComposition = remember { mutableStateOf(true) }
    LaunchedEffect(state.showSideBar) {
        if (isFirstComposition.value) {
            isFirstComposition.value = false
        } else {
            onChange?.invoke(state.showSideBar)
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerWidth = maxWidth

        val displayMode = layoutCalculator.calculateDisplayMode(
            containerWidth = containerWidth,
            type = type,
            minSideBarWidth = state.minSideBarWidth,
            minContentWidth = state.minContentWidth,
            showSideBar = state.showSideBar
        )

        val sideBarWidth = layoutCalculator.calculateSideBarWidth(
            currentWidth = state.currentSideBarWidth,
            minWidth = state.minSideBarWidth,
            maxWidth = state.maxSideBarWidth,
            containerWidth = containerWidth,
            contentMinWidth = state.minContentWidth,
            mode = displayMode,
            isDragging = state.isDragging
        )

        val contentWidth = layoutCalculator.calculateContentWidth(
            containerWidth = containerWidth,
            sideBarWidth = sideBarWidth,
            showSideBar = state.showSideBar,
            mode = displayMode
        )

        val animatedSideBarWidth by animationController.animateSideBarWidth(
            targetWidth = sideBarWidth,
            showSideBar = state.showSideBar && DisplayModeCalculator.isVisible(displayMode),
            isDragging = state.isDragging
        )

        val maskAlpha by animationController.animateOverlayVisibility(
            visible = state.showSideBar && DisplayModeCalculator.isOverlayMode(displayMode)
        )

        // ADAPTIVE trigger: when Auto mode causes visibility change due to container width
        if (type == SideBarContainerType.Auto) {
            val isVisible = DisplayModeCalculator.isVisible(displayMode)
            LaunchedEffect(isVisible) {
                if (!isFirstComposition.value && isVisible != state.showSideBar) {
                    state.setSideBarVisible(isVisible)
                }
            }
        }

        val gestureHandler = remember(state, gesturePosition) {
            GestureHandler(
                state = state,
                position = gesturePosition,
                onAutoHide = { state.setSideBarVisible(false) }
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            // Crossfade between Embed and Overlay layouts for smooth mode transition
            val isEmbed = DisplayModeCalculator.isEmbedMode(displayMode)
            Crossfade(targetState = isEmbed, label = "modeTransition") { embedMode ->
                if (embedMode) {
                    // Embed mode: Row layout
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (sideBarPosition == SideBarPosition.Start) {
                            SideBarContent(
                                visible = state.showSideBar && DisplayModeCalculator.isVisible(displayMode),
                                width = animatedSideBarWidth,
                                displayMode = displayMode,
                                position = gesturePosition,
                                animationController = animationController,
                                content = sideBarContent
                            )
                            if (state.showSideBar && divider != null) {
                                DividerContent(divider = divider, gestureHandler = gestureHandler)
                            }
                        }

                        Box(modifier = Modifier.width(contentWidth).fillMaxHeight()) {
                            content()
                        }

                        if (sideBarPosition == SideBarPosition.End) {
                            if (state.showSideBar && divider != null) {
                                DividerContent(divider = divider, gestureHandler = gestureHandler)
                            }
                            SideBarContent(
                                visible = state.showSideBar && DisplayModeCalculator.isVisible(displayMode),
                                width = animatedSideBarWidth,
                                displayMode = displayMode,
                                position = gesturePosition,
                                animationController = animationController,
                                content = sideBarContent
                            )
                        }
                    }
                } else {
                    // Overlay mode: stacked layout
                    Box(modifier = Modifier.fillMaxSize()) { content() }

                    if (maskAlpha > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = maskAlpha))
                                .then(gestureHandler.createMaskClickModifier())
                        )
                    }

                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = if (sidebarOnLeft) {
                            AbsoluteAlignment.CenterLeft
                        } else {
                            AbsoluteAlignment.CenterRight
                        }
                    ) {
                        SideBarContent(
                            visible = state.showSideBar && DisplayModeCalculator.isVisible(displayMode),
                            width = animatedSideBarWidth,
                            displayMode = displayMode,
                            position = gesturePosition,
                            animationController = animationController,
                            content = sideBarContent
                        )
                    }
                }
            }

            // Control button: always on top layer with absolute positioning
            if (showControlButton) {
                // Detect if sidebar animation is in progress
                val isAnimating = animatedSideBarWidth != sideBarWidth &&
                    animatedSideBarWidth != 0.dp && !state.isDragging
                ControlButtonContent(
                    sidebarOnLeft = sidebarOnLeft,
                    buttonStyle = controlButton,
                    showSideBar = state.showSideBar,
                    isAnimating = isAnimating,
                    onClick = { state.toggleSideBar() }
                )
            }
        }
    }
}

@Composable
private fun SideBarContent(
    visible: Boolean,
    width: Dp,
    displayMode: DisplayMode,
    position: SideBarPosition,
    animationController: AnimationController,
    content: @Composable () -> Unit
) {
    if (DisplayModeCalculator.isEmbedMode(displayMode)) {
        // Embed mode: animate width (0 when hidden, target when visible)
        if (width > 0.dp && visible) {
            Box(modifier = Modifier.width(width).fillMaxHeight()) { content() }
        }
    } else {
        // Overlay mode: slide animation
        AnimatedVisibility(
            visible = visible,
            enter = animationController.animateSideBarSlide(position = position),
            exit = animationController.animateSideBarSlideOut(position = position)
        ) {
            Box(modifier = Modifier.width(width).fillMaxHeight()) { content() }
        }
    }
}

@Composable
private fun DividerContent(divider: DividerStyle, gestureHandler: GestureHandler) {
    val hotZoneWidth = maxOf(divider.strokeWidth, divider.touchSlop)
    Box(
        modifier = Modifier
            .width(hotZoneWidth)
            .fillMaxHeight()
            .padding(top = divider.startMargin, bottom = divider.endMargin)
            .then(gestureHandler.createDragModifier()),
        contentAlignment = Alignment.Center
    ) {
        Box(modifier = Modifier.width(divider.strokeWidth).fillMaxHeight().background(divider.color))
    }
}

@Composable
private fun SafeIconRenderer(
    iconResource: IconResource,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    when (iconResource) {
        is IconResource.Default -> {
            Image(
                painter = rememberVectorPainter(DefaultIcons.Menu),
                contentDescription = contentDescription,
                modifier = modifier,
                colorFilter = ColorFilter.tint(Color.Black)
            )
        }
        is IconResource.Vector -> {
            Image(
                painter = rememberVectorPainter(iconResource.vector),
                contentDescription = contentDescription,
                modifier = modifier,
                colorFilter = ColorFilter.tint(Color.Black)
            )
        }
        is IconResource.Custom -> {
            var hasError by remember { mutableStateOf(false) }
            if (!hasError) {
                LaunchedEffect(iconResource.painter) {
                    try { iconResource.painter.intrinsicSize } catch (_: Exception) { hasError = true }
                }
                if (!hasError) {
                    Image(painter = iconResource.painter, contentDescription = contentDescription, modifier = modifier)
                }
            }
            if (hasError) {
                Image(
                    painter = rememberVectorPainter(DefaultIcons.Menu),
                    contentDescription = contentDescription,
                    modifier = modifier,
                    colorFilter = ColorFilter.tint(Color.Black)
                )
            }
        }
    }
}

@Composable
private fun ControlButtonContent(
    sidebarOnLeft: Boolean,
    buttonStyle: ButtonStyle,
    showSideBar: Boolean,
    isAnimating: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .wrapContentSize(
                align = if (sidebarOnLeft) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight
            )
            .offset(
                x = if (sidebarOnLeft) buttonStyle.left else -buttonStyle.left,
                y = buttonStyle.top
            )
    ) {
        Spacer(
            modifier = Modifier
                .size(width = buttonStyle.width, height = buttonStyle.height)
                .clickable(
                    onClick = onClick,
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                )
        )
        Box(
            modifier = Modifier.size(width = buttonStyle.width, height = buttonStyle.height),
            contentAlignment = Alignment.Center
        ) {
            val icons = buttonStyle.icons ?: ButtonIcons.default()
            val currentIcon = when {
                isAnimating -> icons.switching
                showSideBar -> icons.shown
                else -> icons.hidden
            }
            val iconSize = Modifier.size(buttonStyle.width * 0.8f, buttonStyle.height * 0.8f)
            SafeIconRenderer(
                iconResource = currentIcon,
                contentDescription = when {
                    isAnimating -> "Sidebar transitioning"
                    showSideBar -> "Hide sidebar"
                    else -> "Show sidebar"
                },
                modifier = iconSize
            )
        }
    }
}
