/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(ExperimentalForeignApi::class, InternalComposeApi::class)

package androidx.compose.ui.arkui.nestedscroll

import androidx.compose.ui.annotation.InternalComposeApi
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.ParentScrollBridgeBinderKey
import androidx.compose.ui.arkui.ParentScrollBridgeDisposerKey
import androidx.compose.ui.arkui.extra.Key
import androidx.compose.ui.arkui.extra.getOrPut
import androidx.compose.ui.arkui.extra.key
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.call
import androidx.compose.ui.napi.nApiValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * **Fusion-renderer–only nested-scroll data type.**
 *
 * Bridge that forwards unconsumed scroll from a Compose child to an ArkUI parent scrollable
 * (List / Scroll / Grid). Calls ArkTS-side `scroller.scrollBy(...)` via NAPI.
 *
 * The actual [androidx.compose.ui.input.nestedscroll.NestedScrollConnection] is assembled
 * by the fusion-side `rememberFusionParentNestedScrollConnection`, exposed to common callers
 * through [androidx.compose.ui.platform.NestedScrollSupport.rememberParentNestedScrollConnection].
 *
 * Lives in the fusion source set — common code never references this type. Sample / public
 * callers obtain a connection via `rememberParentNestedScrollConnection(controller)` in common.
 *
 * Usage (Kotlin side, common):
 * ```kotlin
 * val controller = LocalArkUIViewController.current
 * val connection = rememberParentNestedScrollConnection(controller)
 * LazyColumn(modifier = Modifier.nestedScroll(connection)) { ... }
 * ```
 *
 * ArkTS side binds the parent Scroller via `controller.setParentScrollBridge(scroller)`.
 */
class ArkUIParentScrollBridge {
    private var scrollerRef: napi_ref? = null

    fun bind(scroller: napi_value) {
        scrollerRef?.let { JsEnv.deleteReference(it) }
        scrollerRef = JsEnv.createReference(scroller)
    }

    fun scrollByVp(dxVp: Float, dyVp: Float) {
        scrollerRef?.call("scrollBy", dxVp.nApiValue(), dyVp.nApiValue())
    }

    /**
     * Releases the retained napi_ref to the ArkTS-side Scroller. Idempotent; safe to call
     * multiple times. Invoked from [androidx.compose.ui.arkui.BasicArkUIViewController.disposeAnything]
     * via the disposer registered into [ParentScrollBridgeDisposerKey] at lazy bridge creation.
     */
    fun dispose() {
        scrollerRef?.let { JsEnv.deleteReference(it) }
        scrollerRef = null
    }
}

private val ParentScrollBridgeKey: Key<ArkUIParentScrollBridge> by key()

/**
 * Extension property: lazily creates an [ArkUIParentScrollBridge] associated with this
 * controller. On first access, registers a binder into [ParentScrollBridgeBinderKey] so
 * the common NAPI entry `_ArkUIViewController_setParentScrollBridge` can route the
 * ArkTS-side scroller to this bridge.
 *
 * Triggered eagerly from the common @CName entry via the fusion strategy's
 * `ensureParentScrollBridgeRegistered` — this guarantees the binder is in place before
 * ETS's `aboutToAppear` call lands. Under skia the strategy is no-op so this getter is
 * never reached.
 */
val ArkUIViewController.parentScrollBridge: ArkUIParentScrollBridge
    get() = extras.getOrPut(ParentScrollBridgeKey) {
        val bridge = ArkUIParentScrollBridge()
        extras[ParentScrollBridgeBinderKey] = { scroller -> bridge.bind(scroller) }
        extras[ParentScrollBridgeDisposerKey] = { bridge.dispose() }
        bridge
    }
