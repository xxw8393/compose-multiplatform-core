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

import androidx.compose.ui.Modifier
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.jsFunction
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.napi.set
import androidx.compose.ui.node.TrackInteropModifierElement
import org.jetbrains.skiko.ExternalRenderNode
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref

fun ArkUIView.bindExternalRenderNode(externalRenderNode: ExternalRenderNode) {
    jsMapFrameNodePos?.let {
        jsArkUIViewRef["mapFrameNodePos"] = null
        it.dispose()
    }
    val newJsMapFrameNodePos = jsFunction(this) { _: Int?, _: Int?, x: Double?, y: Double? ->
        if (x == null || y == null) {
            return@jsFunction JsEnv.getUndefined()
        }
        val (px, py) = externalRenderNode.mapPointFromGlobal(x, y)
        val arr = JsEnv.createArray(2)
        JsEnv.setElement(arr, 0, px.nApiValue())
        JsEnv.setElement(arr, 1, py.nApiValue())
        arr
    }
    jsArkUIViewRef["mapFrameNodePos"] = newJsMapFrameNodePos.jsValue
    jsMapFrameNodePos = newJsMapFrameNodePos
}

internal fun Modifier.trackUIKitInteropRenderNode(
    view: napi_ref
): Modifier = this then TrackInteropModifierElement(
    nativeView = view
)
