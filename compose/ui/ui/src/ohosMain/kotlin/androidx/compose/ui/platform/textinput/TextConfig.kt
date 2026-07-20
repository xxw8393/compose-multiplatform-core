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

package androidx.compose.ui.platform.textinput

import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valuetype

internal enum class InputType(val value: Int) {
    NONE(-1),   // No input type.
    TEXT(0),   // Plain text.
    MULTILINE(1),   // Multiline text.
    NUMBER(2),   // Numeric.
    PHONE(3),   // Phone number.
    DATETIME(4),   // Date/time.
    EMAIL_ADDRESS(5),   // Email address.
    URL(6),   // URL.
    VISIBLE_PASSWORD(7),   // Visible password.
    NUMBER_PASSWORD11(8),   // Numeric password.
}

/**
 * Enter key behavior; values align with `@ohos.inputMethod`.EnterKeyType.
 */
internal enum class EnterKeyType(val value: Int) {
    UNSPECIFIED(0),   // Unspecified.
    NONE(1),   // None.
    GO(2),   // Go.
    SEARCH(3),   // Search.
    SEND(4),   // Send.
    NEXT(5),   // Next.
    DONE(6),   // Done.
    PREVIOUS(7),   // Previous.
    NEWLINE(8),   // Newline.
}

/**
 * Values align with `@ohos.inputMethod`.CapitalizeMode (since API 20).
 */
internal enum class OhosCapitalizeMode(val value: Int) {
    NONE(0),
    SENTENCES(1),
    WORDS(2),
    CHARACTERS(3),
}

internal class OhosTextConfig(private val imeOptions: ImeOptions) {

    val inputType: InputType
    val enterKeyType: EnterKeyType
    val capitalizeMode: OhosCapitalizeMode

    init {
        val baseInputType =
            when (imeOptions.keyboardType) {
                KeyboardType.Text -> InputType.TEXT
                KeyboardType.Ascii -> InputType.TEXT
                KeyboardType.Number -> InputType.NUMBER
                KeyboardType.Phone -> InputType.PHONE
                KeyboardType.Uri -> InputType.URL
                KeyboardType.Email -> InputType.EMAIL_ADDRESS
                KeyboardType.Password -> InputType.VISIBLE_PASSWORD
                KeyboardType.NumberPassword -> InputType.NUMBER_PASSWORD11
                KeyboardType.Decimal -> InputType.NUMBER
                KeyboardType.Unspecified -> InputType.TEXT
                else -> InputType.NONE
            }

        // Honor ImeOptions.singleLine: for plain text, OHOS IME expects textInputType MULTILINE so
        // the soft keyboard can offer a newline enter key. Keep EMAIL_ADDRESS / URL as-is so the
        // IME keeps specialized layouts (enter key newline still comes from [enterKeyType] below).
        this.inputType =
            if (!imeOptions.singleLine && baseInputType.canBeMultilineTextField()) {
                InputType.MULTILINE
            } else {
                baseInputType
            }

        this.enterKeyType =
            when {
                !imeOptions.singleLine &&
                    (imeOptions.imeAction == ImeAction.Default ||
                        imeOptions.imeAction == ImeAction.Unspecified) ->
                        // Official OHOS EnterKeyType.NEWLINE for multiline soft keyboard.
                        EnterKeyType.NEWLINE
                else ->
                    when (imeOptions.imeAction) {
                        ImeAction.Default -> EnterKeyType.UNSPECIFIED
                        ImeAction.Go -> EnterKeyType.GO
                        ImeAction.Search -> EnterKeyType.SEARCH
                        ImeAction.Send -> EnterKeyType.SEND
                        ImeAction.Previous -> EnterKeyType.PREVIOUS
                        ImeAction.Next -> EnterKeyType.NEXT
                        ImeAction.Done -> EnterKeyType.DONE
                        ImeAction.Unspecified -> EnterKeyType.UNSPECIFIED
                        else -> EnterKeyType.NONE
                    }
            }

        // Match Android: text capitalization hints only apply to text-class editors.
        this.capitalizeMode =
            if (inputType.supportsCapitalizeMode()) {
                when (imeOptions.capitalization) {
                    KeyboardCapitalization.Characters -> OhosCapitalizeMode.CHARACTERS
                    KeyboardCapitalization.Words -> OhosCapitalizeMode.WORDS
                    KeyboardCapitalization.Sentences -> OhosCapitalizeMode.SENTENCES
                    else -> OhosCapitalizeMode.NONE
                }
            } else {
                OhosCapitalizeMode.NONE
            }
    }
}

/**
 * Input types that downgrade to [InputType.MULTILINE] when [ImeOptions.singleLine] is false.
 * Email and URL are excluded so [KeyboardType.Email] / [KeyboardType.Uri] keep IME keyboard hints.
 */
private fun InputType.canBeMultilineTextField(): Boolean =
    when (this) {
        InputType.TEXT -> true
        else -> false
    }

