/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

/**
 * **Nested-scroll @CName shim file.**
 *
 * Houses the @CName-exported NAPI entry points referenced by the cpp wrapper
 * (`arkui_view_controller_wrapper.cpp`) for ArkTS / ETS to interact with the Compose-side
 * nested-scroll bridges. These symbols **must always exist** for the cpp wrapper's static
 * link to succeed, regardless of which renderer backend is active — that is why they live
 * in the common (`ohosArm64Main`) source set despite being conceptually fusion-only.
 *
 * The bridge classes themselves (`ArkUIParentScrollBridge`, `ArkUIChildScrollBridge`) live in
 * the fusion source set only. Common code reaches them through the
 * [androidx.compose.ui.platform.NestedScrollSupport] strategy interface — see
 * `knowledge-sourceset-class-placement.md`.
 *
 * **Behavior under each backend**:
 * - **Fusion renderer**: real wiring — `setParentScrollBridge` triggers lazy bridge
 *   registration via the strategy then invokes the registered binder; `consumeOuterScroll`
 *   delegates to the inner child-scroll bridge via the strategy.
 * - **Skia self-rendering**: strategy is [NoOpNestedScrollSupport]; all entries degrade
 *   gracefully (no allocation, return 0 / no-op).
 */
@file:OptIn(
    androidx.compose.ui.annotation.InternalComposeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
)

package androidx.compose.ui.arkui

import androidx.compose.ui.annotation.InternalComposeApi
import androidx.compose.ui.arkui.extra.Key
import androidx.compose.ui.arkui.extra.key
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.nestedScrollSupport
import kotlinx.cinterop.COpaquePointer
import kotlin.native.CName
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Internal extras key used by the fusion-renderer source set to plug a binder for the
 * ArkTS-side `controller.setParentScrollBridge(scroller)` NAPI call. The binder receives the
 * scroller `napi_value` and binds it to its own `ArkUIParentScrollBridge`.
 *
 * Lives in this common file because [_ArkUIViewController_setParentScrollBridge] (also
 * common, referenced by the cpp wrapper) reads it. The binder itself is registered lazily
 * by the fusion-side `ArkUIViewController.parentScrollBridge` extension (in the fusion
 * `nestedscroll` subpackage); registration is triggered via
 * [androidx.compose.ui.platform.NestedScrollSupport.ensureParentScrollBridgeRegistered] so
 * the keyless extras lookup here remains the only common-side reference.
 */
internal val ParentScrollBridgeBinderKey: Key<(napi_value) -> Unit> by key()

/**
 * Internal extras key used by the fusion-renderer source set to register a disposer for the
 * lazily-created `ArkUIParentScrollBridge`. Invoked from
 * [BasicArkUIViewController.disposeAnything] so the bridge can release its retained napi_ref
 * to the ArkTS-side Scroller when the controller is torn down.
 *
 * Lives in this common file because the disposal site (`disposeAnything`) sits in common
 * code; the disposer itself is supplied by the bridge's lazy-init in the fusion `nestedscroll`
 * subpackage. No-op under skia self-rendering (never registered).
 */
internal val ParentScrollBridgeDisposerKey: Key<() -> Unit> by key()

/**
 * NAPI entry: ArkTS-side `controller.setParentScrollBridge(scroller)` ends up here.
 *
 * Under fusion-renderer: routes through [androidx.compose.ui.platform.NestedScrollSupport]
 * to ensure the parent-scroll bridge (and thus its binder/disposer pair) is created BEFORE
 * invoking the binder. This is necessary because ETS typically calls `setParentScrollBridge`
 * from `aboutToAppear`, which fires before the inner Compose tree has its first chance to
 * touch the lazy `controller.parentScrollBridge` getter via `rememberParentNestedScrollConnection`.
 * The strategy makes the call order independent.
 *
 * Under skia self-rendering: the [NoOpNestedScrollSupport] strategy short-circuits
 * `ensureParentScrollBridgeRegistered` so no bridge is allocated and no `napi_ref` is
 * retained — preserves skia's zero-allocation contract on this NAPI path.
 */
