/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.arkui

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.napi.asBoolean
import androidx.compose.ui.napi.asFloat
import androidx.compose.ui.napi.call
import androidx.compose.ui.napi.nApiValue
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import androidx.compose.ui.interop.ArkUIView

/** For interop placeholder, just consume the down event. */
private val PointerInteropPlaceholderDispatcher = { touchEvent: TouchEvent ->
    touchEvent.type == TouchEvent.ACTION_DOWN
}

/**
 * Shared skeleton for the two RenderNode-path pointer-interop filters.
 *
 * The filter is remembered so the same instance survives recomposition; otherwise a fresh
 * [PointerInteropFilter] would be inserted into the modifier chain each time, detaching the
 * previous one from HitPathTracker and breaking any DOWN→UP stream spanning the recomposition.
 *
 * [claim] decides what [PointerInteropFilter.onTouchEvent] returns, which in turn drives the
 * filter's internal DispatchToViewState on DOWN:
 * - returning true keeps state = Dispatching, forwarding subsequent UP/MOVE/CANCEL to the native view;
 * - returning false flips state to NotDispatching, cutting the native view out of the rest of the stream.
 */
@ExperimentalComposeUiApi
private inline fun Modifier.pointerInteropFilterRenderNodeBase(
    view: napi_ref?,
    crossinline bindRequestDisallow: (RequestDisallowInterceptTouchEvent) -> Unit,
    stopPropagation: Boolean,
    crossinline claim: (touchEvent: TouchEvent, nativeRes: Boolean) -> Boolean
): Modifier = composed {
    val filter = remember { PointerInteropFilter() }
    val requestDisallowInterceptTouchEvent = remember { RequestDisallowInterceptTouchEvent() }
    filter.requestDisallowInterceptTouchEvent = requestDisallowInterceptTouchEvent
    // Wire native-side PanGestureDetector → Compose-side disallowIntercept. Without this, the
    // embedded scrollable's ArkUI/CAPI parent cannot tell the Compose parent (e.g. outer
    // LazyColumn) to stop intercepting, so Compose wins the slop race and sends ACTION_CANCEL,
    // killing nested scroll. ArkTS path wires onto ArkUIView (ArkUIHolder.PanGestureDetector);
    // CAPI path wires onto FusionNativeArkUIView via the napi binder set by callers.
    bindRequestDisallow(requestDisallowInterceptTouchEvent)
    filter.onTouchEvent = { touchEvent ->
        val res = view.call("onTouchEvent", touchEvent.nativeEvent).asBoolean() ?: false
        if (stopPropagation) {
            filter.disallowIntercept = res
        }
        claim(touchEvent, res)
    }
    filter
}

/** Native view decides the stream: trust the DOWN return value of the ArkUI view. */
@ExperimentalComposeUiApi
internal fun Modifier.pointerInteropFilterRenderNode(arkUIView: ArkUIView, stopPropagation: Boolean): Modifier =
    pointerInteropFilterRenderNodeBase(
        view = arkUIView.jsArkUIViewRef,
        bindRequestDisallow = { sink -> arkUIView.onRequestDisallowInterceptTouchEvent = sink },
        stopPropagation = stopPropagation
    ) { _, res -> res }

/**
 * C→A same-axis driver filter (outer Compose + inner ArkTS). The inner sets
 * `enableScrollInteraction(false)` so it never claims a pan; combined with this filter the result is:
 * - **tap**: claim DOWN → Dispatching, so DOWN+UP reach the inner and its click fires;
 * - **drag**: disallowIntercept stays false (stopPropagation=false), so the outer Compose scrollable
 *   wins the pan on slop, sends the inner a CANCEL, then drives the inner via its onPreScroll.
 *
 * On DOWN it registers this view's `driveInnerScroll(dyVp)` into [C2AActiveInner] (which inner is
 * under the finger, for multi-inner outers). Cleared on **UP only** (tap end) — NOT on CANCEL, since
 * CANCEL means the outer just took over the drag and still needs to drive this inner. Disposal
 * (onDispose) and the outer connection's onPostFling are the other authoritative clears.
 */
