/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.sidebar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Display type for SideBarContainer, matching HarmonyOS SideBarContainerType. */
enum class SideBarContainerType {
    /** Sidebar and content side by side; auto-switches to Overlay when container is too narrow. */
    Embed,
    /** Sidebar overlays content without affecting content width. */
    Overlay,
    /** Automatically switches between Embed and Overlay based on container width breakpoint. */
    Auto
}

/** Sidebar position, matching HarmonyOS SideBarPosition. */
enum class SideBarPosition { Start, End }

/** Internal display mode computed from type + state. */
internal enum class DisplayMode {
    EmbedVisible, EmbedHidden, OverlayVisible, OverlayHidden
}

/**
 * Divider style configuration, matching HarmonyOS DividerStyle.
 *
 * @param strokeWidth visible line width of the divider
 * @param color divider color
 * @param startMargin top margin of the divider
 * @param endMargin bottom margin of the divider
 * @param touchSlop horizontal touch-target width of the drag hot zone; the visible line is
 *   centered inside this hot zone. Defaults to 8dp; NavigationSplitContainer uses 21dp to match
 *   HarmonyOS spec.
 */
data class DividerStyle(
    val strokeWidth: Dp = 1.dp,
    val color: Color = Color.Black.copy(alpha = 0.03f),
    val startMargin: Dp = 0.dp,
    val endMargin: Dp = 0.dp,
    val touchSlop: Dp = 8.dp
) {
    init {
        require(strokeWidth >= 0.dp) { "strokeWidth must be >= 0.dp, was $strokeWidth" }
        require(startMargin >= 0.dp) { "startMargin must be >= 0.dp, was $startMargin" }
        require(endMargin >= 0.dp) { "endMargin must be >= 0.dp, was $endMargin" }
        require(touchSlop >= 0.dp) { "touchSlop must be >= 0.dp, was $touchSlop" }
    }
}

/** Control button style configuration, matching HarmonyOS ButtonStyle. */
data class ButtonStyle(
    val left: Dp = 16.dp,
    val top: Dp = 48.dp,
    val width: Dp = 24.dp,
    val height: Dp = 24.dp,
    val icons: ButtonIcons? = null
) {
    init {
        require(left >= 0.dp) { "left must be >= 0.dp" }
        require(top >= 0.dp) { "top must be >= 0.dp" }
        require(width > 0.dp) { "width must be > 0.dp" }
        require(height > 0.dp) { "height must be > 0.dp" }
    }
}

/** Icon resource types for the control button. */
sealed class IconResource {
    object Default : IconResource()
    data class Vector(val vector: ImageVector) : IconResource()
    data class Custom(val painter: Painter) : IconResource()
}

/** Button icon pair for shown/hidden/switching states. */
data class ButtonIcons(
    val shown: IconResource = IconResource.Default,
    val hidden: IconResource = IconResource.Default,
    val switching: IconResource = IconResource.Default
) {
    companion object {
        fun default() = ButtonIcons()
        fun vector(shown: ImageVector, hidden: ImageVector = shown, switching: ImageVector = shown) = ButtonIcons(
            shown = IconResource.Vector(shown),
            hidden = IconResource.Vector(hidden),
            switching = IconResource.Vector(switching)
        )
        fun custom(shown: Painter, hidden: Painter = shown, switching: Painter = shown) = ButtonIcons(
            shown = IconResource.Custom(shown),
            hidden = IconResource.Custom(hidden),
            switching = IconResource.Custom(switching)
        )
    }
}
