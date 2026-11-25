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
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Controllable-clock coverage for [OhosGcCooldownPolicy]: a request inside the interval must be
 * kept pending and run on flush after the cooldown (assert count + last execution time).
 */
class OhosGcCoordinatorCooldownPendingTest {

    private val minIntervalMs = OhosGcCoordinator.MIN_GC_INTERVAL_MS

    @Test
    fun twoRequests250MsApart_keepPending_flushAt500_runsTwice() {
        val policy = OhosGcCooldownPolicy(minIntervalMs)
        var collectCount = 0
        var lastCollectAtMs = -1L

        fun apply(nowMs: Long, decision: OhosGcCooldownDecision?) {
            when (decision) {
                OhosGcCooldownDecision.RunNow -> {
                    collectCount++
                    lastCollectAtMs = nowMs
                }
                is OhosGcCooldownDecision.Defer, null -> Unit
            }
        }

        apply(0L, policy.onRequest(0L, "first_page_exit"))
        assertEquals(1, collectCount)
        assertEquals(0L, lastCollectAtMs)

        val deferred = policy.onRequest(250L, "last_page_exit")
        assertIs<OhosGcCooldownDecision.Defer>(deferred)
        assertEquals(250L, deferred.delayMs)
        assertEquals(1, collectCount)
        assertEquals(0L, lastCollectAtMs)
        assertEquals("last_page_exit", policy.pendingReason)

        apply(500L, policy.onFlush(500L))
        assertEquals(2, collectCount)
        assertEquals(500L, lastCollectAtMs)
        assertNull(policy.pendingReason)
    }

    @Test
    fun cooldownFlush_rechecksInterval_ifInvokedTooEarly() {
        val policy = OhosGcCooldownPolicy(minIntervalMs)
        var collectCount = 0
        var lastCollectAtMs = -1L

        fun apply(nowMs: Long, decision: OhosGcCooldownDecision?) {
            when (decision) {
                OhosGcCooldownDecision.RunNow -> {
                    collectCount++
                    lastCollectAtMs = nowMs
                }
                is OhosGcCooldownDecision.Defer, null -> Unit
            }
        }

        apply(0L, policy.onRequest(0L, "a"))
        assertEquals(1, collectCount)

        val deferred = policy.onRequest(100L, "b")
        assertIs<OhosGcCooldownDecision.Defer>(deferred)
        assertEquals(400L, deferred.delayMs)

        val early = policy.onFlush(100L)
        assertNotNull(early)
        assertIs<OhosGcCooldownDecision.Defer>(early)
        assertEquals(400L, early.delayMs)
        assertEquals(1, collectCount)
        assertEquals(0L, lastCollectAtMs)

        apply(500L, policy.onFlush(500L))
        assertEquals(2, collectCount)
        assertEquals(500L, lastCollectAtMs)
    }

    @Test
    fun cooldownTimerDuringSuppress_lastStopSuppressDrainsPending() {
        // Actual orchestrator + controllable clock + collect counter: two exit requests must
        // yield two collects even when the cooldown timer fires under gesture suppress.
        val orch = OhosGcSuppressCooldownOrchestrator(minIntervalMs)
        var collectCount = 0
        var lastCollectAtMs = -1L

        fun apply(nowMs: Long, decision: OhosGcCooldownDecision?) {
            when (decision) {
                OhosGcCooldownDecision.RunNow -> {
                    collectCount++
                    lastCollectAtMs = nowMs
                }
                is OhosGcCooldownDecision.Defer, null -> Unit
            }
        }

        apply(0L, orch.requestCollect(0L, "first_page_exit"))
        assertEquals(1, collectCount)
        assertEquals(0L, lastCollectAtMs)

        val deferred = orch.requestCollect(250L, "second_page_exit")
        assertIs<OhosGcCooldownDecision.Defer>(deferred)
        assertEquals("second_page_exit", orch.cooldownPendingReason)

        // Active page gesture: suppress before the 500ms timer fires.
        orch.startSuppress()
        assertNull(
            orch.onCooldownTimer(500L),
            "timer under suppress must not collect; pending stays for stopSuppress",
        )
        assertEquals(1, collectCount)
        assertEquals("second_page_exit", orch.cooldownPendingReason)

        // Pre-fix stopSuppress only drained suppressPendingReason (null here) → leak.
        // Fixed: last layer also flushes the cooldown queue.
        for (decision in orch.stopSuppress(500L)) {
            apply(500L, decision)
        }
        assertEquals(2, collectCount, "cooldown pending must run when last suppress layer releases")
        assertEquals(500L, lastCollectAtMs)
        assertNull(orch.cooldownPendingReason)
    }
}
