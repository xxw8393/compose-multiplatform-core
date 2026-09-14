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

package androidx.compose.ui.text.platform

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.text.PlatformStringDelegate
import androidx.compose.ui.text.intl.Locale

@Suppress("CAST_NEVER_SUCCEEDS")
internal class NativeStringDelegate : PlatformStringDelegate {

    override fun toUpperCase(string: String, locale: Locale): String {
        val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider()
        val result = if (provider != null) {
            val value = provider.toUpperCase(string, locale.toLanguageTag())
            value
        } else {
            val fallback = string.uppercase()
            kLog.d("NativeStringDelegate.toUpperCase: provider not found, fallback, result.length=${fallback.length}")
            fallback
        }
        return result
    }

    override fun toLowerCase(string: String, locale: Locale): String {
        val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider()
        val result = if (provider != null) {
            val value = provider.toLowerCase(string, locale.toLanguageTag())
            value
        } else {
            val fallback = string.lowercase()
            kLog.d("NativeStringDelegate.toLowerCase: provider not found, fallback, result.length=${fallback.length}")
            fallback
        }
        return result
    }

    override fun capitalize(string: String, locale: Locale): String {
        if (string.isEmpty()) return string
        val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider()
        val result = if (provider != null) {
            val value = provider.capitalize(string, locale.toLanguageTag())
            value
        } else {
            val fallback = string.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase() else ch.toString()
            }
            kLog.d("NativeStringDelegate.capitalize: provider not found, fallback, result.length=${fallback.length}")
            fallback
        }
        return result
    }

    override fun decapitalize(string: String, locale: Locale): String {
        if (string.isEmpty()) return string
        val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider()
        val result = if (provider != null) {
            val value = provider.decapitalize(string, locale.toLanguageTag())
            value
        } else {
            val fallback = string.replaceFirstChar { ch ->
                if (ch.isUpperCase()) ch.lowercase() else ch.toString()
            }
            kLog.d("NativeStringDelegate.decapitalize: provider not found, fallback, result.length=${fallback.length}")
            fallback
        }
        return result
    }
}

internal actual fun ActualStringDelegate(): PlatformStringDelegate = NativeStringDelegate()
