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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class OhosPainterCachePolicyTest {
    @Test
    fun rejectedPublicationSurvivesCancelledFrameWaiter() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        try {
            val controller = OhosCallsiteLoadController<String, String>(scope)
            val policy = OhosPainterCachePolicy<String>()
            val gate = CompletableDeferred<Unit>()
            val pressureObserved = CompletableDeferred<OhosCachePressure<String>>()
            val observer =
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    pressureObserved.complete(policy.pressure.filterNotNull().first())
                }
            val producer =
                controller.request("a") {
                    gate.await()
                    policy.published("a", 1L, OhosImageCachePutResult.RejectedTooLarge)
                    "a"
                }
            val waiter = launch(start = CoroutineStart.UNDISPATCHED) { producer.await() }
            waiter.cancelAndJoin()
            gate.complete(Unit)
            producer.join()
            observer.join()

            assertEquals("a", pressureObserved.await().key)
            assertTrue(policy.requiresSynchronousLoadOnMiss("a", 1L))
            assertEquals(0, controller.activeJobCountForTest())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cacheSmallerThanAnimationFallsBackInsteadOfRepeatingColdDecodes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        try {
            val controller = OhosCallsiteLoadController<String, String>(scope)
            val policy = OhosPainterCachePolicy<String>()
            var cached: String? = null // Global cache can retain only one of A/B/C.
            var asyncDecodes = 0
            var synchronousCommits = 0
            repeat(9) { index ->
                val key = listOf("a", "b", "c")[index % 3]
                if (cached == key) {
                    policy.consumed(key, 1L)
                } else if (policy.requiresSynchronousLoadOnMiss(key, 1L)) {
                    cached = key
                    synchronousCommits++
                    policy.published(key, 1L, OhosImageCachePutResult.Stored)
                    policy.consumed(key, 1L)
                } else {
                    val gate = CompletableDeferred<Unit>()
                    val producer =
                        controller.request(key) {
                            asyncDecodes++
                            gate.await()
                            cached = key
                            policy.published(key, 1L, OhosImageCachePutResult.Stored)
                            key
                        }
                    val waiter = launch(start = CoroutineStart.UNDISPATCHED) { producer.await() }
                    yield()
                    waiter.cancelAndJoin() // 100ms frame expires before the native result.
                    gate.complete(Unit)
                    producer.join()
                }
            }
            assertEquals(3, asyncDecodes)
            assertEquals(6, synchronousCommits)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun consumedResizeHistoryDoesNotDisableNewSizes() {
        val policy = OhosPainterCachePolicy<String>()
        repeat(64) { size ->
            val key = "same-source:$size"
            assertFalse(policy.requiresSynchronousLoadOnMiss(key, 1L))
            policy.published(key, 1L, OhosImageCachePutResult.Stored)
            policy.consumed(key, 1L)
            assertNull(policy.pressure.value)
        }
        assertEquals(16, policy.receiptCountForTest())
        assertFalse(policy.requiresSynchronousLoadOnMiss("same-source:64", 1L))
    }

    @Test
    fun oversizedUnconsumedAnimationWindowHasProgressSignal() {
        val policy = OhosPainterCachePolicy<String>()
        repeat(17) { frame -> policy.published("frame:$frame", 1L, OhosImageCachePutResult.Stored) }
        assertEquals(16, policy.receiptCountForTest())
        assertNotNull(policy.pressure.value)
    }

    @Test
    fun trimIsNotCachePressureAndOldReceiptsDoNotForceFallback() {
        val policy = OhosPainterCachePolicy<String>()
        policy.published("a", 1L, OhosImageCachePutResult.Stored)
        policy.published("b", 1L, OhosImageCachePutResult.RejectedStaleEpoch)
        policy.published("c", 1L, OhosImageCachePutResult.Disabled)
        assertFalse(policy.requiresSynchronousLoadOnMiss("a", 2L))
        assertFalse(policy.requiresSynchronousLoadOnMiss("b", 1L))
        assertNull(policy.pressure.value)
    }

    @Test
    fun oldEpochWindowDoesNotCreatePressureAfterTrim() {
        val policy = OhosPainterCachePolicy<String>()
        repeat(16) { policy.published("old:$it", 1L, OhosImageCachePutResult.Stored) }
        policy.published("new", 2L, OhosImageCachePutResult.Stored)
        assertNull(policy.pressure.value)
    }
}
