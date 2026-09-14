/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    androidx.compose.ui.annotation.InternalComposeApi::class,
)

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.FusionChildScrollSinkEffect
import androidx.compose.ui.arkui.nestedscroll.ChildScrollBridgeKey
import androidx.compose.ui.arkui.nestedscroll.childScrollBridge
import androidx.compose.ui.arkui.nestedscroll.parentScrollBridge
import androidx.compose.ui.arkui.rememberFusionParentNestedScrollConnection
import androidx.compose.ui.arkui.rememberFusionC2AOuterNestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.interop.arkc.ArkUI_NodeHandle
import androidx.compose.ui.interop.arkc.installCApiNestedScroll
import androidx.compose.ui.interop.arkc.installCApiOuterNestedScroll
import androidx.compose.ui.interop.installFusionNestedScroll

/**
 * Fusion-renderer implementation: bridges ArkTS / CAPI nested-scroll paths to Compose dispatcher.
 *
 * Strategy methods take an [ArkUIViewController]; the fusion strategy looks up the per-controller
 * bridge (`controller.parentScrollBridge` / `controller.childScrollBridge`, both fusion-only)
 * internally and delegates to the existing bridge-typed helpers.
 *
 * - [ensureParentScrollBridgeRegistered]: touches lazy `controller.parentScrollBridge` so the
 *   binder/disposer pair is in `extras` before the common @CName entry invokes the binder.
 * - [consumeOuterScroll]: peeks `extras[ChildScrollBridgeKey]` to avoid lazy-allocating just to
 *   answer "nothing to consume"; delegates to `dispatchPreScroll` when present.
 */
internal class FusionNestedScrollSupport : NestedScrollSupport {

    override fun installArkUI(view: ArkUIView): NestedScrollDispatcher? {
        val dispatcher = NestedScrollDispatcher()
        view.installFusionNestedScroll(dispatcher)
        return dispatcher
    }

    override fun installCApi(
        handle: ArkUI_NodeHandle,
        density: Float
    ): CApiNestedScrollHook? {
        val dispatcher = NestedScrollDispatcher()
        val install = installCApiNestedScroll(handle, dispatcher, density)
        return CApiNestedScrollHook(
            dispatcher = dispatcher,
            dispose = { install.dispose() }
        )
    }

    override fun ensureParentScrollBridgeRegistered(controller: ArkUIViewController) {
        // Touch lazy getter to register binder/disposer into extras.
        controller.parentScrollBridge
    }

    override fun consumeOuterScroll(
        controller: ArkUIViewController,
        offsetPx: Float,
        source: NestedScrollSource
    ): Float {
        // Peek (no lazy allocation): if no inner Compose registered, return 0.
        val bridge = controller.extras[ChildScrollBridgeKey] ?: return 0f
        return bridge.dispatchPreScroll(offsetPx, source)
    }

    @Composable
    override fun rememberParentNestedScrollConnection(
        controller: ArkUIViewController
    ): NestedScrollConnection =
        rememberFusionParentNestedScrollConnection(controller.parentScrollBridge)

    @Composable
    override fun rememberC2AOuterNestedScrollConnection(): NestedScrollConnection =
        rememberFusionC2AOuterNestedScrollConnection()

    @Composable
    override fun ChildScrollSinkEffect(
        controller: ArkUIViewController,
        dispatchRawDelta: (Float) -> Float
    ) = FusionChildScrollSinkEffect(controller.childScrollBridge, dispatchRawDelta)

    override fun installOuterCApi(
        outerHandle: ArkUI_NodeHandle,
        controller: ArkUIViewController,
        density: Float,
    ): CApiOuterNestedScrollHook {
        // The native install binds a bridge per-item. Two entry points feed it:
        //  - trackComposeItem (single-inner, original API): every item uses the install-time
        //    `controller`'s bridge — same behavior as before multi-inner support.
        //  - trackComposeItemForInner (multi-inner): each item supplies its own controller.
        val install = installCApiOuterNestedScroll(outerHandle, density)
        return CApiOuterNestedScrollHook(
            trackComposeItem = { handle -> install.trackComposeItem(handle, controller.childScrollBridge) },
            trackComposeItemForInner = { handle, itemController -> install.trackComposeItem(handle, itemController.childScrollBridge) },
            trackOuterItem = { install.trackOuterItem(it) },
            untrackItem = { install.untrackItem(it) },
            dispose = { install.dispose() },
        )
    }
}
