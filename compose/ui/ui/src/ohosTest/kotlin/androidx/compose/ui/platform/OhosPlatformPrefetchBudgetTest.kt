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

class OhosPlatformPrefetchBudgetTest {
    @Test
    fun idleDeadline_usesLocalClockAndDecreasesToZero() {
        val update =
            resolveFusionIdleDeadline(
                nowNanos = 10_000_000L,
                timeLeftNanos = 8_000_000L,
                currentDeadlineNanos = 0L,
            )

        assertEquals(FusionIdleDeadlineStatus.Updated, update.status)
        assertEquals(18_000_000L, update.deadlineNanos)
        assertEquals(
            8_000_000L,
            availableIdleTime(deadlineNanos = update.deadlineNanos, nowNanos = 10_000_000L),
        )
        assertEquals(
            3_000_000L,
            availableIdleTime(deadlineNanos = update.deadlineNanos, nowNanos = 15_000_000L),
        )
        assertEquals(
            0L,
            availableIdleTime(deadlineNanos = update.deadlineNanos, nowNanos = 19_000_000L),
        )
    }

    @Test
    fun idleDeadline_multipleHostsKeepEarliestActiveDeadline() {
        val update =
            resolveFusionIdleDeadline(
                nowNanos = 11_000_000L,
                timeLeftNanos = 12_000_000L,
                currentDeadlineNanos = 18_000_000L,
            )

        assertEquals(FusionIdleDeadlineStatus.Updated, update.status)
        assertEquals(18_000_000L, update.deadlineNanos)
    }

    @Test
    fun idleDeadline_expiredDeadlineIsReplacedByNextFrame() {
        val update =
            resolveFusionIdleDeadline(
                nowNanos = 20_000_000L,
                timeLeftNanos = 7_000_000L,
                currentDeadlineNanos = 18_000_000L,
            )

        assertEquals(FusionIdleDeadlineStatus.Updated, update.status)
        assertEquals(27_000_000L, update.deadlineNanos)
    }

    @Test
    fun idleDeadline_rejectsNonPositiveAndOverflowBudgets() {
        assertEquals(
            FusionIdleDeadlineStatus.InvalidBudget,
            resolveFusionIdleDeadline(10L, 0L, 0L).status,
        )
        assertEquals(
            FusionIdleDeadlineStatus.InvalidBudget,
            resolveFusionIdleDeadline(10L, -1L, 0L).status,
        )
        assertEquals(
            FusionIdleDeadlineStatus.Overflow,
            resolveFusionIdleDeadline(Long.MAX_VALUE - 2L, 3L, 0L).status,
        )
    }

    @Test
    fun idleSourceWithoutOnIdleHasNoBudget() {
        assertEquals(0L, availableIdleTime(deadlineNanos = 0L, nowNanos = 10_000_000L))
    }

    @Test
    fun trustedVsyncDeadline_alwaysReturnsFiniteRemainingBudget() {
        assertEquals(
            3_000_000L,
            calculatePrefetchAvailableTimeNanos(
                budgetSource = OhosPrefetchBudgetSource.TrustedVsyncDeadline,
                localDeadlineNanos = Long.MAX_VALUE,
                trustedDeadlineNanos = 13_000_000L,
                nowNanos = 10_000_000L,
            ),
        )
        assertEquals(
            0L,
            calculatePrefetchAvailableTimeNanos(
                budgetSource = OhosPrefetchBudgetSource.TrustedVsyncDeadline,
                localDeadlineNanos = Long.MAX_VALUE,
                trustedDeadlineNanos = 9_000_000L,
                nowNanos = 10_000_000L,
            ),
        )
    }

    @Test
    fun vsyncInterval_droppedFrameDoesNotReplace120HzInterval() {
        val tracker = OhosVsyncIntervalTracker()
        tracker.onVsync(100_000_000L)
        tracker.onVsync(108_333_333L)
        tracker.onVsync(116_666_666L)
        val afterDroppedFrame = tracker.onVsync(133_333_332L)

        assertEquals(8_333_333L, afterDroppedFrame)
    }

    @Test
    fun vsyncInterval_subMillisecondDuplicateIsIgnored() {
        val tracker = OhosVsyncIntervalTracker()
        tracker.onVsync(100_000_000L)
        tracker.onVsync(100_500_000L)
        val interval = tracker.onVsync(108_333_333L)

        assertEquals(8_333_333L, interval)
    }

    private fun availableIdleTime(deadlineNanos: Long, nowNanos: Long): Long =
        calculatePrefetchAvailableTimeNanos(
            budgetSource = OhosPrefetchBudgetSource.ArkUiIdleTimeLeft,
            localDeadlineNanos = deadlineNanos,
            trustedDeadlineNanos = Long.MAX_VALUE,
            nowNanos = nowNanos,
        )
}
