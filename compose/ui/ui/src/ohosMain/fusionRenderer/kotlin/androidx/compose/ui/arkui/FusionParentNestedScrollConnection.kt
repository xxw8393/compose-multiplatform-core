/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.arkui.nestedscroll.ArkUIParentScrollBridge
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity

/**
 * Fusion-renderer implementation: forwards unconsumed scroll to [ArkUIParentScrollBridge],
 * which in turn calls ArkTS `scroller.scrollBy(...)` to let the outer ArkUI Scroll take over.
 *
 * Called by [androidx.compose.ui.platform.FusionNestedScrollSupport].rememberParentNestedScrollConnection
 * as the fusion backend connection provider. Skia backend uses an empty connection instead.
 *
 * The `Fusion` prefix avoids name collision with the public dispatch entry point
 * [rememberParentNestedScrollConnection], which routes here via NestedScrollSupport.
 */
@Composable
fun rememberFusionParentNestedScrollConnection(
    bridge: ArkUIParentScrollBridge
): NestedScrollConnection {
    val density = LocalDensity.current.density
    return remember(density, bridge) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (available.x == 0f && available.y == 0f) {
                    return Offset.Zero
                }
                // Forward both axes — an ArkTS horizontal Scroller ignores dy and vice versa,
                // so passing both is safe and unblocks LazyRow ↔ horizontal ArkUI List handoff.
                bridge.scrollByVp(-available.x / density, -available.y / density)
                return available
            }
        }
    }
}