@ExperimentalComposeUiApi
internal fun Modifier.pointerInteropFilterC2ADriver(arkUIView: ArkUIView, stopPropagation: Boolean): Modifier =
    pointerInteropFilterRenderNodeBase(
        view = arkUIView.jsArkUIViewRef,
        bindRequestDisallow = { sink -> arkUIView.onRequestDisallowInterceptTouchEvent = sink },
        stopPropagation = false  // never force disallowIntercept → outer LazyColumn can intercept the drag
    ) { touchEvent, _ ->
        when (touchEvent.type) {
            TouchEvent.ACTION_DOWN -> {
                val ref = arkUIView.jsArkUIViewRef
                C2AActiveInner.set(arkUIView) { dyVp ->
                    ref.call("driveInnerScroll", dyVp.nApiValue()).asFloat() ?: 0f
                }
            }
            TouchEvent.ACTION_UP -> C2AActiveInner.clearIf(arkUIView)  // tap/drag-on-inner ended
            // ACTION_CANCEL: outer took over the drag — keep active so onPreScroll can drive it.
        }
        // Placeholder-dispatcher: claim DOWN → Dispatching (forward UP/MOVE/CANCEL to the inner so
        // taps complete); the outer still intercepts drags via slop (disallowIntercept=false).
        touchEvent.type == TouchEvent.ACTION_DOWN
    }

/**
 * Compose-side claims the stream: DOWN is always treated as consumed so the filter keeps
 * forwarding UP/MOVE/CANCEL to the native view. Needed for CAPI nodes with deferred-resolution
 * gestures (e.g. ArkUI Button's click recognizer) whose postTouchEvent returns false on DOWN
 * because the gesture hasn't resolved yet — using that as the state-machine signal loses UP.
 *
 * [bindRequestDisallow] is invoked once with the [RequestDisallowInterceptTouchEvent] sink so
 * the caller can route ArkTS-side disallow callbacks (e.g. via NAPI) into Compose's filter.
 * Pass a no-op lambda when the embedded native node doesn't have a reverse channel (legacy CAPI
 * buttons etc.).
 */
@ExperimentalComposeUiApi
internal fun Modifier.pointerInteropPlaceholderFilterRenderNode(
    view: napi_ref?,
    bindRequestDisallow: (RequestDisallowInterceptTouchEvent) -> Unit,
    stopPropagation: Boolean
): Modifier =
    pointerInteropFilterRenderNodeBase(view, bindRequestDisallow, stopPropagation) { touchEvent, _ ->
        PointerInteropPlaceholderDispatcher(touchEvent)
    }

/**
 * CAPI C→A same-axis driver filter — the CAPI mirror of [pointerInteropFilterC2ADriver].
 *
 * The inner CAPI Scroll node has `enableScrollInteraction(false)`, so it never claims a pan; this
 * filter registers a native [drive] closure (driving the node via `NODE_SCROLL_BY`, see
 * `C2ACApiDriver`) into [C2AActiveInner] on DOWN keyed by [owner] (which inner is under the finger,
 * for multi-inner outers like S15's groups). Semantics match the ArkTS driver filter:
 * - **tap**: claim DOWN → Dispatching, so DOWN+UP reach the inner and its click fires;
 * - **drag**: stopPropagation=false keeps disallowIntercept off, so the outer LazyColumn wins the
 *   pan on slop and then drives the inner via its onPreScroll.
 *
 * Cleared on **UP only** (tap end) — NOT on CANCEL (CANCEL = outer took over the drag and still
 * needs to drive this inner). Disposal and the outer connection's onPostFling are the other clears.
 */
@ExperimentalComposeUiApi
internal fun Modifier.pointerInteropPlaceholderFilterC2ADriverRenderNode(
    view: napi_ref?,
    bindRequestDisallow: (RequestDisallowInterceptTouchEvent) -> Unit,
    owner: Any,
    drive: (Float) -> Float
): Modifier =
    pointerInteropFilterRenderNodeBase(
        view = view,
        bindRequestDisallow = bindRequestDisallow,
        stopPropagation = false  // never force disallowIntercept → outer LazyColumn can intercept the drag
    ) { touchEvent, _ ->
        when (touchEvent.type) {
            TouchEvent.ACTION_DOWN -> C2AActiveInner.set(owner, drive)
            TouchEvent.ACTION_UP -> C2AActiveInner.clearIf(owner)  // tap/drag-on-inner ended
            // ACTION_CANCEL: outer took over the drag — keep active so onPreScroll can drive it.
        }
        touchEvent.type == TouchEvent.ACTION_DOWN
    }
