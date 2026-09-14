/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui.nestedscroll

import androidx.compose.runtime.Composable
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.interop.arkc.ArkUI_NodeHandle
import androidx.compose.ui.platform.CApiOuterNestedScrollHook
import androidx.compose.ui.platform.nestedScrollSupport

/**
 * Public Compose-side nested-scroll API. Common (renderer-agnostic) entry points that route
 * through [androidx.compose.ui.platform.NestedScrollSupport] to the active backend:
 *   - Fusion: real bridge implementations in the fusion source set.
 *   - Skia self-rendering: [androidx.compose.ui.platform.NoOpNestedScrollSupport] — empty
 *     connection / no-op effect / null hook.
 *
 * The bridge types (`ArkUIParentScrollBridge`, `ArkUIChildScrollBridge`) intentionally do NOT
 * appear in this file's signatures — they live in the fusion source set only. Callers
 * supply only an [ArkUIViewController] (or a CAPI handle + controller). See
 * `knowledge-sourceset-class-placement.md`.
 */

/**
 * Creates a [NestedScrollConnection] that forwards unconsumed scroll from a Compose
 * scrollable to the ArkUI parent scrollable container associated with [controller].
 *
 * Fusion: returns a connection that calls into the controller's lazy parent-scroll bridge,
 * which in turn invokes ArkTS `scroller.scrollBy(...)` to drive the outer ArkUI scrollable.
 *
 * Skia: returns an empty connection (no-op).
 */
@Composable
fun rememberParentNestedScrollConnection(
    controller: ArkUIViewController
): NestedScrollConnection = nestedScrollSupport().rememberParentNestedScrollConnection(controller)

/**
 * C→A same-axis (outer Compose + inner ArkTS): a [NestedScrollConnection] to attach to the **outer
 * Compose scrollable** (e.g. the outer `LazyColumn`). It makes the outer Compose the single driver —
 * on each scroll frame (drag and fling) it drives the inner ArkTS scroller first, then scrolls the
 * outer with the remainder. Pair with `Modifier.arkUINestedScroll(...)` on the inner ArkUIView2 and
 * `enableScrollInteraction(false)` on the inner ArkTS List.
 *
 * Fusion: real driver connection. Skia: empty connection (no-op).
 */
@Composable
fun rememberC2AOuterNestedScrollConnection(): NestedScrollConnection =
    nestedScrollSupport().rememberC2AOuterNestedScrollConnection()

/**
 * Registers a dispatchRawDelta function on the inner child-scroll bridge of [controller] so
 * that an outer ArkUI scrollable's onScrollFrameBegin can synchronously dispatch to it via NAPI.
 *
 * Typical usage: pass `state::dispatchRawDelta` (state is LazyListState / ScrollState etc.);
 * core does not depend on foundation directly.
 *
 * Fusion: `DisposableEffect` registers on enter / unregisters on dispose.
 * Skia: no-op + kLog.w warning.
 */
@Composable
fun ChildScrollSinkEffect(
    controller: ArkUIViewController,
    dispatchRawDelta: (Float) -> Float
) = nestedScrollSupport().ChildScrollSinkEffect(controller, dispatchRawDelta)

/**
 * Reverse bridge: outer CAPI scrollable -> inner Compose engine identified by [controller].
 * Registers `NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN` on [outerHandle]: each frame's planned
 * offset is synchronously negotiated with the inner Compose engine, writing back
 * `data[0].f32 = raw - consumed`.
 *
 * Returned hook lets the caller wire per-ListItem touch tracking
 * ([CApiOuterNestedScrollHook.trackComposeItem] / [CApiOuterNestedScrollHook.trackOuterItem])
 * and dispose on teardown.
 *
 * Fusion: real implementation in `installCApiOuterNestedScroll`.
 * Skia: no-op + kLog.w warning (returns null).
 */
fun installOuterCApiNestedScroll(
    outerHandle: ArkUI_NodeHandle,
    controller: ArkUIViewController,
    density: Float,
): CApiOuterNestedScrollHook? =
    nestedScrollSupport().installOuterCApi(outerHandle, controller, density)
