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
import androidx.compose.ui.graphics.kLog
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
 
@Deprecated("Use OhosPlatformLocale directly")
public typealias PlatformLocale = OhosPlatformLocale
 
 internal fun buildOhosPlatformLocale(languageTag: String): OhosPlatformLocale {
     return try {
         val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider()
         if (provider != null) {
             val parsed = provider.parseLanguageTag(languageTag)
             OhosPlatformLocale(parsed.languageTag, parsed.language, parsed.script, parsed.region, parsed.isRtl)
         } else {
             kLog.d("NativePlatformLocale.createOhosPlatformLocale: provider not found,fallback")
             OhosPlatformLocale(languageTag, "zh", "", "CN", false)
         }
     } catch (e: Exception) {
         kLog.d("NativePlatformLocale.createOhosPlatformLocale: error, ${e.message}, fallback")
         OhosPlatformLocale(languageTag, "zh", "", "CN", false)
     }
 }
 
 
 internal actual fun createPlatformLocaleDelegate(): PlatformLocaleDelegate =
     object : PlatformLocaleDelegate {
         override val current: LocaleList
             get() =
                 LocaleList(
                     OhosTextPlatformProviderRegistry.getTextPlatformProvider()
                         ?.getPreferredLanguages()
                         ?.map(::Locale)
                         ?: listOf(Locale("zh-CN"))
                 )
     }

@Immutable
public actual class Locale internal constructor(
    internal val platformLocale: OhosPlatformLocale,
) {
    public actual val language: String
        get() = platformLocale.language.ifEmpty { "zh" }

    public actual val script: String
        get() = platformLocale.script

    public actual val region: String
        get() = platformLocale.region.ifEmpty { "CN" }

    public actual fun toLanguageTag(): String =
        platformLocale.languageTag.ifEmpty { "zh-CN" }

    public actual override fun equals(other: Any?): Boolean =
        other is Locale && toLanguageTag() == other.toLanguageTag()

    public actual override fun hashCode(): Int = toLanguageTag().hashCode()

    public actual override fun toString(): String = toLanguageTag()

    public actual companion object {
        public actual val current: Locale
            get() = platformLocaleDelegate.current[0]
    }

    public actual constructor(languageTag: String) : this(buildOhosPlatformLocale(languageTag))
}

internal actual fun Locale.isRtl(): Boolean = platformLocale.isRtl