private fun InputType.supportsCapitalizeMode(): Boolean =
    when (this) {
        InputType.TEXT, InputType.MULTILINE, InputType.EMAIL_ADDRESS, InputType.URL -> true
        else -> false
    }

internal fun OhosTextConfig.asJSValue(): napi_value? {
    val inputMethod = getInputMethodModule()
    val inputAttribute = createInputAttribute(inputMethod).also { obj ->
        JsEnv.setProperty(
            obj,
            "textInputType".nApiValue(),
            JsEnv.createInt32(inputType.value)
        )
        JsEnv.setProperty(
            obj,
            "enterKeyType".nApiValue(),
            JsEnv.createInt32(enterKeyType.value)
        )
    }

    val textConfig = createTextConfig(inputMethod, inputAttribute)

    // make sure field exists even if constructor already set it
    JsEnv.setProperty(textConfig, "inputAttribute".nApiValue(), inputAttribute)
    // TextConfig.capitalizeMode — system IME (API 20+); was never set before, so
    // KeyboardOptions.capitalization had no effect on OHOS.
    JsEnv.setProperty(
        textConfig,
        "capitalizeMode".nApiValue(),
        JsEnv.createInt32(capitalizeMode.value)
    )

    debugDumpOnce(inputMethod, inputAttribute, textConfig)
    return textConfig
}

private fun getInputMethodModule(): napi_value? {
    val global = JsEnv.getGlobal()
    val requireNapiFunc = JsEnv.getProperty(global, "requireNapi".nApiValue()) ?: return null
    return JsEnv.callFunction(global, requireNapiFunc, "inputMethod".nApiValue())
}

/**
 * On newer systems, the inputMethod NAPI validates parameters with `instanceof`:
 * - `inputAttribute` must be an `InputAttribute` instance
 * - `textConfig` must be a `TextConfig` instance
 *
 * We prefer constructing typed instances via `new`; otherwise we fall back to plain objects for
 * older systems.
 */
private fun createInputAttribute(inputMethodModule: napi_value?): napi_value? {
    val fallback = JsEnv.createObject()
    val ctorName = "InputAttribute"
    val ctor = JsEnv.getProperty(inputMethodModule, ctorName.nApiValue())
    if (ctor != null && JsEnv.getType(ctor) == napi_valuetype.napi_function) {
        JsEnv.newInstance(ctor)?.let { return it }
    }
    // factory: createInputAttribute()
    val factory = JsEnv.getProperty(inputMethodModule, "create$ctorName".nApiValue())
    if (factory != null && JsEnv.getType(factory) == napi_valuetype.napi_function) {
        JsEnv.callFunction(inputMethodModule, factory)?.let { return it }
    }
    return fallback
}

private fun createTextConfig(inputMethodModule: napi_value?, inputAttribute: napi_value?): napi_value? {
    val fallback = JsEnv.createObject()
    val ctorName = "TextConfig"
    val ctor = JsEnv.getProperty(inputMethodModule, ctorName.nApiValue())
    if (ctor != null && JsEnv.getType(ctor) == napi_valuetype.napi_function) {
        // Try constructor with inputAttribute first (some SDKs define TextConfig(inputAttribute))
        JsEnv.newInstance(ctor, inputAttribute)?.let { return it }
        JsEnv.newInstance(ctor)?.let { return it }
    }
    // factory: createTextConfig(inputAttribute?)
    val factory = JsEnv.getProperty(inputMethodModule, "create$ctorName".nApiValue())
    if (factory != null && JsEnv.getType(factory) == napi_valuetype.napi_function) {
        JsEnv.callFunction(inputMethodModule, factory, inputAttribute)?.let { return it }
        JsEnv.callFunction(inputMethodModule, factory)?.let { return it }
    }
    return fallback
}

// ---- Debug helpers (only prints once; keep mytag for easy grep) ----
private const val DEBUG_IME_TYPE = true
private var dumped = false

private fun debugDumpOnce(inputMethod: napi_value?, inputAttribute: napi_value?, textConfig: napi_value?) {
    if (!DEBUG_IME_TYPE || dumped) return
    dumped = true

    fun typeOf(v: napi_value?): String = JsEnv.getType(v)?.toString() ?: "null"
    fun ctorNameOf(obj: napi_value?): String? {
        val ctor = JsEnv.getProperty(obj, "constructor".nApiValue()) ?: return null
        val name = JsEnv.getProperty(ctor, "name".nApiValue()) ?: return null
        return JsEnv.getValueStringUtf8(name)
    }

    val keys = JsEnv.getAllPropertyNames(inputMethod)
    val keyCount = JsEnv.getArrayLength(keys)
    val sampleKeys = buildString {
        val n = minOf(50, keyCount)
        for (i in 0 until n) {
            val k = JsEnv.getElement(keys, i)
            val s = JsEnv.getValueStringUtf8(k) ?: continue
            if (isNotEmpty()) append(",")
            append(s)
        }
    }
}
