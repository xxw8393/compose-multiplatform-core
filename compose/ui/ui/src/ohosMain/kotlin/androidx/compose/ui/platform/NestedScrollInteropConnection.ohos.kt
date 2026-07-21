/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 THL A29 Limited, a Tencent company. All rights reserved.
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

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.unit.Velocity
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Creates the connection that delegates Compose nested-scroll phases to the policy object
 * supplied through the ArkTS Compose component's `nestedScroll` property.
 */
@Composable
fun rememberNestedScrollInteropConnection(): NestedScrollConnection {
    val controller = LocalArkUIViewController.current as InternalArkUIViewController
    val ref = (controller as BasicArkUIViewController).nestedScrollInteropRef
        ?: return remember { NoOpNestedScrollConnection }
    return remember(ref, controller.density) {
        OhosNestedScrollInteropConnection(ref, controller.density)
    }
}

private object NoOpNestedScrollConnection : NestedScrollConnection

internal class OhosNestedScrollInteropConnection(
    private val interopRef: napi_ref,
    private val density: Float,
) : NestedScrollConnection {
    private var inert = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (inert) return Offset.Zero
        return callInterop(
            method = "onPreScroll",
            available.x / density,
            available.y / density,
        )
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (inert) return Offset.Zero
        return callInterop(
            method = "onPostScroll",
            consumed.x / density,
            consumed.y / density,
            available.x / density,
            available.y / density,
        )
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (inert) return Velocity.Zero
        val result = callInterop(
            method = "onPreFling",
            available.x / density,
            available.y / density,
        )
        return Velocity(result.x, result.y)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        if (inert) return Velocity.Zero
        val result = callInterop(
            method = "onPostFling",
            consumed.x / density,
            consumed.y / density,
            available.x / density,
            available.y / density,
        )
        return Velocity(result.x, result.y)
    }

    private fun callInterop(method: String, vararg argsVp: Float): Offset {
        val receiver = JsEnv.getReferenceValue(interopRef) ?: return disable()
        val function = JsEnv.getProperty(receiver, method.nApiValue()) ?: return disable()
        if (JsEnv.isUndefined(function)) return disable()
        val result = JsEnv.callFunction(
            receiver,
            function,
            *argsVp.map { it.toDouble().nApiValue() }.toTypedArray(),
        ) ?: return Offset.Zero
        return parseResult(result)
    }

    private fun parseResult(result: napi_value): Offset {
        val consumedX = JsEnv.getValueDouble(
            JsEnv.getProperty(result, "consumedX".nApiValue()),
        ) ?: 0.0
        val consumedY = JsEnv.getValueDouble(
            JsEnv.getProperty(result, "consumedY".nApiValue()),
        ) ?: 0.0
        return Offset(
            x = (consumedX * density).toFloat(),
            y = (consumedY * density).toFloat(),
        )
    }

    private fun disable(): Offset {
        if (!inert) {
            println("NestedScrollInterop: disabled because ArkTS policy is unavailable")
            inert = true
        }
        return Offset.Zero
    }
}
