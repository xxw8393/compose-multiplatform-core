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
 * Process-level glyph prewarm must not re-run for every MultiInstance FontFamily.Resolver
 * rebuild when FontMgr is already shared (skiko -99) and FreeType is warm.
 */
class OhosFontGlyphPrewarmPolicyTest {

    private val keyA = GlyphPrewarmKey(fontWeightScale = 1.0f, localeTag = "zh-CN")
    private val keyB = GlyphPrewarmKey(fontWeightScale = 1.25f, localeTag = "zh-CN")
    private val keyC = GlyphPrewarmKey(fontWeightScale = 1.0f, localeTag = "en-US")

    @Test
    fun firstRequest_schedules() {
        assertTrue(shouldScheduleGlyphPrewarm(completed = null, inFlight = null, request = keyA))
    }

    @Test
    fun sameKeyAfterComplete_skips() {
        assertFalse(
            shouldScheduleGlyphPrewarm(completed = keyA, inFlight = null, request = keyA),
        )
    }

    @Test
    fun sameKeyWhileInFlight_skips() {
        assertFalse(
            shouldScheduleGlyphPrewarm(completed = null, inFlight = keyA, request = keyA),
        )
    }

    @Test
    fun scaleChange_reschedules() {
        assertTrue(
            shouldScheduleGlyphPrewarm(completed = keyA, inFlight = null, request = keyB),
        )
    }

    @Test
    fun localeChange_reschedules() {
        assertTrue(
            shouldScheduleGlyphPrewarm(completed = keyA, inFlight = null, request = keyC),
        )
    }
}
