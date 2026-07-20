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

package androidx.compose.ui.arkui.messenger

import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.NapiValue
import androidx.compose.ui.napi.NapiValueImpl
import androidx.compose.ui.napi.nApiValue
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valuetype


/**
 * A proxy for a remote messenger
 *
 * @author gavinbaoliu
 * @since 2025/3/14
 */
internal interface RemoteMessenger {
    fun handle(type: String, message: String): String?
}

internal class RemoteMessengerImpl(value: napi_value) : RemoteMessenger, NapiValue by NapiValueImpl(value) {
    override fun handle(type: String, message: String): String? {
        val handleFunction = JsEnv.getNamedProperty(rawValue, "handle")
        if (handleFunction == null) {
            return null
        }

        val typeValue = type.nApiValue()
        if (typeValue == null) {
            return null
        }

        val messageValue = message.nApiValue()
        if (messageValue == null) {
            return null
        }

        val result = JsEnv.callFunction(rawValue, handleFunction, typeValue, messageValue)
        return coerceMessengerHandleResultToString(result)
    }
}

/**
 * ArkTS [MessengerImpl.handle] is typed as `string | null`, but handlers may omit `return` and yield
 * `undefined`, or return numbers; [napi_get_value_string_utf8] then fails with [napi_string_expected] (3).
 */
private fun coerceMessengerHandleResultToString(result: napi_value?): String? {
    if (result == null) return null
    return when (JsEnv.getType(result) ?: return null) {
        napi_valuetype.napi_string -> JsEnv.getValueStringUtf8(result)
        napi_valuetype.napi_number -> JsEnv.getValueDouble(result)?.toString()
        napi_valuetype.napi_boolean -> JsEnv.getValueBool(result)?.toString()
        napi_valuetype.napi_null,
        napi_valuetype.napi_undefined -> null
        else -> null
    }
}