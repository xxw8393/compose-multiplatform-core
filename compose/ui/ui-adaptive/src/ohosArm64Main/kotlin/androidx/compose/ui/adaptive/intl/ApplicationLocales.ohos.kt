/*
 * Copyright 2026 Eazytec Co., Ltd.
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

package androidx.compose.ui.adaptive.intl

import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.platform.OhosAppLocaleHolder
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry

internal actual fun getApplicationLocalesPlatform(): LocaleList {
    val tag = OhosTextPlatformProviderRegistry.getTextPlatformProvider()?.getApplicationLanguageTag()
    return if (!tag.isNullOrEmpty()) {
        LocaleList(Locale(tag))
    } else {
        LocaleList.current
    }
}

internal actual fun setApplicationLocalesPlatform(locales: LocaleList) {
    val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider() ?: return
    val tag = if (locales.isEmpty()) {
        ""
    } else {
        locales[0].toLanguageTag()
    }
    provider.setApplicationLanguageTag(tag)
    if (locales.isNotEmpty()) {
        OhosAppLocaleHolder.localeState.value = locales[0]
    } else {
        OhosAppLocaleHolder.localeState.value = Locale.current
    }
}
