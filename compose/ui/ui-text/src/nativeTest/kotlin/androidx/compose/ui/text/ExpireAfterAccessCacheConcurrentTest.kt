/*
 * Copyright 2023 The Android Open Source Project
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

package androidx.compose.ui.text

import kotlin.concurrent.Volatile
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skiko.currentNanoTime

@OptIn(ObsoleteWorkersApi::class)
class ExpireAfterAccessCacheConcurrentTest {

    @Volatile private var hasError = false

    @Volatile private var stopWorkers = false

    @Test
    fun concurrentGetWithEvictionDoesNotThrowCME() {
        val cache =
            ExpireAfterAccessCache<String, String>(
                expireAfterNanos = 2_000_000L,
                currentNanos = { currentNanoTime() },
            )
        val threadCount = 8
        val iterations = 2000
        val keySpace = 80

        val workers = List(threadCount) { Worker.start() }
        try {
            workers.forEachIndexed { tid, worker ->
                worker.executeAfter {
                    try {
                        repeat(iterations) { i ->
                            val key = "k${(i + tid * 37) % keySpace}"
                            val value = cache.getOrPut(key) { "v$key" }
                            if (value != "v$key") hasError = true
                        }
                    } catch (_: Throwable) {
                        hasError = true
                    }
                }
            }
        } finally {
            val terminations = workers.map { it.requestTermination(processScheduledJobs = true) }
            terminations.forEach { it.result }
        }

        assertTrue(
            !hasError,
            "Concurrent get with eviction should not throw or produce wrong values",
        )
    }

    @Test
    fun concurrentGetAndClearAllDoesNotThrowCME() {
        val cache =
            ExpireAfterAccessCache<String, String>(
                expireAfterNanos = 1_000_000_000L,
                currentNanos = { currentNanoTime() },
            )
        stopWorkers = false

        val workers = List(4) { Worker.start() }
        try {
            workers.forEachIndexed { tid, worker ->
                worker.executeAfter {
                    try {
                        var i = 0
                        while (!stopWorkers) {
                            val key = "k${(i + tid * 41) % 50}"
                            cache.getOrPut(key) { "v$key" }
                            i++
                        }
                    } catch (_: Throwable) {
                        hasError = true
                    }
                }
            }

            val clearer = Worker.start()
            try {
                clearer.executeAfter {
                    try {
                        repeat(100) {
                            var spin = 0
                            while (spin < 100_000) {
                                spin++
                            }
                            cache.clearAll()
                        }
                    } catch (_: Throwable) {
                        hasError = true
                    }
                }
            } finally {
                clearer.requestTermination(processScheduledJobs = true).result
            }
        } finally {
            stopWorkers = true
            val terminations = workers.map { it.requestTermination(processScheduledJobs = true) }
            terminations.forEach { it.result }
        }

        assertTrue(!hasError, "Concurrent get + clearAll should not throw")
    }
}
