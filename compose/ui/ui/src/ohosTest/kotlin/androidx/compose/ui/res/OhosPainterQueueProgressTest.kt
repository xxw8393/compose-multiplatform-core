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

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

class OhosPainterQueueProgressTest {
    @Test
    fun seventeenSlowFramesEventuallyPresentAndKeepAdvancing() = runBlocking {
        slowAnimation(frameCount = 17)
    }

    @Test
    fun threeSlowFramesWarmWithoutQueuePressure() = runBlocking { slowAnimation(frameCount = 3) }

    @Test
    fun queueSignalTargetsLatestRequestAndRejectsOldEpochManagerAndConfig() = runBlocking {
        val trigger = request("trigger")
        val pressure = capacitySignal(trigger, epoch = 7L)
        val current = request("current")
        assertEquals(trigger.decodeKey, pressure.key)
        assertEquals(7L, pressure.epoch)
        assertTrue(
            pressure.isRelevantTo(current, 7L)
        ) // Neither the victim nor trigger must equal current.
        assertFalse(pressure.isRelevantTo(current, 8L))
        assertFalse(
            pressure.isRelevantTo(
                current.copy(
                    decodeKey = current.decodeKey.copy(resourceManagerGeneration = 2L),
                    sourceIdentity = current.sourceIdentity.copy(resourceManagerGeneration = 2L),
                ),
                7L,
            )
        )
        assertFalse(
            pressure.isRelevantTo(
                current.copy(
                    decodeKey =
                        current.decodeKey.copy(
                            options = current.decodeKey.options.copy(nativeDmaEnabled = false)
                        )
                ),
                7L,
            )
        )

        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val stale = painter.beginRequest(trigger)
        var synchronousRequest: OhosPainterRequest? = null
        if (pressure.isRelevantTo(current, 7L) && !painter.isReadyFor(current)) {
            synchronousRequest = current
        }
        val selected = assertNotNull(synchronousRequest)
        val token = painter.beginRequest(selected)
        assertTrue(painter.commitIfCurrent(token, ImageBitmap(1, 1)))
        assertEquals(current, painter.presentedFrame?.request)
        assertFalse(painter.commitIfCurrent(stale, ImageBitmap(2, 2)))
        synchronousRequest = null
        if (pressure.isRelevantTo(current, 7L) && !painter.isReadyFor(current)) {
            synchronousRequest = current
        }
        assertNull(synchronousRequest, "A ready current frame must not be decoded again")
    }

