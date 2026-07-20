/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.interop

import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.napi.JsFunction
import androidx.compose.ui.napi.jsFunction
import androidx.compose.ui.napi.set

/**
 * Fusion-renderer-only nested scroll bridge.
 *
 * Registers two NAPI callbacks (`onNestedPreScroll`, `onNestedPostScroll`) on the ArkTS
 * `ArkUIView` instance so that ArkTS-side scrollables can forward unconsumed scroll deltas
 * back into Compose via the supplied [dispatcher]. Lifecycle is wired into the base
 * [ArkUIView] via its generic `onBindJsHooks` / `onDisposeHooks`, so the base class stays
 * agnostic of nested-scroll concepts.
 *
 * This file lives only in the `fusionRenderer` source set; the skia source set never sees it.
 */
internal fun ArkUIView.installFusionNestedScroll(dispatcher: NestedScrollDispatcher) {
    var jsOnNestedPreScroll: JsFunction<ArkUIView, Float>? = null
    var jsOnNestedPostScroll: JsFunction<ArkUIView, Unit>? = null

    onBindJsHooks.add {
        val ref = jsArkUIViewRef ?: return@add
        val pre = jsFunction(this) { dy: Float? ->
            dispatcher.dispatchPreScroll(
                Offset(0f, dy ?: 0f),
                NestedScrollSource.UserInput
            ).y
        }
        ref["onNestedPreScroll"] = pre.jsValue
        jsOnNestedPreScroll = pre

        val post = jsFunction(this) { dyConsumed: Float?, dyUnconsumed: Float? ->
            dispatcher.dispatchPostScroll(
                consumed = Offset(0f, dyConsumed ?: 0f),
                available = Offset(0f, dyUnconsumed ?: 0f),
                source = NestedScrollSource.UserInput
            )
            Unit
        }
        ref["onNestedPostScroll"] = post.jsValue
        jsOnNestedPostScroll = post
    }

    onDisposeHooks.add {
        val ref = jsArkUIViewRef
        if (ref != null) {
            ref["onNestedPreScroll"] = null
            ref["onNestedPostScroll"] = null
        }
        jsOnNestedPreScroll?.dispose()
        jsOnNestedPreScroll = null
        jsOnNestedPostScroll?.dispose()
        jsOnNestedPostScroll = null
    }
}
