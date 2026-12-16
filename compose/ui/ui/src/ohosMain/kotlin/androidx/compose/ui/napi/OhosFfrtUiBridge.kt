/*
 * Copyright 2025 The Android Open Source Project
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

@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.ExperimentalSkikoApi::class,
)
@file:Suppress("ReturnCount")

package androidx.compose.ui.napi

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.staticCFunction
import org.jetbrains.skia.OhosFfrtUi
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_add_env_cleanup_hook
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ok
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_release_threadsafe_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_threadsafe_function_call_js
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_threadsafe_function_release_mode
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * One process-wide completion callback for [OhosFfrtUi].
 *
 * A later parallel decode calls [OhosFfrtUiBridge.ensureBound], then [OhosFfrtUi.submit] with its
 * own C work function. The work pointer runs on ffrt and must not enter Kotlin. The deliver
 * function runs on this UI thread and owns the job. [OhosFfrtUi.dispatchOrphans] belongs in that
 * caller's UI drain, so a failed completion is not left on the worker.
 */
private val ffrtUiTrampoline: napi_threadsafe_function_call_js =
    staticCFunction {
        _: napi_env?,
        _: napi_value?,
        _: COpaquePointer?,
        data: COpaquePointer?,
        ->
        if (data != null) OhosFfrtUi.dispatch(data)
    }

internal object OhosFfrtUiBridge {
    private var boundEnv: napi_env? = null

    fun ensureBound(): Boolean {
        if (!JsEnv.isOnNapiOwnerThread()) return false
        val env = JsEnv.getEnv() ?: return false
        if (boundEnv != null) return boundEnv == env
        val created = JsEnv.createThreadsafeFunction("ohosFfrtUi", ffrtUiTrampoline) ?: return false
        try {
            if (!OhosFfrtUi.bind(created)) return false
            val cleanup =
                staticCFunction { data: COpaquePointer? ->
                    if (data != null) OhosFfrtUi.unbind(data)
                    OhosFfrtUiBridge.boundEnv = null
                }
            if (napi_add_env_cleanup_hook(env, cleanup, created) != napi_ok) {
                OhosFfrtUi.unbind(created)
                return false
            }
            boundEnv = env
            return true
        } finally {
            // A successful bind holds its own reference until the cleanup hook runs.
            napi_release_threadsafe_function(created, napi_threadsafe_function_release_mode.napi_tsfn_release)
        }
    }
}
