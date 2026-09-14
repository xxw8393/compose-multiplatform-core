/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.interop.arkc

import androidx.compose.ui.arkui.nestedscroll.ArkUIChildScrollBridge
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.pointed
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toLong
import platform.ArkUI.ArkUI_NativeModule.NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN
import platform.ArkUI.ArkUI_NativeModule.NODE_TOUCH_EVENT
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetEventType
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetInputEvent
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetNodeComponentEvent
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetTargetId
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_NodeEvent_GetUserData
import platform.ArkUI.ArkUI_NativeModule.OH_ArkUI_UIInputEvent_GetAction

// Per arkui/ui_input_event.h:75. Anonymous enum value not exposed by K/N cinterop binding.
private const val UI_TOUCH_EVENT_ACTION_DOWN: Int = 1

/**
 * Fusion-renderer-only nested-scroll bridge for the **reverse** direction —
 * outer CAPI scrollable hosting an inner independent Compose engine (S16 CAPI).
 *
 * Mirror of [installCApiNestedScroll]:
 *   - [installCApiNestedScroll]: outer Compose hosts inner CAPI scrollable; FRAME_BEGIN
 *     overrides offset to clamp inner consumption, leftover goes to outer via
 *     [androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher].
 *   - [installCApiOuterNestedScroll] (this file): outer CAPI scrollable hosts inner Compose
 *     engine; FRAME_BEGIN asks inner via [ArkUIChildScrollBridge.dispatchPreScroll], leftover
 *     stays on outer (override `data[0].f32 = raw - consumed`).
 *
 * **Touch tracking** (gates whether to delegate per-frame offset to inner):
 *   - [CApiOuterNestedScrollInstall.trackComposeItem] / .trackOuterItem register
 *     NODE_TOUCH_EVENT on per-item handles; ACTION_DOWN updates `scrollFromInnerCompose`.
 *   - When `scrollFromInnerCompose=false` (finger landed on outer-only area), FRAME_BEGIN
 *     passes through unchanged — outer scrolls freely without dragging inner along. Mirrors
 *     ArkTS-side `OuterListNestedScrollHelper` mechanics.
 *
 * **fling**: same code path as drag — FRAME_BEGIN fires in both phases; inner consumes via
 * dispatchRawDelta which is sync. Matches CAPI / ArkTS S16 design.
 */

private const val OuterFrameBeginTargetId = 0xCA1_5316
private const val ComposeTouchTargetId = 0xCA2_5316
private const val OuterTouchTargetId = 0xCA3_5316

internal class CApiOuterNestedScrollState(
    val density: Float,
) {
    /**
     * Child-scroll bridge of the inner currently under the finger (passed per-item by
     * [CApiOuterNestedScrollInstall.trackComposeItem]); null when the finger is on an outer item.
     * Multi-inner: the outer native List's per-item touch is reliably dispatched by hit-test, and
     * DOWN switches active to that inner (mirrors ETS `OuterListNestedScrollHelper.activeController`).
     *
     * No epoch guard needed for cross-inner fling: A->C's fling belongs to the native List, and a
     * new touch-down is stopped by ArkUI StopScrollable → a stale fling can't drive the newly-touched
     * inner (unlike C->A where the Compose fling does not self-stop, hence C2AActiveInner.epoch).
     */
    var activeBridge: ArkUIChildScrollBridge? = null

    /**
     * Registered per-item bindings, keyed by node-handle address. Keying by handle lets
     * re-registration of the same item (LazyList recycling the slot) tear down the old binding
     * instead of leaking it, and enables [CApiOuterNestedScrollInstall.untrackItem]. Value keeps
     * the handle (for unregister) alongside its StableRef.
     */
    val itemBindings: MutableMap<Long, Pair<ArkUI_NodeHandle, StableRef<CApiOuterItemBinding>>> = mutableMapOf()
}

/**
 * Per-item touch binding: each inner/outer item registers NODE_TOUCH_EVENT with userData pointing
 * to this binding → on DOWN it switches [state].activeBridge to this item's [bridge] (inner = its
 * own bridge; outer item = null).
 */
internal class CApiOuterItemBinding(
    val state: CApiOuterNestedScrollState,
    val bridge: ArkUIChildScrollBridge?,
)

private val cApiOuterNestedScrollEventReceiver = staticCFunction { event: ArkUINodeEvent ->
    if (event == null) return@staticCFunction
    val targetId = OH_ArkUI_NodeEvent_GetTargetId(event)
    val userData = OH_ArkUI_NodeEvent_GetUserData(event) ?: return@staticCFunction
    val type = OH_ArkUI_NodeEvent_GetEventType(event)

    when {
        targetId == OuterFrameBeginTargetId && type == NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN -> {
            // FRAME_BEGIN is registered on outerHandle, userData = state. Drives the inner under the finger (activeBridge).
            val st = userData.asStableRef<CApiOuterNestedScrollState>().get()
            val ce = OH_ArkUI_NodeEvent_GetNodeComponentEvent(event) ?: return@staticCFunction
            val rawVp = ce.pointed.data[0].f32
            val active = st.activeBridge
            if (active == null) {
                // Outer scrolls freely (finger on outer-only area / no inner touched). Leave data[0].
                return@staticCFunction
            }
            // ArkUI ScrollState (data[1].i32): 1 = Scroll, 2 = Fling. NestedScrollSource:
            // 1=UserInput, 2=SideEffect (i.e. fling).
            val state = ce.pointed.data[1].i32
            val source = if (state == 2) NestedScrollSource.SideEffect else NestedScrollSource.UserInput
            val consumedPx = active.dispatchPreScroll(rawVp * st.density, source)
            val consumedVp = consumedPx / st.density
            ce.pointed.data[0].f32 = rawVp - consumedVp
        }
        type == NODE_TOUCH_EVENT -> {
            // TOUCH is registered on the per-item handle, userData = this item's binding. DOWN switches
            // active to this item's bridge (inner = its own; outer = null). Native hit-test guarantees
            // only the item actually hit by the finger receives DOWN.
            val ie = OH_ArkUI_NodeEvent_GetInputEvent(event) ?: return@staticCFunction
            if (OH_ArkUI_UIInputEvent_GetAction(ie) != UI_TOUCH_EVENT_ACTION_DOWN) return@staticCFunction
            val binding = userData.asStableRef<CApiOuterItemBinding>().get()
            binding.state.activeBridge = binding.bridge
        }
    }
}

