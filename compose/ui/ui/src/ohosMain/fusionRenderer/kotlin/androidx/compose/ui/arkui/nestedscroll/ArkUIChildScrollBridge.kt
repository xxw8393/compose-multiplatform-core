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

    /**
     * Re-entrancy guard: while [dispatchPreScroll] is calling dispatchRawDelta, the inner
     * LazyColumn's scroll may trigger [ArkUIParentScrollBridge.scrollByVp] -> outer ArkUI
     * scroller.scrollBy (NAPI), which synchronously fires outer List's onScrollFrameBegin ->
     * consumeOuterScroll -> re-enters [dispatchPreScroll], causing infinite recursion (SIGSEGV).
     *
     * Set at dispatchPreScroll entry, cleared at exit; recursive calls return 0 immediately.
     */
    private var inFlight: Boolean = false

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
     * Synchronous query: the outer wants to scroll [offsetPx] px this frame — how much can
     * the inner Compose consume?
     *
     * Sign convention: [offsetPx] matches ArkUI offset sign (positive = content pushed up /
     * viewport moves down, i.e. finger swipes up). Compose `ScrollableState.dispatchRawDelta`
     * uses the same sign, so we pass through directly without negation. The returned
     * consumedPx has the same sign; outer ETS computes offsetRemain = offsetVp - consumedPx/density.
     *
     * Fling uses the same code path as drag — ETS maps ScrollState to [NestedScrollSource]
     * and passes it through. The fling physics curve is driven by the outer ArkUI engine;
     * the inner only does per-frame consumption.
     *
     * Re-entrancy guard: see [inFlight]. When parent + child bridges are both wired,
     * dispatchRawDelta hitting the edge triggers a NAPI callback back to outer, which
     * re-enters this function. The guard breaks the recursion.
     */
    fun dispatchPreScroll(offsetPx: Float, source: NestedScrollSource): Float {
        if (inFlight) return 0f
        val fn = dispatchRawDelta ?: return 0f
        inFlight = true
        try {
            return fn(offsetPx)
        } finally {
            inFlight = false
        }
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
