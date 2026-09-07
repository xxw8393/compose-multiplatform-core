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

package androidx.compose.ui.res

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class OhosCallsiteLoadControllerTest {
    @Test
    fun capacityEvictionNotifiesForQueuedAndRunningJobsUsingNewKey() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        val controller = OhosCallsiteLoadController<String, String>(scope, maxJobs = 1)
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        var queuedStarted = false
        var runningStarted = false
        try {
            val queued =
                controller.request("queued", events::add) {
                    queuedStarted = true
                    gate.await()
                    "queued"
                }
            val running =
                controller.request(
                    "running",
                    { key ->
                        assertTrue(queued.isCancelled)
                        assertEquals(1, controller.activeJobCountForTest())
                        events.add(key)
                    },
                ) {
                    runningStarted = true
                    gate.await()
                    "running"
                }
            assertFalse(queuedStarted)
            assertEquals(listOf("running"), events)
            yield()
            assertTrue(runningStarted)
            controller.request("newest", events::add) {
                gate.await()
                "newest"
            }
            assertTrue(running.isCancelled)
            assertEquals(listOf("running", "newest"), events)
            assertEquals(1, controller.activeJobCountForTest())
        } finally {
            scope.cancel()
            scope.coroutineContext[Job]!!.join()
        }
    }

    @Test
    fun normalCompletionReuseFailureCancelAllAndExitDoNotNotify() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        val controller = OhosCallsiteLoadController<String, String>(scope, maxJobs = 1)
        val events = mutableListOf<String>()
        try {
            controller.request("complete", events::add) { "complete" }.await()
            val failure = controller.request("failure", events::add) { error("expected") }.await()
            assertTrue(failure is OhosCallsiteLoadResult.Failure)
            val gate = CompletableDeferred<Unit>()
            val first =
                controller.request("same", events::add) {
                    gate.await()
                    "same"
                }
            val reused = controller.request("same", events::add) { error("must not run") }
            assertSame(first, reused)
            controller.cancelAll()
            assertTrue(first.isCancelled)
            val exiting =
                controller.request("exit", events::add) {
                    gate.await()
                    "exit"
                }
            scope.cancel()
            scope.coroutineContext[Job]!!.join()
            assertTrue(exiting.isCancelled)
            assertEquals(emptyList(), events)
            assertEquals(0, controller.activeJobCountForTest())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelledWaiterDoesNotCancelProducer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = OhosCallsiteLoadController<String, String>(scope)
        val producerStarted = CompletableDeferred<Unit>()
        val releaseProducer = CompletableDeferred<Unit>()
        val produced =
            controller.request("a") {
                producerStarted.complete(Unit)
                releaseProducer.await()
                "decoded-a"
            }
        producerStarted.await()
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { produced.await() }

        waiter.cancelAndJoin()
        assertTrue(produced.isActive)
        releaseProducer.complete(Unit)
        val result = produced.await()

        assertEquals("decoded-a", (result as OhosCallsiteLoadResult.Success).value)
        assertEquals(0, controller.activeJobCountForTest())
        scope.cancel()
    }

    @Test
    fun sameKeyReusesActiveProducer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = OhosCallsiteLoadController<String, String>(scope)
        val gate = CompletableDeferred<Unit>()
        val first =
            controller.request("a") {
                gate.await()
                "decoded-a"
            }
        val second = controller.request("a") { "must-not-run" }

        assertSame(first, second)
        gate.complete(Unit)
        first.await()
        scope.cancel()
    }

    @Test
    fun immediateSuccessAndFailureDoNotLeaveCompletedJobs() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = OhosCallsiteLoadController<String, String>(scope)

        assertTrue(controller.request("ok") { "value" }.await() is OhosCallsiteLoadResult.Success)
        assertEquals(0, controller.activeJobCountForTest())
        assertTrue(
            controller.request("failure") { error("expected") }.await()
                is OhosCallsiteLoadResult.Failure
        )
        assertEquals(0, controller.activeJobCountForTest())
        scope.cancel()
    }

    @Test
    fun queueIsBoundedAndEvictsOldestProducer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = OhosCallsiteLoadController<String, String>(scope, maxJobs = 2)
        val gate = CompletableDeferred<Unit>()
        val first =
            controller.request("a") {
                gate.await()
                "a"
            }
        controller.request("b") {
            gate.await()
            "b"
        }
        val newest =
            controller.request("c") {
                gate.await()
                "c"
            }

        assertEquals(2, controller.activeJobCountForTest())
        assertFalse(first.isActive)
        assertTrue(newest.isActive)
        gate.complete(Unit)
        newest.await()
        scope.cancel()
    }

    @Test
    fun leavingCallsiteCancelsProducer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = OhosCallsiteLoadController<String, String>(scope)
        val gate = CompletableDeferred<Unit>()
        val produced =
            controller.request("a") {
                gate.await()
                "a"
            }

        scope.cancel()

        assertTrue(produced.isCancelled)
    }
}
