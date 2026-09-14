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
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.interop.arkc.ArkUI_NodeHandle

/**
 * Backend-specific support for nested scrolling between Compose and ArkUI interop views.
 *
 * - **Fusion renderer**: full implementation via [androidx.compose.ui.platform.FusionNestedScrollSupport]
 *   (ArkTS bridge via NAPI + CAPI native event intercept).
 * - **Skia self-rendering / no registration**: defaults to [NoOpNestedScrollSupport] (silent no-op
 *   + kLog.w warnings). Skia mode does not register its own `NestedScrollSupport`; the default
 *   value in [StrategyFactories.nestedScrollSupport] kicks in.
 *
 * Backends are wired through [StrategyFactories.nestedScrollSupport] and consumed via
 * [nestedScrollSupport]. The contract is intentionally fusion-shaped (the only backend that
 * actually supports nested scroll); other backends gracefully ignore.
 *
 * Signatures are deliberately controller-centric (no bridge types in this file). The bridge
 * classes (`ArkUIParentScrollBridge`, `ArkUIChildScrollBridge`) live in the fusion source set
 * only, so common code never references them — see `knowledge-sourceset-class-placement.md`.
 */
internal interface NestedScrollSupport {

    /**
     * Installs a nested-scroll bridge on an [ArkUIView] (ArkTS path). Returns a dispatcher
     * so the caller can attach it to the Compose tree via Modifier.nestedScroll(connection, dispatcher).
     *
     * Fusion impl: calls ArkUIView.installFusionNestedScroll(dispatcher).
     * Skia impl: no-op, returns null.
     */
    fun installArkUI(view: ArkUIView): NestedScrollDispatcher?

    /**
     * Installs a nested-scroll bridge on an [ArkUI_NodeHandle] (CAPI path).
     *
     * Fusion impl: calls installCApiNestedScroll(handle, dispatcher, density) to register
     * an intercept receiver.
     * Skia impl: no-op, returns null.
     */
    fun installCApi(
        handle: ArkUI_NodeHandle,
        density: Float
    ): CApiNestedScrollHook?

    /**
     * Ensures the lazy parent-scroll bridge (binder/disposer pair) is registered into
     * [controller]'s extras BEFORE the binder is invoked.
     *
     * Called from the @CName entry [androidx.compose.ui.arkui._ArkUIViewController_setParentScrollBridge]
     * to make the call order independent (ETS typically calls `setParentScrollBridge` in
     * `aboutToAppear`, before the inner Compose tree composes and would touch the lazy getter).
     *
     * Fusion impl: touches `controller.parentScrollBridge` lazy getter (allocates the bridge
     * + registers binder/disposer).
     * Skia impl: no-op (zero allocation on this NAPI path).
     */
    fun ensureParentScrollBridgeRegistered(controller: ArkUIViewController)

    /**
     * Synchronous query for ETS outer-list onScrollFrameBegin (called from @CName entry
     * [androidx.compose.ui.arkui._ArkUIViewController_consumeOuterScroll]).
     *
     * Fusion impl: looks up the child-scroll bridge from [controller], delegates to its
     * `dispatchPreScroll` and returns consumed px.
     * Skia impl: returns 0 (no inner consumes).
     */
    fun consumeOuterScroll(
        controller: ArkUIViewController,
        offsetPx: Float,
        source: NestedScrollSource
    ): Float

    /**
     * Reverse bridge (Compose inner -> ArkUI outer Scroll).
     *
     * Fusion impl: looks up parent-scroll bridge via `controller.parentScrollBridge`,
     * delegates to FusionParentNestedScrollConnection.
     * Skia impl: returns an empty connection.
     */
    @Composable
    fun rememberParentNestedScrollConnection(
        controller: ArkUIViewController
    ): NestedScrollConnection

    /**
     * C→A same-axis driver connection for the outer Compose scrollable. Fusion impl: real driver
     * (drives the active inner ArkTS scroller via onPreScroll). Skia impl: empty connection.
     */
    @Composable
    fun rememberC2AOuterNestedScrollConnection(): NestedScrollConnection

    /**
     * Reverse bridge: outer ArkUI scrollable -> inner Compose (symmetric with
     * [rememberParentNestedScrollConnection]). Registers [dispatchRawDelta] on the child-scroll
     * bridge during composition and unregisters on dispose; outer ETS calls via
     * `.onScrollFrameBegin` + `consumeOuterScroll(...)` NAPI sync hook.
     *
     * Callers typically pass `state::dispatchRawDelta` (state is LazyListState/ScrollState);
     * ui-core does not depend on foundation, so the parameter is a raw function reference.
     *
     * Fusion impl: delegates to the fusion ChildScrollSinkEffect (DisposableEffect).
     * Skia impl: no-op + kLog.w warning.
     */
    @Composable
    fun ChildScrollSinkEffect(
        controller: ArkUIViewController,
        dispatchRawDelta: (Float) -> Float
    )

