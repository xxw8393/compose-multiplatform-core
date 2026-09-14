/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.window

import androidx.compose.runtime.Composable


// AvoidAreaType matches HarmonyOS native AvoidAreaType, defining system UI regions to avoid.
enum class AvoidAreaType {
    // System status bar and other fixed system UI.
    TYPE_SYSTEM,
    // Screen notch or hole punch cutout area.
    TYPE_CUTOUT,
    // System gesture area reserved for edge swipe, etc.
    TYPE_SYSTEM_GESTURE,
    // Soft keyboard area when shown.
    TYPE_KEYBOARD,
    // Bottom navigation indicator bar.
    TYPE_NAVIGATION_INDICATOR
}

// AvoidRect values are in px, matching HarmonyOS native AvoidArea API.
data class AvoidRect(
    val left: Int = 0,
    val top: Int = 0,
    val width: Int = 0,
    val height: Int = 0
)

// AvoidArea values are in px, matching HarmonyOS native AvoidArea API.
data class AvoidArea(
    val visible: Boolean = false,
    val topRect: AvoidRect = AvoidRect(),
    val leftRect: AvoidRect = AvoidRect(),
    val rightRect: AvoidRect = AvoidRect(),
    val bottomRect: AvoidRect = AvoidRect()
) {
    companion object {
        val Zero = AvoidArea()
    }
}

/**
 * Get window avoid area information
 *
 * Returns the avoid area data for the given type. Values are in px.
 * On platforms that don't support this API, returns AvoidArea.Zero.
 *
 * @param type: The avoid area type to query
 * @return AvoidArea: Avoid area data
 */
@Composable
expect fun rememberWindowAvoidArea(type: AvoidAreaType): AvoidArea