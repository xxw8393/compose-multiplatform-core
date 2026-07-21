/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/**
 * **Nested-scroll @CName re-export shim file (export module).**
 *
 * Houses the public `@CName`-exported NAPI entry points used by the cpp wrapper
 * (`arkui_view_controller_wrapper.cpp`) for ArkTS / ETS to drive nested-scroll behavior.
 * These symbols **must always exist** for the cpp wrapper's static link to succeed —
 * regardless of which renderer backend is active — so they live here in the common export
 * surface even though nested scroll is conceptually fusion-only.
 *
 * Under fusion renderer the calls flow through to real bridges; under skia self-rendering
 * they degrade gracefully to no-op (see
 * `androidx.compose.ui.arkui.ArkUIViewControllerNestedScrollBridge.kt` for the inner shims).
 */
@file:Suppress("FunctionName")

package androidx.compose.export.ui.arkui

import androidx.compose.export.annotation.InternalExportApi
import androidx.compose.ui.arkui._ArkUIViewController_consumeOuterScroll
import androidx.compose.ui.arkui._ArkUIViewController_setNestedScrollInterop
import androidx.compose.ui.arkui._ArkUIViewController_setParentScrollBridge
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@InternalExportApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setParentScrollBridge")
fun _Export_ArkUIViewController_setParentScrollBridge(controllerRef: COpaquePointer, scroller: napi_value) =
    _ArkUIViewController_setParentScrollBridge(controllerRef, scroller)

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@InternalExportApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_setNestedScrollInterop2")
fun _Export_ArkUIViewController_setNestedScrollInterop(
    controllerRef: COpaquePointer,
    interop: napi_value,
) = _ArkUIViewController_setNestedScrollInterop(controllerRef, interop)

@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
@InternalExportApi
@CName("androidx_compose_ui_arkui_ArkUIViewController_consumeOuterScroll")
fun _Export_ArkUIViewController_consumeOuterScroll(
    controllerRef: COpaquePointer,
    offsetVp: Float,
    sourceInt: Int
): Float = _ArkUIViewController_consumeOuterScroll(controllerRef, offsetVp, sourceInt)
