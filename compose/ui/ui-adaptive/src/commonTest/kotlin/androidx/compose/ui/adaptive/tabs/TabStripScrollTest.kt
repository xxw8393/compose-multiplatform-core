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
package androidx.compose.ui.adaptive.tabs

import androidx.compose.ui.adaptive.tabs.bar.tabStripScrollTarget
import kotlin.test.Test
import kotlin.test.assertEquals

class TabStripScrollTest {

    @Test
    fun centersTabInViewport() {
        assertEquals(25, tabStripScrollTarget(offset = 50, size = 50, viewportSize = 100, maxScroll = 200))
    }

    @Test
    fun clampsToZeroWhenTabIsNearStart() {
        assertEquals(0, tabStripScrollTarget(offset = 0, size = 40, viewportSize = 100, maxScroll = 200))
    }

    @Test
    fun clampsToMaxScrollWhenTabIsNearEnd() {
        assertEquals(150, tabStripScrollTarget(offset = 300, size = 50, viewportSize = 100, maxScroll = 150))
    }
}