    @Test
    fun leavingDuringNonCancellableDecodePreventsLatePublicationAndPresentation() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
        val controller = OhosCallsiteLoadController<String, ImageBitmap>(scope)
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val policy = OhosPainterCachePolicy<String>()
        val nativeStarted = CompletableDeferred<Unit>()
        val nativeFinished = CompletableDeferred<Unit>()
        var nativeCompletions = 0
        var publications = 0
        val token = painter.beginRequest(request("a"))
        val result =
            controller.request("a", { policy.onQueueCapacityEviction(it, 1L) }) {
                withContext(NonCancellable) {
                    nativeStarted.complete(Unit)
                    nativeFinished.await()
                    nativeCompletions++
                }
                currentCoroutineContext().ensureActive()
                publications++
                policy.published("a", 1L, OhosImageCachePutResult.Stored)
                ImageBitmap(1, 1)
            }
        scope.launch {
            val loaded = result.await()
            if (loaded is OhosCallsiteLoadResult.Success)
                painter.commitIfCurrent(token, loaded.value)
        }
        try {
            nativeStarted.await()
            scope.cancel()
            assertFalse(result.isCompleted)
        } finally {
            scope.cancel()
            nativeFinished.complete(Unit)
            scope.coroutineContext[Job]!!.join()
        }
        assertEquals(1, nativeCompletions)
        assertEquals(0, publications)
        assertEquals(0, policy.receiptCountForTest())
        assertNull(policy.pressure.value)
        assertNull(painter.currentBitmap)
        assertEquals(0, controller.activeJobCountForTest())
        assertTrue(scope.coroutineContext[Job]!!.children.none())
    }

    private suspend fun capacitySignal(
        trigger: OhosPainterRequest,
        epoch: Long,
    ): OhosCachePressure<OhosPainterDecodeKey> {
        val scope = CoroutineScope(SupervisorJob() + currentCoroutineContext().minusKey(Job))
        val controller =
            OhosCallsiteLoadController<Pair<OhosPainterDecodeKey, Long>, Unit>(scope, maxJobs = 1)
        val policy = OhosPainterCachePolicy<OhosPainterDecodeKey>()
        val gate = CompletableDeferred<Unit>()
        try {
            // Victim belongs to an older identity. The event must use the new triggering request.
            controller.request(
                trigger.decodeKey.copy(cacheKey = "victim", resourceManagerGeneration = 0L) to 0L
            ) {
                gate.await()
            }
            controller.request(
                trigger.decodeKey to epoch,
                { (key, requestEpoch) -> policy.onQueueCapacityEviction(key, requestEpoch) },
            ) {
                gate.await()
            }
            assertEquals(0, policy.receiptCountForTest()) // Capacity is not a fake publication.
            assertFalse(policy.requiresSynchronousLoadOnMiss(trigger.decodeKey, epoch))
            return assertNotNull(policy.pressure.value)
        } finally {
            scope.cancel()
            scope.coroutineContext[Job]!!.join()
        }
    }

    private data class NativeWork(val dueMs: Int, val completion: CompletableDeferred<Unit>)

    // Virtual 100ms ticks and 1700ms non-cancellable native work; no wall-clock sleeps.
    // The decoder/cache are test doubles. Controller, policy and Painter/token are production code.
    private suspend fun slowAnimation(frameCount: Int) {
        val scope = CoroutineScope(SupervisorJob() + currentCoroutineContext().minusKey(Job))
        val controller =
            OhosCallsiteLoadController<Pair<OhosPainterDecodeKey, Long>, ImageBitmap>(scope)
        val policy = OhosPainterCachePolicy<OhosPainterDecodeKey>()
        val painter = OhosAutoTargetPainter(OhosImageDecodeTarget(), bitmap = null)
        val semaphore = Semaphore(6)
        val nativeWork = mutableListOf<NativeWork>()
        val cache = mutableMapOf<OhosPainterDecodeKey, ImageBitmap>()
        val presented = mutableListOf<String>()
        var publications = 0
        var synchronousCommits = 0
        var maxJobs = 0
        var nowMs = 0
        var waiter: Job? = null
        var current = request("frame-0")
        var synchronousRequest: OhosPainterRequest? = null

        fun publish(request: OhosPainterRequest, bitmap: ImageBitmap) {
            cache[request.decodeKey] = bitmap
            publications++
            policy.published(request.decodeKey, 1L, OhosImageCachePutResult.Stored)
        }

        fun commit(token: OhosPainterRequestToken, bitmap: ImageBitmap): Boolean {
            val committed = painter.commitIfCurrent(token, bitmap)
            if (committed) {
                presented += token.request.sourceIdentity.sourceKey
                policy.consumed(token.request.decodeKey, 1L)
            }
            return committed
        }

        fun loadSynchronously(request: OhosPainterRequest) {
            val token = painter.beginRequest(request)
            // The blocking decoder is a test double. No suspension between decode and commit.
            val bitmap = ImageBitmap(1, 1)
            publish(request, bitmap)
            if (commit(token, bitmap)) synchronousCommits++
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            policy.pressure.filterNotNull().collect { pressure ->
                if (pressure.isRelevantTo(current, 1L) && !painter.isReadyFor(current)) {
                    synchronousRequest = current
                }
            }
        }
        try {
            repeat(102) { tick ->
                nowMs = tick * 100
                waiter?.cancelAndJoin()
                current = request("frame-${tick % frameCount}")
                val requested = current
                val token = painter.beginRequest(requested)
                val cached = cache[requested.decodeKey]
                if (cached != null) {
                    commit(token, cached)
                } else if (
                    synchronousRequest == requested ||
                        policy.requiresSynchronousLoadOnMiss(requested.decodeKey, 1L)
                ) {
                    loadSynchronously(requested)
                } else {
                    val result =
                        controller.request(
                            requested.decodeKey to 1L,
                            onCapacityEviction = { (key, epoch) ->
                                policy.onQueueCapacityEviction(key, epoch)
                            },
                        ) {
                            semaphore.withPermit {
                                val completion = CompletableDeferred<Unit>()
                                nativeWork += NativeWork(nowMs + 1700, completion)
                                withContext(NonCancellable) { completion.await() }
                            }
                            currentCoroutineContext().ensureActive()
                            ImageBitmap(1, 1).also { publish(requested, it) }
                        }
                    waiter =
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            val loaded = result.await()
                            if (loaded is OhosCallsiteLoadResult.Success)
                                commit(token, loaded.value)
                        }
                }
                repeat(8) { yield() }
                // Model the existing LaunchedEffect restart when synchronousRequest changes.
                if (synchronousRequest == current && !painter.isReadyFor(current)) {
                    waiter?.cancelAndJoin()
                    loadSynchronously(current)
                }
                val completed = nativeWork.filter { it.dueMs <= nowMs }
                nativeWork.removeAll(completed.toSet())
                completed.forEach { it.completion.complete(Unit) }
                repeat(8) { yield() }
                maxJobs = maxOf(maxJobs, controller.activeJobCountForTest())
                assertTrue(controller.activeJobCountForTest() <= 16)
            }
            assertNotNull(painter.currentBitmap, "Slow animation must eventually present a bitmap")
            assertTrue(presented.distinct().size > 1, "It must advance beyond its first frame")
            if (frameCount > 16) {
                assertEquals(16, maxJobs)
                assertTrue(
                    synchronousCommits > 0,
                    "Queue pressure must reach the synchronous fallback",
                )
            } else {
                assertEquals(0, synchronousCommits)
            }
        } finally {
            val publicationsBeforeExit = publications
            val commitsBeforeExit = presented.size
            scope.cancel()
            nativeWork.forEach { it.completion.complete(Unit) }
            scope.coroutineContext[Job]!!.join()
            assertEquals(publicationsBeforeExit, publications, "No late cache refill after exit")
            assertEquals(commitsBeforeExit, presented.size, "No late presentation after exit")
            assertEquals(0, controller.activeJobCountForTest())
            assertTrue(scope.coroutineContext[Job]!!.children.none())
        }
    }

    private fun request(source: String): OhosPainterRequest =
        OhosPainterRequest(
            sourceIdentity = OhosPainterSourceIdentity(source, resourceManagerGeneration = 1L),
            decodeKey =
                OhosPainterDecodeKey(
                    cacheKey = source,
                    source = OhosPackagedResourceSource.RawFile,
                    resourceManagerGeneration = 1L,
                    options =
                        OhosImageDecodeConfigSnapshot(
                            targetSizeDecodeEnabled = true,
                            nativeDmaEnabled = true,
                            skiaEncodedNoCopyEnabled = true,
                            decodeOnBackgroundThread = true,
                            dmaSkipFirstWhenTargetToSrcMaxAxisRatio = 0.2f,
                            decodeSizeBucketPx = 16,
                        ),
                ),
            intrinsicSize = Size(1f, 1f),
        )
}
