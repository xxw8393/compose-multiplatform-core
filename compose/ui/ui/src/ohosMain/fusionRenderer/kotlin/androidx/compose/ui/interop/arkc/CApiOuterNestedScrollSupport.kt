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
    val bridge: ArkUIChildScrollBridge,
    val density: Float,
) {
    var scrollFromInnerCompose: Boolean = false
    val itemHandles: MutableList<ArkUI_NodeHandle> = mutableListOf()
}

private val cApiOuterNestedScrollEventReceiver = staticCFunction { event: ArkUINodeEvent ->
    if (event == null) return@staticCFunction
    val targetId = OH_ArkUI_NodeEvent_GetTargetId(event)
    val userData = OH_ArkUI_NodeEvent_GetUserData(event) ?: return@staticCFunction
    val st = userData.asStableRef<CApiOuterNestedScrollState>().get()
    val type = OH_ArkUI_NodeEvent_GetEventType(event)

    when {
        targetId == OuterFrameBeginTargetId && type == NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN -> {
            val ce = OH_ArkUI_NodeEvent_GetNodeComponentEvent(event) ?: return@staticCFunction
            val rawVp = ce.pointed.data[0].f32
            if (!st.scrollFromInnerCompose) {
                // Outer scrolls freely. Don't ask inner — leave data[0] unchanged.
                return@staticCFunction
            }
            // ArkUI ScrollState (data[1].i32): 1 = Scroll, 2 = Fling. NestedScrollSource:
            // 1=UserInput, 2=SideEffect (i.e. fling).
            val state = ce.pointed.data[1].i32
            val source = if (state == 2) NestedScrollSource.SideEffect else NestedScrollSource.UserInput
            val consumedPx = st.bridge.dispatchPreScroll(rawVp * st.density, source)
            val consumedVp = consumedPx / st.density
            ce.pointed.data[0].f32 = rawVp - consumedVp
        }
        type == NODE_TOUCH_EVENT -> {
            val ie = OH_ArkUI_NodeEvent_GetInputEvent(event) ?: return@staticCFunction
            if (OH_ArkUI_UIInputEvent_GetAction(ie) != UI_TOUCH_EVENT_ACTION_DOWN) return@staticCFunction
            when (targetId) {
                ComposeTouchTargetId -> st.scrollFromInnerCompose = true
                OuterTouchTargetId -> st.scrollFromInnerCompose = false
            }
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
     * Register NODE_TOUCH_EVENT on [handle] with target ID for "Compose item". TouchDown on this
     * handle sets `scrollFromInnerCompose = true` so subsequent outer FRAME_BEGIN delegates to
     * inner Compose.
     */
    fun trackComposeItem(handle: ArkUI_NodeHandle) {
        KArkUINativeNodeAPI.addNodeEventReceiver(handle, cApiOuterNestedScrollEventReceiver)
        KArkUINativeNodeAPI.registerNodeEvent(
            handle, NODE_TOUCH_EVENT, ComposeTouchTargetId, ref.asCPointer()
        )
        ref.get().itemHandles.add(handle)
    }

    /** Mirror of [trackComposeItem] for outer-only items; TouchDown clears the flag. */
    fun trackOuterItem(handle: ArkUI_NodeHandle) {
        KArkUINativeNodeAPI.addNodeEventReceiver(handle, cApiOuterNestedScrollEventReceiver)
        KArkUINativeNodeAPI.registerNodeEvent(
            handle, NODE_TOUCH_EVENT, OuterTouchTargetId, ref.asCPointer()
        )
        ref.get().itemHandles.add(handle)
    }

    fun dispose() {
        val state = ref.get()
        for (h in state.itemHandles) {
            KArkUINativeNodeAPI.unregisterNodeEvent(h, NODE_TOUCH_EVENT)
            KArkUINativeNodeAPI.removeNodeEventReceiver(h, cApiOuterNestedScrollEventReceiver)
        }
        state.itemHandles.clear()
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
    bridge: ArkUIChildScrollBridge,
    density: Float,
): CApiOuterNestedScrollInstall {
    val state = CApiOuterNestedScrollState(bridge, density)
    val ref = StableRef.create(state)
    KArkUINativeNodeAPI.removeNodeEventReceiver(outerHandle, cApiOuterNestedScrollEventReceiver)
    KArkUINativeNodeAPI.addNodeEventReceiver(outerHandle, cApiOuterNestedScrollEventReceiver)
    KArkUINativeNodeAPI.registerNodeEvent(
        outerHandle, NODE_SCROLL_EVENT_ON_SCROLL_FRAME_BEGIN, OuterFrameBeginTargetId, ref.asCPointer()
    )
    return CApiOuterNestedScrollInstall(outerHandle, ref)
}
