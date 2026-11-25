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

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Visible Skia pages already rebuild FontFamilyResolver via composition-local keys; softClear must
 * not schedule a second Normal TextSkiaReload entry for the same config change.
 */
class OhosConfigTextLayoutReloadEntryTest {

    @Test
    fun skiaOwnsResolver_doesNotScheduleDeferredReload() {
        assertFalse(
            shouldScheduleTextSkiaReloadAfterConfigurationSoftClear(
                skiaOwnsFontFamilyResolver = true,
            ),
        )
    }

    @Test
    fun nonSkia_schedulesDeferredReload() {
        assertTrue(
            shouldScheduleTextSkiaReloadAfterConfigurationSoftClear(
                skiaOwnsFontFamilyResolver = false,
            ),
        )
    }
}
