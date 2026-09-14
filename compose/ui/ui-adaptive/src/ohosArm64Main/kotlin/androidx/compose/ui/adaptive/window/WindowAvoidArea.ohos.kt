/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.platform.PlatformInsetsHolder

@OptIn(InternalComposeApi::class)
@Composable
actual fun rememberWindowAvoidArea(type: AvoidAreaType): AvoidArea {
    val holder = PlatformInsetsHolder.current()
    val rawArea = when (type) {
        AvoidAreaType.TYPE_SYSTEM -> holder.statusBarArea
        AvoidAreaType.TYPE_CUTOUT -> holder.displayCutoutArea
        AvoidAreaType.TYPE_SYSTEM_GESTURE -> holder.systemGestureArea
        AvoidAreaType.TYPE_KEYBOARD -> holder.keyboardArea
        AvoidAreaType.TYPE_NAVIGATION_INDICATOR -> holder.navigationBarArea
    }
    return AvoidArea(
        visible = rawArea.visible,
        topRect = AvoidRect(left = rawArea.topRect.left, top = rawArea.topRect.top, width = rawArea.topRect.width, height = rawArea.topRect.height),
        leftRect = AvoidRect(left = rawArea.leftRect.left, top = rawArea.leftRect.top, width = rawArea.leftRect.width, height = rawArea.leftRect.height),
        rightRect = AvoidRect(left = rawArea.rightRect.left, top = rawArea.rightRect.top, width = rawArea.rightRect.width, height = rawArea.rightRect.height),
        bottomRect = AvoidRect(left = rawArea.bottomRect.left, top = rawArea.bottomRect.top, width = rawArea.bottomRect.width, height = rawArea.bottomRect.height)
    )
}