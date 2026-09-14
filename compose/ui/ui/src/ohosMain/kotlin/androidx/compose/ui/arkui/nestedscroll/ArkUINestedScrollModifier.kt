/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui.nestedscroll

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection

/**
 * Attaches a [NestedScrollConnection] to an `ArkUIView` / `ArkUINativeView` interop view so the
 * embedded ArkUI scrollable can forward unconsumed scroll back to the outer Compose tree via
 * FusionRenderer's nested-scroll bridge.
 *
 * This is an opt-in "extra injection" channel that keeps the interop composables' public signatures
 * free of fusion-specific parameters. The connection is read out of the modifier chain by
 * `ArkUIViewAdaptive` / `ArkUINodeHandle` / `ForeArkUINodeHandle` and forwarded to the renderer
 * strategy as part of `InteropViewExtraParams` / `NativeInteropExtraParams`.
 *
 * **Backend semantics**:
 * - **Fusion**: the connection is wired into `FusionNestedScrollSupport.installArkUI` /
 *   `installCApi` and drives the ArkTS / CAPI side scroll dispatch.
 * - **Skia self-rendering**: silently ignored (no-op) — nested scroll bridging is not supported
 *   under skia self-rendering, see `NoOpNestedScrollSupport`.
 *
 * **Usage**:
 * ```
 * ArkUIView2(
 *     name = "Foo",
 *     modifier = Modifier.size(...).arkUINestedScroll(nestedScrollConnection),
 *     ...
 * )
 * ```
 */
fun Modifier.arkUINestedScroll(connection: NestedScrollConnection): Modifier =
    then(ArkUINestedScrollElement(connection))

/**
 * Internal marker [Modifier.Element] carrying the [NestedScrollConnection] applied via
 * [Modifier.arkUINestedScroll]. Read by the ArkUI interop composables via `Modifier.foldIn`.
 *
 * Marker-only: the element does not contribute to layout / drawing; it is unwrapped at the interop
 * composable boundary and never reaches a real Compose node.
 */
internal data class ArkUINestedScrollElement(
    val connection: NestedScrollConnection
) : Modifier.Element

/** Extracts the [NestedScrollConnection] attached via [Modifier.arkUINestedScroll], or null. */
internal fun Modifier.findArkUINestedScrollConnection(): NestedScrollConnection? =
    foldIn<NestedScrollConnection?>(null) { acc, element ->
        if (element is ArkUINestedScrollElement) element.connection else acc
    }

/**
 * Identity sentinel marking an inner ArkUIView2 as a **C→A same-axis driver** inner: the outer
 * Compose scrollable owns the gesture+fling and drives this inner via onPreScroll (the inner sets
 * `enableScrollInteraction(false)` and registers its Scroller). Distinct from a plain
 * [arkUINestedScroll] connection so only opted-in inners switch to the driver pointer filter
 * (see ArkUIViewFusionRenderNode); other arkUINestedScroll users keep the default filter.
 */
internal val C2AInnerMarkerConnection: NestedScrollConnection = object : NestedScrollConnection {}

/**
 * Opt an inner ArkUIView2 into C→A same-axis driver mode. Pair with
 * `rememberC2AOuterNestedScrollConnection()` on the outer Compose scrollable and
 * `enableScrollInteraction(false)` + scroller registration on the inner ArkTS List.
 */
fun Modifier.arkUIC2AInner(): Modifier = arkUINestedScroll(C2AInnerMarkerConnection)
