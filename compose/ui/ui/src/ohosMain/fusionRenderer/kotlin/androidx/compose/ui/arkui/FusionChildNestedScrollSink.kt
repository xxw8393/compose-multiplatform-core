/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.arkui.nestedscroll.ArkUIChildScrollBridge

/**
 * Fusion-renderer implementation: registers the inner Compose's dispatchRawDelta function
 * reference on [bridge] so that outer ArkUI scrollable's onScrollFrameBegin can synchronously
 * dispatch to it via NAPI.
 *
 * Symmetric with [rememberFusionParentNestedScrollConnection] — the latter forwards from
 * Compose inner to ArkUI outer (hit-edge pass-through); this function forwards from ArkUI
 * outer to Compose inner (per-frame consumption query).
 *
 * Called by [androidx.compose.ui.platform.FusionNestedScrollSupport.ChildScrollSinkEffect]
 * as the fusion backend implementation; skia backend uses no-op + kLog.w (known limit L1).
 *
 * The `Fusion` prefix mirrors [rememberFusionParentNestedScrollConnection] naming and avoids
 * name collision with the public dispatch entry
 * [androidx.compose.ui.platform.NestedScrollSupport.ChildScrollSinkEffect].
 */
@Composable
fun FusionChildScrollSinkEffect(
    bridge: ArkUIChildScrollBridge,
    dispatchRawDelta: (Float) -> Float
) {
    DisposableEffect(bridge, dispatchRawDelta) {
        bridge.register(dispatchRawDelta)
        onDispose { bridge.unregister() }
    }
}
