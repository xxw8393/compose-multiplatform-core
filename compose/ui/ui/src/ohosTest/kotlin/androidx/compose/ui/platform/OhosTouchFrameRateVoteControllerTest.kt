/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

class OhosTouchFrameRateVoteControllerTest {
    private class Clock {
        data class Task(val at: Long, val callback: () -> Unit, var cancelled: Boolean = false)

        var now = 0L
        val tasks = mutableListOf<Task>()
        val votes = mutableListOf<Pair<Long, Boolean>>()
        val controller =
            OhosTouchFrameRateVoteController(
                nowMillis = { now },
                schedule = { delay, callback ->
                    val task = Task(now + delay, callback)
                    tasks.add(task)
                    val cancel: () -> Unit = { task.cancelled = true }
                    cancel
                },
                onVoteChanged = { votes.add(now to it) },
            )

        fun advanceTo(target: Long) {
            while (true) {
                val task =
                    tasks.filter { !it.cancelled && it.at <= target }.minByOrNull { it.at } ?: break
                tasks.remove(task)
                now = task.at
                task.callback()
            }
            now = target
        }
    }

    @Test
    fun touchWithoutDemandDoesNotVoteOrSchedule() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.advanceTo(1000)
        c.controller.onTouchActive(false)
        c.advanceTo(2000)
        assertEquals(emptyList(), c.votes)
        assertEquals(0, c.tasks.size)
    }

    @Test
    fun demandOutsideTouchWindowDoesNotVote() {
        val c = Clock()
        c.controller.onRenderRequest()
        c.controller.onTouchActive(true)
        c.controller.onTouchActive(false)
        c.advanceTo(100)
        c.controller.onRenderRequest()
        assertEquals(emptyList(), c.votes)
    }

    @Test
    fun completedRenderWhileHeldWithdrawsImmediately() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.advanceTo(16)
        assertEquals(listOf(0L to true), c.votes)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(0L to true, 16L to false), c.votes)
        assertEquals(0, c.tasks.size)
    }

    @Test
    fun requestsWhileHeldDoNotRepeatVotesOrScheduleTimers() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.advanceTo(90)
        c.controller.onRenderRequest()
        c.controller.onRenderRequest()
        assertEquals(0, c.tasks.size)
        c.advanceTo(250)
        assertEquals(listOf(0L to true), c.votes)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(0L to true, 250L to false), c.votes)
    }

    @Test
    fun continuousRenderDemandKeepsVoteUntilFinalFrameCompletes() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        for (time in listOf(16L, 32L, 48L, 128L, 256L)) {
            c.advanceTo(time)
            c.controller.onRenderRequest()
            c.controller.onRenderCompleted(hasPendingRenderRequest = true)
            assertEquals(listOf(0L to true), c.votes)
            assertEquals(0, c.tasks.size)
        }
        c.advanceTo(272)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(0L to true, 272L to false), c.votes)
    }

    @Test
    fun firstDemandAtUpPlus90ExpiresAtUpPlus100() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onTouchActive(false)
        c.advanceTo(90)
        c.controller.onRenderRequest()
        assertEquals(100L, c.tasks.single().at)
        c.advanceTo(99)
        assertEquals(listOf(90L to true), c.votes)
        c.advanceTo(100)
        assertEquals(listOf(90L to true, 100L to false), c.votes)
        c.advanceTo(150)
        c.controller.onRenderRequest()
        assertEquals(listOf(90L to true, 100L to false), c.votes)
        assertEquals(0, c.tasks.size)
    }

    @Test
    fun continuousRequestsAfterUpCannotExtendBeyondUpPlus100() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.advanceTo(20)
        c.controller.onTouchActive(false)
        for (time in listOf(30L, 60L, 90L, 110L, 119L)) {
            c.advanceTo(time)
            c.controller.onRenderRequest()
            assertEquals(1, c.tasks.count { !it.cancelled })
            assertEquals(listOf(0L to true), c.votes)
        }
        c.advanceTo(120)
        c.controller.onRenderRequest()
        c.advanceTo(150)
        c.controller.onRenderRequest()
        assertEquals(listOf(0L to true, 120L to false), c.votes)
        assertEquals(0, c.tasks.size)
    }

    @Test
    fun demandOnNewTouchCanExtendBeyondPreviousUpDeadline() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onTouchActive(false)
        c.advanceTo(80)
        c.controller.onRenderRequest()
        c.advanceTo(90)
        val stale = c.tasks.single().callback
        c.controller.onTouchActive(true, hasPendingRenderRequest = true)
        stale()
        c.advanceTo(190)
        assertEquals(listOf(80L to true), c.votes)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(80L to true, 190L to false), c.votes)
    }

    @Test
    fun newTouchWithoutPendingDemandClearsPreviousVote() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onTouchActive(false)
        c.advanceTo(90)
        c.controller.onRenderRequest()
        c.advanceTo(95)
        c.controller.onTouchActive(true)
        c.advanceTo(100)
        assertEquals(listOf(90L to true, 95L to false), c.votes)
    }

    @Test
    fun upLimitsOutstandingRenderDemandToTheWindowEnd() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.advanceTo(70)
        c.controller.onTouchActive(false)
        c.advanceTo(169)
        assertEquals(listOf(0L to true), c.votes)
        c.advanceTo(170)
        assertEquals(listOf(0L to true, 170L to false), c.votes)
    }

    @Test
    fun completedRenderAfterUpWithdrawsBeforeTheWindowEnd() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onTouchActive(false)
        c.advanceTo(30)
        c.controller.onRenderRequest()
        c.advanceTo(40)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(30L to true, 40L to false), c.votes)
        assertEquals(0, c.tasks.count { !it.cancelled })
        c.advanceTo(60)
        c.controller.onRenderRequest()
        c.advanceTo(100)
        assertEquals(listOf(30L to true, 40L to false, 60L to true, 100L to false), c.votes)
    }

    @Test
    fun pendingFirstFrameIsCountedOnceAtDown() {
        val c = Clock()
        c.controller.onTouchActive(true, hasPendingRenderRequest = true)
        c.advanceTo(80)
        c.controller.onTouchActive(true, hasPendingRenderRequest = true)
        c.advanceTo(100)
        assertEquals(listOf(0L to true), c.votes)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(0L to true, 100L to false), c.votes)
    }

    @Test
    fun secondFingerReleaseDoesNotCloseWindowWhileAnotherIsPressed() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.advanceTo(10)
        c.controller.onTouchActive(true) // Mediator still reports a pressed pointer.
        c.advanceTo(200)
        c.controller.onRenderRequest()
        c.advanceTo(300)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(200L to true, 300L to false), c.votes)
    }

    @Test
    fun newDemandWhileHeldCanRestartAWithdrawnVote() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.advanceTo(16)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        c.advanceTo(30)
        c.controller.onRenderRequest()
        c.advanceTo(46)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(listOf(0L to true, 16L to false, 30L to true, 46L to false), c.votes)
    }

    @Test
    fun hideClearsAndLateCallbackCannotWithdrawNewVote() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.controller.onTouchActive(false)
        val stale = c.tasks.single().callback
        c.advanceTo(20)
        c.controller.setHostActive(false)
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.controller.setHostActive(true)
        c.controller.onRenderRequest() // Old gesture must not survive hide.
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        stale()
        assertEquals(listOf(0L to true, 20L to false, 20L to true), c.votes)
        c.advanceTo(120)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(120L to false, c.votes.last())
    }

    @Test
    fun disposalCancelsTimerAndRejectsFurtherRequests() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.controller.onTouchActive(false)
        val stale = c.tasks.single().callback
        c.controller.dispose()
        c.controller.setHostActive(true)
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        stale()
        c.advanceTo(200)
        assertEquals(listOf(0L to true, 0L to false), c.votes)
    }

    @Test
    fun bridgeReplacementReplaysOnlyEligibleDemand() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.advanceTo(150)
        c.controller.reapply()
        c.controller.onTouchActive(false)
        c.now = 260 // Simulate a delayed timer on a busy UI thread.
        c.controller.reapply()
        assertEquals(listOf(0L to true, 150L to true, 260L to false), c.votes)
    }

    @Test
    fun instancesHaveIndependentRenderDemand() {
        val a = Clock()
        val b = Clock()
        a.controller.onTouchActive(true)
        b.controller.onTouchActive(true)
        a.controller.onRenderRequest()
        b.advanceTo(50)
        b.controller.onRenderRequest()
        a.advanceTo(100)
        b.advanceTo(100)
        a.controller.onRenderCompleted(hasPendingRenderRequest = false)
        assertEquals(false, a.votes.last().second)
        assertEquals(true, b.votes.last().second)
    }

    @Test
    fun completionWithoutTouchVoteDoesNotNotify() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderCompleted(hasPendingRenderRequest = false)
        c.controller.onRenderCompleted(hasPendingRenderRequest = true)
        assertEquals(emptyList(), c.votes)
        assertEquals(0, c.tasks.size)
    }

    @Test
    fun lateCompletionClearsAnExpiredWindowWithPendingWork() {
        val c = Clock()
        c.controller.onTouchActive(true)
        c.controller.onRenderRequest()
        c.controller.onTouchActive(false)
        c.now = 110
        c.controller.onRenderCompleted(hasPendingRenderRequest = true)
        assertEquals(listOf(0L to true, 110L to false), c.votes)
    }
}
