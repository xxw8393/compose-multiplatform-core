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
import androidx.compose.ui.napi.call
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
