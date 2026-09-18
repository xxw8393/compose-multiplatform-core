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

import androidx.compose.ui.text.intl.LocaleList

/**
 * Cross-platform application locale override (aligned with Android AppCompat application locales).
 *
 * On HarmonyOS, [setApplicationLocales] maps to `i18n.System.setAppPreferredLanguage` and triggers
 * a configuration refresh so Compose resources and layout direction update without restarting.
 */
object ApplicationLocales {
    /** Returns the application-preferred locales, or [LocaleList.current] when unset. */
    fun getApplicationLocales(): LocaleList = getApplicationLocalesPlatform()

    /**
     * Sets application-preferred locales. Pass [LocaleList] with a single locale for typical apps.
     * Pass [LocaleList.Empty] to clear the override and follow the system locale again.
     */
    fun setApplicationLocales(locales: LocaleList) {
        setApplicationLocalesPlatform(locales)
    }
}

internal expect fun getApplicationLocalesPlatform(): LocaleList
internal expect fun setApplicationLocalesPlatform(locales: LocaleList)
