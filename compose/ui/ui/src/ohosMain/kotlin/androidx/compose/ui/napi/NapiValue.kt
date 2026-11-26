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
 * A [napi_value] owned by Kotlin. The reference is dropped when this Kotlin object is destroyed.
 *
 * @author gavinbaoliu
 * @since 2024/11/29
 */
interface NapiValue {
    /**
     * The raw [napi_value]. JavaScript may compact memory, so do not keep it.
     * Use it only on the current call stack.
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