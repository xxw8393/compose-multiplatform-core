/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(InternalComposeApi::class)

package androidx.compose.ui.arkui.nestedscroll

import androidx.compose.ui.annotation.InternalComposeApi
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.extra.Key
import androidx.compose.ui.arkui.extra.getOrPut
import androidx.compose.ui.arkui.extra.key
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

/**
 * Bridge that lets an outer ArkUI scrollable synchronously negotiate per-frame offset with
 * an inner Compose engine via onScrollFrameBegin.
 *
 * Symmetric with [ArkUIParentScrollBridge]: parent bridge forwards unconsumed scroll from
 * Compose inner to ArkUI outer (hit-edge pass-through), while child bridge forwards from
 * ArkUI outer to Compose inner (per-frame ask). When both bridges are wired, bidirectional
 * nested scrolling is achieved (see S15/S16 mirror design).
 *
 * The actual dispatchRawDelta registration is maintained by
 * `NestedScrollSupport.ChildScrollSinkEffect` during composition via [register]/[unregister].
 *
 * The ETS-side sync NAPI entry `_ArkUIViewController_consumeOuterScroll` reaches this bridge
 * through `NestedScrollSupport.consumeOuterScroll(controller, ...)`, which the fusion strategy
 * implements as a lookup + [dispatchPreScroll] dispatch.
 *
 * NOTE: holds a `(Float) -> Float` function reference instead of `ScrollableState` because
 * ui-core cannot depend on foundation (circular dependency). Callers pass
 * `state::dispatchRawDelta`; sign conversion is handled inside [dispatchPreScroll].
 *
 * Lives in the fusion source set — common code never references this type. Common-side
 * @CName entries route here through [androidx.compose.ui.platform.NestedScrollSupport].
 *
 * Usage (Kotlin side, common):
 * ```kotlin
 * val controller = LocalArkUIViewController.current
 * val state = rememberLazyListState()
 * ChildScrollSinkEffect(controller, state::dispatchRawDelta)
 * LazyColumn(state = state) { ... }
 * ```
 *
 * ETS side (outer List):
 * ```ets
 * .onScrollFrameBegin((offset, state) =>
 *   OuterListNestedScrollHelper.onScrollFrameBegin(offset, state, innerController))
 * ```
 */
class ArkUIChildScrollBridge internal constructor(
    private val densityProvider: () -> Float = { 1f },
) {
    private var dispatchRawDelta: ((Float) -> Float)? = null

    /**
     * Density of the owning [ArkUIViewController]. Reflects the live value (via the
     * provider captured at bridge construction), so display-config changes propagate
     * without re-fetching the bridge.
     *
     * Exposed for outer-side nested-scroll setup (vp ↔ px conversion).
     */
    val density: Float
        get() = densityProvider()

    // Parent-unified-dispatch model: no inFlight guard needed: the inner is command-driven by the outer
    // via dispatchRawDelta (raw path, bypasses nested-scroll dispatch), and the inner sets
    // userScrollEnabled=false, so there is no inner gesture / onPostScroll -> scrollByVp -> onScrollFrameBegin
    // reentry to guard against. Edge-hit handoff is done by offsetRemain (the outer self-scrolls the leftover).

    /**
     * @param dispatchRawDelta typically `ScrollableState::dispatchRawDelta`.
     *   Sign convention matches ArkUI `onScrollFrameBegin(offset)`: positive delta = list
     *   scrolls forward (content moves up, viewport moves down, i.e. finger swipes up);
     *   return value is the consumed amount (same sign).
     */
    fun register(dispatchRawDelta: (Float) -> Float) {
        this.dispatchRawDelta = dispatchRawDelta
    }

    fun unregister() {
        this.dispatchRawDelta = null
    }

    /**
     * Outer's per-frame query: the outer ArkUI scrollable wants to scroll [offsetPx] this frame —
     * how much does the inner Compose consume?
     *
     * Parent-unified-dispatch model: the outer is the **sole driver**: it command-drives the inner via
     * [dispatchRawDelta] and returns the **real consumed** amount. The outer ETS computes
     * offsetRemain = offset - consumed, so at the inner's top/bottom edge the inner consumes 0 ->
     * offsetRemain = offset -> the outer takes over (follows the finger). Mid-content the inner consumes
     * the full offset -> offsetRemain = 0 -> the outer stays. This mirrors HarmonyOS Web nested scrolling
     * (scroll offset uniformly dispatched by the scrolling parent).
     *
     * Pairs with the inner setting `userScrollEnabled = false`: raw touch no longer self-drives the inner
     * (no #5 double-drive) and the inner has no own fling (#6). [dispatchRawDelta] is the raw path
     * (bypasses nested-scroll dispatch), so it never triggers scrollByVp -> onScrollFrameBegin reentry.
     *
     * Sign: [offsetPx] matches the ArkUI offset sign; the returned consumed has the same sign.
     * No sink registered (no inner) -> returns 0 -> offsetRemain=offset -> the outer scrolls independently.
     */
    fun dispatchPreScroll(offsetPx: Float, source: NestedScrollSource): Float {
        val fn = dispatchRawDelta ?: return 0f
        return fn(offsetPx)
    }
}

internal val ChildScrollBridgeKey: Key<ArkUIChildScrollBridge> by key()

/**
 * Extension property: lazily creates an [ArkUIChildScrollBridge] associated with this controller.
 *
 * Mirrors [parentScrollBridge]; no binder needed because the NAPI direction is ETS -> Kotlin
 * (direct call, no fusion-side translation layer required).
 *
 * Fusion-only — common code never accesses this. Sample / external @CName helpers should
 * obtain a controller via `_ArkUIViewController_unwrap(...)` and pass it to the public
 * common API (`ChildScrollSinkEffect(controller, ...)` / `installOuterCApiNestedScroll(...)`),
 * which route here through the fusion strategy.
 */
val ArkUIViewController.childScrollBridge: ArkUIChildScrollBridge
    get() {
        val controller = this
        return extras.getOrPut(ChildScrollBridgeKey) {
            ArkUIChildScrollBridge(densityProvider = {
                (controller as? InternalArkUIViewController)?.density ?: 1f
            })
        }
    }
