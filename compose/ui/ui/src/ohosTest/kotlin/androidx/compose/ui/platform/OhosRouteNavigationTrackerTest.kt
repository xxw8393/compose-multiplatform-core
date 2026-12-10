/*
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
 * AnimatedContent can briefly expose both outgoing and incoming [IsRouteNode] surfaces.
 * Size-shrink alone must not mean "back", or the real Back (detail→main) is misclassified as
 * forward and skips heavy route trim / GC.
 */
class OhosRouteNavigationTrackerTest {

    @Test
    fun animatedContent_forwardSettle_thenBack_reclaimsOnBackOnly() {
        val tracker = OhosRouteNavigationTracker()
        val main = setOf("entry:demo/main")
        val detail = setOf("entry:demo/detail:DMA")
        val both = setOf("entry:demo/main", "entry:demo/detail:DMA")

        tracker.seedIfEmpty(main)

        // Forward: main → (both) → detail. Leaving "main" while detail stays is settle, not back.
        assertFalse(
            tracker.shouldReclaimLeavingRouteMemory(main, both),
            "main→both adds a route; nothing left",
        )
        assertFalse(
            tracker.shouldReclaimLeavingRouteMemory(both, detail),
            "both→detail forward settle must not reclaim as back",
        )

        // Real Back: detail → main
        assertTrue(
            tracker.shouldReclaimLeavingRouteMemory(detail, main),
            "detail→main must reclaim leaving detail",
        )
    }

    @Test
    fun animatedContent_directSwap_forwardThenBack() {
        val tracker = OhosRouteNavigationTracker()
        val main = setOf("entry:demo/main")
        val detail = setOf("entry:demo/detail:DMA")

        tracker.seedIfEmpty(main)
        assertFalse(tracker.shouldReclaimLeavingRouteMemory(main, detail))
        assertTrue(tracker.shouldReclaimLeavingRouteMemory(detail, main))
    }

    @Test
    fun navHost_depthShrink_stillReclaims() {
        val tracker = OhosRouteNavigationTracker()
        val a = setOf("entry:a")
        val ab = setOf("entry:a", "entry:b")
        tracker.seedIfEmpty(a)
        // Push b without going through dual-only shrink-as-back: use 1→1 style if needed.
        // NavHost often goes a → {a,b} (no leave) then later {a,b} → a (leave b).
        assertFalse(tracker.shouldReclaimLeavingRouteMemory(a, ab))
        assertTrue(tracker.shouldReclaimLeavingRouteMemory(ab, a))
    }
}