    /**
     * Reverse bridge: outer CAPI scrollable -> inner Compose (symmetric with [installCApi]).
     * Registers `NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN` on [outerHandle]: each frame's
     * offset is synchronously negotiated with the inner Compose engine (looked up from
     * [controller]'s child-scroll bridge), writing back `data[0].f32 = raw - consumed`.
     * Touch tracking is registered per ListItem via
     * [CApiOuterNestedScrollHook.trackComposeItem] / [CApiOuterNestedScrollHook.trackOuterItem].
     *
     * Fusion impl: delegates to [androidx.compose.ui.interop.arkc.installCApiOuterNestedScroll].
     * Skia impl: no-op + kLog.w warning.
     */
    fun installOuterCApi(
        outerHandle: ArkUI_NodeHandle,
        controller: ArkUIViewController,
        density: Float,
    ): CApiOuterNestedScrollHook?
}

internal data class CApiNestedScrollHook(
    val dispatcher: NestedScrollDispatcher,
    val dispose: () -> Unit,
)

/**
 * Hook returned by [NestedScrollSupport.installOuterCApi]. Caller registers per-item touch
 * tracking via [trackComposeItem] / [trackOuterItem], disposes via [dispose] on teardown.
 *
 * **Visibility / API stability**: the class declaration is public (not `internal`) because
 * sample-side `@CName` builders hold the hook across the NAPI boundary, requiring the type to
 * survive Kotlin/Native's internal-symbol mangling. The **primary constructor is marked
 * `internal`** so only this module can instantiate it; outside callers must obtain instances
 * exclusively through [NestedScrollSupport.installOuterCApi].
 *
 * `@InternalComposeApi` cannot be applied here because its `@Target` set only allows FUNCTION
 * (see [androidx.compose.ui.annotation.InternalComposeApi]). Treat this class as
 * **not part of the public API surface** despite the public visibility — its existence and
 * shape may change without notice.
 */
class CApiOuterNestedScrollHook internal constructor(
    // Single-inner (original signature): the tracked item is driven via the install-time
    // controller's child-scroll bridge. Kept 1-arg for backward compatibility with pre-multi-inner
    // callers; for multiple same-axis inners use [trackComposeItemForInner] instead.
    val trackComposeItem: (ArkUI_NodeHandle) -> Unit,
    // Multi-inner: each inner item passes its OWN controller (for childScrollBridge); DOWN switches
    // active to that inner. Additive to [trackComposeItem], which stays single-inner.
    val trackComposeItemForInner: (ArkUI_NodeHandle, ArkUIViewController) -> Unit,
    val trackOuterItem: (ArkUI_NodeHandle) -> Unit,
    // Unregister + release a single item's binding; call from the item's aboutToDisappear on recyclable outer lists.
    val untrackItem: (ArkUI_NodeHandle) -> Unit,
    val dispose: () -> Unit,
)

/**
 * Default no-op [NestedScrollSupport] used when no backend explicitly registers one
 * (i.e. skia self-rendering, since fusion registers [FusionNestedScrollSupport] explicitly).
 *
 * All entry points silently return null / empty / no-op with a kLog.w warning so misuse is
 * still observable in the log. This object is referenced as the default value of
 * [StrategyFactories.nestedScrollSupport].
 */
internal object NoOpNestedScrollSupport : NestedScrollSupport {

    override fun installArkUI(view: ArkUIView): NestedScrollDispatcher? {
        kLog.w("[NestedScroll] no nested-scroll backend registered; ArkUIView argument ignored.")
        return null
    }

    override fun installCApi(
        handle: ArkUI_NodeHandle,
        density: Float
    ): CApiNestedScrollHook? {
        kLog.w("[NestedScroll] no nested-scroll backend registered; CAPI handle argument ignored.")
        return null
    }

    override fun ensureParentScrollBridgeRegistered(controller: ArkUIViewController) {
        // No allocation under skia: no bridge type exists; the lazy getter is fusion-only.
    }

    override fun consumeOuterScroll(
        controller: ArkUIViewController,
        offsetPx: Float,
        source: NestedScrollSource
    ): Float = 0f

    @Composable
    override fun rememberParentNestedScrollConnection(
        controller: ArkUIViewController
    ): NestedScrollConnection = object : NestedScrollConnection {}

    @Composable
    override fun rememberC2AOuterNestedScrollConnection(): NestedScrollConnection =
        object : NestedScrollConnection {}

    @Composable
    override fun ChildScrollSinkEffect(
        controller: ArkUIViewController,
        dispatchRawDelta: (Float) -> Float
    ) {
        kLog.w("[NestedScroll] no nested-scroll backend registered; ChildScrollSinkEffect ignored.")
    }

    override fun installOuterCApi(
        outerHandle: ArkUI_NodeHandle,
        controller: ArkUIViewController,
        density: Float,
    ): CApiOuterNestedScrollHook? {
        kLog.w("[NestedScroll] no nested-scroll backend registered; installOuterCApi ignored.")
        return null
    }
}