/**
 * Lifecycle handle returned by [installCApiOuterNestedScroll]. Caller registers per-item touch
 * tracking via [trackComposeItem] / [trackOuterItem], and disposes via [dispose] when the
 * outer scrollable is being torn down.
 */
internal class CApiOuterNestedScrollInstall internal constructor(
    private val outerHandle: ArkUI_NodeHandle,
    private val ref: StableRef<CApiOuterNestedScrollState>,
) {
    /**
     * Register NODE_TOUCH_EVENT on [handle] for an inner-Compose item carrying its own [bridge]
     * (`controller.childScrollBridge`). TouchDown → active = this item's bridge, so subsequent outer
     * FRAME_BEGIN delegates to **this** inner (multi-inner: drive whichever inner the finger is on).
     */
    fun trackComposeItem(handle: ArkUI_NodeHandle, bridge: ArkUIChildScrollBridge) {
        registerItem(handle, bridge)
    }

    /** Mirror of [trackComposeItem] for outer-only items; TouchDown clears active (outer scrolls). */
    fun trackOuterItem(handle: ArkUI_NodeHandle) {
        registerItem(handle, null)
    }

    private fun registerItem(handle: ArkUI_NodeHandle, bridge: ArkUIChildScrollBridge?) {
        val state = ref.get()
        // Dedup: if this handle is already registered (e.g. a recycled LazyList slot), tear down the
        // old binding first so StableRefs / event receivers don't accumulate on re-mount.
        tearDown(state.itemBindings.remove(handle.toLong()))
        val bindingRef = StableRef.create(CApiOuterItemBinding(state, bridge))
        KArkUINativeNodeAPI.addNodeEventReceiver(handle, cApiOuterNestedScrollEventReceiver)
        // targetId only distinguishes inner vs outer (for logging); the active switch is driven by binding.bridge.
        val targetId = if (bridge != null) ComposeTouchTargetId else OuterTouchTargetId
        KArkUINativeNodeAPI.registerNodeEvent(handle, NODE_TOUCH_EVENT, targetId, bindingRef.asCPointer())
        state.itemBindings[handle.toLong()] = handle to bindingRef
    }

    /**
     * Unregister and release a single item's touch binding. Call from the item's `aboutToDisappear`
     * when the outer scrollable recycles items, so bindings don't accumulate for the lifetime of the
     * install. No-op if the handle was never tracked or was already untracked.
     */
    fun untrackItem(handle: ArkUI_NodeHandle) {
        tearDown(ref.get().itemBindings.remove(handle.toLong()))
    }

    private fun tearDown(entry: Pair<ArkUI_NodeHandle, StableRef<CApiOuterItemBinding>>?) {
        val (handle, bindingRef) = entry ?: return
        KArkUINativeNodeAPI.unregisterNodeEvent(handle, NODE_TOUCH_EVENT)
        KArkUINativeNodeAPI.removeNodeEventReceiver(handle, cApiOuterNestedScrollEventReceiver)
        bindingRef.dispose()
    }

    fun dispose() {
        val state = ref.get()
        for ((_, entry) in state.itemBindings) tearDown(entry)
        state.itemBindings.clear()
        KArkUINativeNodeAPI.unregisterNodeEvent(outerHandle, NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN)
        KArkUINativeNodeAPI.removeNodeEventReceiver(outerHandle, cApiOuterNestedScrollEventReceiver)
        ref.dispose()
    }
}

/**
 * Wire the FRAME_BEGIN bridge on [outerHandle] so that every frame's planned scroll offset is
 * negotiated with the inner Compose engine via [bridge] (typically obtained via
 * `innerController.childScrollBridge`). Returns an [CApiOuterNestedScrollInstall] for per-item
 * touch tracker registration + tearing down.
 */
internal fun installCApiOuterNestedScroll(
    outerHandle: ArkUI_NodeHandle,
    density: Float,
): CApiOuterNestedScrollInstall {
    val state = CApiOuterNestedScrollState(density)
    val ref = StableRef.create(state)
    KArkUINativeNodeAPI.removeNodeEventReceiver(outerHandle, cApiOuterNestedScrollEventReceiver)
    KArkUINativeNodeAPI.addNodeEventReceiver(outerHandle, cApiOuterNestedScrollEventReceiver)
    KArkUINativeNodeAPI.registerNodeEvent(
        outerHandle, NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN, OuterFrameBeginTargetId, ref.asCPointer()
    )
    return CApiOuterNestedScrollInstall(outerHandle, ref)
}
