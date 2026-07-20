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

package androidx.compose.ui.text.intl

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry

public data class OhosPlatformLocale(
    val languageTag: String,
    val language: String,
    val script: String,
    val region: String,
    val isRtl: Boolean,
) {
    fun getLanguageTag(): String = languageTag
    fun getLanguage(): String = language
    fun getScript(): String = script
    fun getRegion(): String = region
    fun isRtl(): Boolean = isRtl
}

@Deprecated(
    message = "Use OhosPlatformLocale directly instead",
    replaceWith = ReplaceWith("OhosPlatformLocale"),
)
public typealias PlatformLocale = OhosPlatformLocale

@Immutable
actual class Locale internal constructor(internal val platformLocale: OhosPlatformLocale) {
    actual companion object {
        actual val current: Locale
            get() = platformLocaleDelegate.current[0]
    }

    actual constructor(languageTag: String) : this(buildOhosPlatformLocale(languageTag))

    actual val language: String
        get() = platformLocale.language.ifEmpty { "zh" }

    actual val script: String
        get() = platformLocale.script

    actual val region: String
        get() = platformLocale.region.ifEmpty { "CN" }

    actual fun toLanguageTag(): String = platformLocale.languageTag.ifEmpty { "zh-CN" }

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
            get() = LocaleList(
                OhosTextPlatformProviderRegistry.getTextPlatformProvider()
                    ?.getPreferredLanguages()
                    ?.map { Locale(it) }
                    ?: listOf(Locale("zh-CN"))
            )
    }

internal actual fun Locale.isRtl(): Boolean = platformLocale.isRtl

internal fun buildOhosPlatformLocale(languageTag: String): OhosPlatformLocale {
    return try {
        val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider()
        if (provider != null) {
            provider.parseLanguageTag(languageTag)
        } else {
            OhosPlatformLocale(languageTag, "zh", "", "CN", false)
        }
    } catch (_: Exception) {
        OhosPlatformLocale(languageTag, "zh", "", "CN", false)
    }
}
