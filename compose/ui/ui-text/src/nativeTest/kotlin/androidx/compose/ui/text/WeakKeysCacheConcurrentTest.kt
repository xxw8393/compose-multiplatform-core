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
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(NativeRuntimeApi::class, ObsoleteWorkersApi::class)
class WeakKeysCacheConcurrentTest {

    data class MyKey(val v: Int)

    @Volatile private var hasError = false

    @Test
    fun concurrentGetWithGCDoesNotThrowCME() {
        val cache = WeakKeysCache<MyKey, Int>()
        val threadCount = 4
        val iterations = 1000
        val keySpace = 30

        val workers = List(threadCount) { Worker.start() }
        try {
            workers.forEachIndexed { tid, worker ->
                worker.executeAfter {
                    try {
                        repeat(iterations) { i ->
                            val key = MyKey((i + tid * 73) % keySpace)
                            val value = cache.getOrPut(key) { (i + tid) }
                            if (value < 0) hasError = true
                            if (i == iterations / 2) GC.collect()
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

        assertTrue(!hasError, "Concurrent get with GC should not throw CME")
    }

    @Test
    fun concurrentGetAfterGCTriggersCleanDoesNotThrowCME() {
        val cache = WeakKeysCache<MyKey, Int>()

        for (round in 0 until 5) {
            val workers = List(4) { Worker.start() }
            try {
                workers.forEachIndexed { tid, worker ->
                    worker.executeAfter {
                        try {
                            repeat(300) { i ->
                                val key = MyKey(round * 100 + (i + tid * 37) % 20)
                                cache.getOrPut(key) { i }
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
            GC.collect()
        }

        assertTrue(!hasError, "Concurrent get after GC (triggers clean) should not throw CME")
    }
}
