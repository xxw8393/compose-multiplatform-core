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

@file:Suppress("FunctionName")

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.createControllerNapiValue
import androidx.compose.ui.arkui.extra.ExtraStorage
import androidx.compose.ui.arkui.extra.Key
// import androidx.compose.ui.arkui.getController
// import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_unwrapController
// import kotlinx.cinterop.COpaquePointer
// import kotlinx.cinterop.CPointerVarOf
// import kotlinx.cinterop.alloc
// import kotlinx.cinterop.memScoped
// import kotlinx.cinterop.ptr
// import kotlinx.cinterop.value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Create a ComposeArkUIViewController containing Compose UI components for accessing the Hongmeng ArkUI view system
 *
 * @return [ArkUIViewController] of [napi_value]
 * @author gavinbaoliu
 * @since 2024/5/21
 */
@OptIn(InternalComposeUiApi::class)
fun ComposeArkUIViewController(
    env: napi_env,
    content: @Composable () -> Unit
): napi_value = ComposeArkUIViewController(env, configure = {}, content = content)

/**
 * Create a ComposeArkUIViewController containing Compose UI components for accessing the Hongmeng ArkUI view system
 *
 * @return [ArkUIViewController] of [napi_value]
 */
@OptIn(InternalComposeUiApi::class)
fun ComposeArkUIViewController(
    env: napi_env,
    configure: ComposeArkUIViewControllerConfiguration.() -> Unit = {},
    content: @Composable () -> Unit
): napi_value {
    val config = ComposeArkUIViewControllerConfiguration().apply(configure)
    val controller = ComposeArkUIViewContainer(config, content)
    controller.env = env
    return controller.createControllerNapiValue(env)
}

/** Result of writing a host-owned value into an [ArkUIViewController]'s extra storage. */
enum class ArkUIViewControllerExtraWriteStatus {
    SUCCESS,
    INVALID_ARGUMENT,
    NOT_CONTROLLER,
    DISPOSED,
    WRONG_ENV,
    WRONG_THREAD,
    NAPI_FAILURE,
    WRITE_FAILURE,
}

// /**
//  * Writes a host capability into the controller represented by [controllerRef].
//  *
//  * The wrapper layout and Kotlin/Native stable reference remain internal to Compose. A `null`
//  * [value] removes the entry, matching the semantics of the controller's extra storage.
//  */
// fun <T> setComposeArkUIViewControllerExtra(
//     env: napi_env,
//     controllerRef: napi_value?,
//     key: Key<T>,
//     value: T?,
// ): ArkUIViewControllerExtraWriteStatus {
//     if (controllerRef == null) {
//         return ArkUIViewControllerExtraWriteStatus.INVALID_ARGUMENT
//     }
//
//     return try {
//         memScoped {
//             val controllerPointer: CPointerVarOf<COpaquePointer> = alloc()
//             controllerPointer.value = null
//             val resolveStatus = androidx_compose_ui_arkui_utils_unwrapController(
//                 env,
//                 controllerRef,
//                 controllerPointer.ptr,
//             )
//             val failure = when (resolveStatus) {
//                 CONTROLLER_RESOLVE_SUCCESS -> null
//                 CONTROLLER_RESOLVE_INVALID_ARGUMENT ->
//                     ArkUIViewControllerExtraWriteStatus.INVALID_ARGUMENT
//                 CONTROLLER_RESOLVE_NOT_CONTROLLER ->
//                     ArkUIViewControllerExtraWriteStatus.NOT_CONTROLLER
//                 CONTROLLER_RESOLVE_WRONG_ENV ->
//                     ArkUIViewControllerExtraWriteStatus.WRONG_ENV
//                 CONTROLLER_RESOLVE_WRONG_THREAD ->
//                     ArkUIViewControllerExtraWriteStatus.WRONG_THREAD
//                 CONTROLLER_RESOLVE_NAPI_FAILURE ->
//                     ArkUIViewControllerExtraWriteStatus.NAPI_FAILURE
//                 else -> ArkUIViewControllerExtraWriteStatus.NAPI_FAILURE
//             }
//             if (failure != null) {
//                 logControllerExtraWriteRejected(failure, nativeStatus = resolveStatus)
//                 return@memScoped failure
//             }
//
//             val controller = controllerPointer.value?.getController()
//             writeComposeArkUIViewControllerExtra(controller?.extras, key, value)
//         }
//     } catch (throwable: Throwable) {
//         logControllerExtraWriteRejected(
//             ArkUIViewControllerExtraWriteStatus.NAPI_FAILURE,
//             cause = throwable,
//         )
//         ArkUIViewControllerExtraWriteStatus.NAPI_FAILURE
//     }
// }

internal fun <T> writeComposeArkUIViewControllerExtra(
    extras: ExtraStorage?,
    key: Key<T>,
    value: T?,
): ArkUIViewControllerExtraWriteStatus {
    if (extras == null) {
        logControllerExtraWriteRejected(ArkUIViewControllerExtraWriteStatus.DISPOSED)
        return ArkUIViewControllerExtraWriteStatus.DISPOSED
    }
    return try {
        extras[key] = value
        ArkUIViewControllerExtraWriteStatus.SUCCESS
    } catch (throwable: Throwable) {
        logControllerExtraWriteRejected(
            ArkUIViewControllerExtraWriteStatus.WRITE_FAILURE,
            cause = throwable,
        )
        ArkUIViewControllerExtraWriteStatus.WRITE_FAILURE
    }
}

private fun logControllerExtraWriteRejected(
    status: ArkUIViewControllerExtraWriteStatus,
    nativeStatus: Int? = null,
    cause: Throwable? = null,
) {
    try {
        val nativeStatusDetail = nativeStatus?.let { " nativeStatus=$it" }.orEmpty()
        println("ComposeOHOS Controller extras write rejected status=$status$nativeStatusDetail")
        cause?.printStackTrace()
    } catch (_: Throwable) {
        // Diagnostics must not turn a handled bridge failure into a native boundary exception.
    }
}

private const val CONTROLLER_RESOLVE_SUCCESS = 0
private const val CONTROLLER_RESOLVE_INVALID_ARGUMENT = 1
private const val CONTROLLER_RESOLVE_NOT_CONTROLLER = 2
private const val CONTROLLER_RESOLVE_WRONG_ENV = 3
private const val CONTROLLER_RESOLVE_WRONG_THREAD = 4
private const val CONTROLLER_RESOLVE_NAPI_FAILURE = 5
