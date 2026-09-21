/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.material3.internal

import androidx.compose.material3.CalendarLocale

actual fun calendarLocale(language: String, country: String): CalendarLocale =
    CalendarLocale(language = language, region = country)

// Keep parity with desktop/web tests: skip ICU skeleton assertions on targets where
// formatter capabilities are not guaranteed in test environment.
actual val supportsDateSkeleton: Boolean
    get() = false

private var testTimeZoneId: String = "UTC"

actual fun setTimeZone(id: String) {
    testTimeZoneId = id
}

actual fun getTimeZone(): String = testTimeZoneId