@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setParentScrollBridge")
fun _ArkUIViewController_setParentScrollBridge(controllerRef: COpaquePointer, scroller: napi_value) {
    val controller = controllerRef.getController() ?: return
    nestedScrollSupport().ensureParentScrollBridgeRegistered(controller)
    controller.extras[ParentScrollBridgeBinderKey]?.invoke(scroller)
}

/**
 * Stores the ArkTS nested-scroll policy object for the Compose-side connection.
 * Replacing or clearing the policy releases the previous N-API reference immediately.
 */
@InternalComposeApi
fun _ArkUIViewController_setNestedScrollInterop(controllerRef: COpaquePointer, interop: napi_value) {
    val controller = controllerRef.getController() ?: return
    controller.nestedScrollInteropRef?.let { androidx.compose.ui.napi.JsEnv.deleteReference(it) }
    controller.nestedScrollInteropRef = if (androidx.compose.ui.napi.JsEnv.isUndefined(interop)) {
        null
    } else {
        androidx.compose.ui.napi.JsEnv.createReference(interop)
    }
    println("NestedScrollInterop: updated enabled=${controller.nestedScrollInteropRef != null}")
}

/**
 * Sync NAPI entry called from ETS outer List `.onScrollFrameBegin`. The outer ArkUI scrollable
 * passes its planned frame offset (vp) + ScrollState (1=drag, 2=fling); the strategy looks up
 * the inner child-scroll bridge from [controllerRef] and returns the consumed amount (vp) so
 * the outer can compute `offsetRemain = offsetVp - consumedVp`.
 *
 * No-op (returns 0) under skia, or when no inner Compose registered a ScrollableState — keeps
 * the symbol always defined for the cpp wrapper, mirroring [_ArkUIViewController_setParentScrollBridge].
 */
@InternalComposeApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_consumeOuterScroll")
fun _ArkUIViewController_consumeOuterScroll(
    controllerRef: COpaquePointer,
    offsetVp: Float,
    sourceInt: Int
): Float {
    val controller = controllerRef.getController() ?: return 0f
    val density = controller.density
    val source = when (sourceInt) {
        2 -> NestedScrollSource.SideEffect
        else -> NestedScrollSource.UserInput
    }
    val consumedPx = nestedScrollSupport().consumeOuterScroll(controller, offsetVp * density, source)
    return consumedPx / density
}

/**
 * Helper for sample-side `@CName` functions that need to reach into an existing controller
 * from a NAPI-unwrapped pointer (e.g. when ETS-built outer CAPI scrollables wire nested scroll
 * to an embedded Compose engine).
 *
 * Replaces the previous `_ArkUIViewController_childScrollBridge` helper, which exposed the
 * fusion-only `ArkUIChildScrollBridge` type across the common boundary. After the bridge
 * move, sample code obtains the controller here and passes it to the strategy-routed
 * `installOuterCApiNestedScroll(handle, controller, density)` directly, keeping common code
 * free of bridge type references.
 *
 * No `@InternalComposeApi` here because that annotation class is `internal` to this module —
 * sample-side opt-in would fail. This helper is intentionally public; treat as not-part-of-
 * stable-API surface.
 */
fun _ArkUIViewController_unwrap(controllerRef: COpaquePointer): ArkUIViewController? =
    controllerRef.getController()

/**
 * Companion to [_ArkUIViewController_unwrap]: returns the controller's current density. The
 * `density` property is internal to the module (sits on [InternalArkUIViewController]), so
 * sample-side `@CName` builders cannot read it directly. Use this for vp ↔ px conversion at
 * the NAPI boundary (e.g. when wiring an outer CAPI scrollable to an inner Compose engine via
 * [androidx.compose.ui.arkui.nestedscroll.installOuterCApiNestedScroll]).
 *
 * Returns 1f for a missing / non-internal controller — matching the pre-existing fallback in
 * the fusion child-bridge density provider.
 */
fun _ArkUIViewController_density(controllerRef: COpaquePointer): Float =
    controllerRef.getController()?.density ?: 1f
