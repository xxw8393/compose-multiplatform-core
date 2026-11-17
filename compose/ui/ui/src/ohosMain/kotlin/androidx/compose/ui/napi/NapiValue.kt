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

package androidx.compose.ui.napi

import kotlin.native.ref.createCleaner
import kotlinx.coroutines.launch
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value


/**
 * Kotlin administrative [napi_value]；Held by Kotlin Yeah [napi_value] and automatically releases the Kotlin [napi_value] references
 *
 * @author gavinbaoliu
 * @since 2024/11/29
 */
interface NapiValue {
    /**
     * obtain the original [napi_value]，Because of the memory defragmentation that occurs when JavaScript is running, the [napi_value] It should not be stored for long periods of time, and should only be used on the current call stack
     */
    val rawValue: napi_value
}

internal class NapiValueImpl(napiValue: napi_value) : NapiValue {

    private val reference: napi_ref? = JsEnv.createReference(napiValue)

    // holds a reference to cleaner
    private val cleaner = createCleaner(reference) { reference ->
        JsCleanerCoroutineScope.launch {
            JsEnv.deleteReference(reference)
        }
    }

    override val rawValue: napi_value
        get() = JsEnv.getReferenceValue(reference)
            ?: throw IllegalStateException("NapiValue($this) get raw value from $reference failed.")
}