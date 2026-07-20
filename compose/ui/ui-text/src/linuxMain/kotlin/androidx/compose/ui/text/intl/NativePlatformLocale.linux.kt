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

package androidx.compose.ui.text.intl

import androidx.compose.runtime.Immutable

internal data class LinuxPlatformLocale(
    val languageTag: String,
    val language: String,
    val script: String,
    val region: String,
)

@Deprecated(
    message = "Use LinuxPlatformLocale directly instead",
    replaceWith = ReplaceWith("LinuxPlatformLocale"),
)
internal typealias PlatformLocale = LinuxPlatformLocale

@Immutable
actual class Locale internal constructor(internal val platformLocale: LinuxPlatformLocale) {
    actual companion object {
        actual val current: Locale
            get() = platformLocaleDelegate.current[0]
    }

    actual constructor(languageTag: String) : this(parseLinuxPlatformLocale(languageTag))

    actual val language: String
        get() = platformLocale.language

    actual val script: String
        get() = platformLocale.script

    actual val region: String
        get() = platformLocale.region

    actual fun toLanguageTag(): String = platformLocale.languageTag

    actual override operator fun equals(other: Any?): Boolean {
        if (other == null) return false
        if (other !is Locale) return false
        if (this === other) return true
        return toLanguageTag() == other.toLanguageTag()
    }

    actual override fun hashCode(): Int = toLanguageTag().hashCode()

    actual override fun toString(): String = toLanguageTag()
}

internal actual fun createPlatformLocaleDelegate(): PlatformLocaleDelegate =
    object : PlatformLocaleDelegate {
        override val current: LocaleList
            get() = LocaleList(listOf(Locale("en-US")))
    }

private val rtlLanguagesSet = setOf("ar", "fa", "he", "iw", "ji", "ur", "yi")

internal actual fun Locale.isRtl(): Boolean = language in rtlLanguagesSet

private fun parseLinuxPlatformLocale(languageTag: String): LinuxPlatformLocale {
    val normalized = languageTag.takeIf { it.isNotBlank() } ?: "en-US"
    val parts = normalized.replace('_', '-').split('-')
    val language = parts.getOrNull(0).orEmpty().ifBlank { "en" }
    val script = parts.firstOrNull { it.length == 4 }.orEmpty()
    val region = parts.firstOrNull { it.length == 2 && it != language }.orEmpty()
        .ifBlank { "US" }
    return LinuxPlatformLocale(normalized, language, script, region)
}
