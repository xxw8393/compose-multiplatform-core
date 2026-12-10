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

package androidx.compose.ui.text

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalNativeApi::class, NativeRuntimeApi::class)
class WeakKeysCacheMaintenanceTest {
    private data class Key(val value: Int)

    @Test
    fun liveKeysRemainCachedAcrossMaintenanceCycles() {
        val cache = WeakKeysCache<Key, Int>()
        val keys = List(32) { Key(it) }
        var loads = 0

        repeat(128) {
            for (key in keys) {
                assertEquals(key.value, cache.getOrPut(key) { loads++; it.value })
            }
        }

        assertEquals(keys.size, loads)
    }

    @Test
    fun failedLoaderDoesNotLeaveAnEntryOrHoldTheLock() {
        val cache = WeakKeysCache<Key, Int>()
        val key = Key(42)
        assertFailsWith<IllegalStateException> {
            cache.getOrPut(key) { error("loader failure") }
        }

        assertEquals(42, cache.getOrPut(key) { it.value })
        assertEquals(42, cache.getOrPut(key) { error("cached value must be reused") })
    }

    private data class CollidingKey(val value: Int) {
        override fun hashCode(): Int = 7
    }

    private class Value

    @Test
    fun equalKeysReuseValueButHashCollisionsDoNot() {
        val cache = WeakKeysCache<CollidingKey, Value>()
        val keys = List(32) { CollidingKey(it) }
        val values = keys.map { key -> cache.getOrPut(key) { Value() } }
        repeat(256) {
            keys.forEachIndexed { index, key ->
                assertSame(values[index], cache.getOrPut(key.copy()) { error("equal key missed") })
            }
        }
        assertEquals(32, keys.size) // Keep representative keys alive through maintenance.
    }

    @Test
    fun reentrantLoaderKeepsOuterPutAndOtherEntries() {
        val cache = WeakKeysCache<Key, Value>()
        val key = Key(1)
        val otherKey = Key(2)
        val outer = Value()
        val other = Value()
        assertSame(outer, cache.getOrPut(key) {
            cache.getOrPut(key) { Value() }
            cache.getOrPut(otherKey) { other }
            outer
        })
        repeat(4096) {
            assertSame(outer, cache.getOrPut(key) { error("outer value was lost") })
            assertSame(other, cache.getOrPut(otherKey) { error("other value was lost") })
        }
    }

    @Test
    fun failedReentrantLoaderPreservesItsSuccessfulInnerPut() {
        val cache = WeakKeysCache<Key, Value>()
        val key = Key(1)
        val value = Value()
        assertFailsWith<IllegalStateException> {
            cache.getOrPut(key) {
                cache.getOrPut(key) { value }
                error("outer failure")
            }
        }
        assertSame(value, cache.getOrPut(key) { error("inner value was lost") })
    }

    @Test
    fun maintenanceReleasesDeadValuesWithoutLosingCollidingLiveKeys() {
        val cache = WeakKeysCache<CollidingKey, Value>()
        val liveKeys = List(16) { CollidingKey(it) }
        val liveValues = liveKeys.map { cache.getOrPut(it) { Value() } }
        val deadValues = addTemporaryEntries(cache, 100, 64)
        GC.collect()
        repeat(8192) {
            val index = it % liveKeys.size
            assertSame(liveValues[index], cache.getOrPut(liveKeys[index]) { error("live key removed") })
        }
        GC.collect()
        assertTrue(deadValues.all { it.value == null }, "dead entries still retain values")
        liveKeys.forEachIndexed { index, key ->
            assertSame(liveValues[index], cache.getOrPut(key) { error("live key removed") })
        }
    }

    @Test
    fun firstDeletingGetActuallyReleasesAtMostEightDeadValues() {
        val cache = WeakKeysCache<CollidingKey, Value>()
        val deadValues = addTemporaryEntries(cache, 100, 64)
        val liveKey = CollidingKey(1)
        val liveValue = cache.getOrPut(liveKey) { Value() }
        GC.collect()
        GC.collect()
        assertEquals(0, deadValues.count { it.value == null })

        var released = 0
        var accesses = 0
        while (released == 0 && accesses < 2048) {
            assertSame(liveValue, cache.getOrPut(liveKey) { error("live key removed") })
            accesses++
            GC.collect()
            GC.collect()
            released = deadValues.count { it.value == null }
        }
        assertTrue(released in 1..8, "must observe actual deletion, not just 0 <= 8")
        repeat(8192) { cache.getOrPut(liveKey) { error("live key removed") } }
        GC.collect()
        assertTrue(deadValues.all { it.value == null })
    }

    @Test
    fun appendedEntriesAndRepeatedSweepsEventuallyReleaseDeadValues() {
        val cache = WeakKeysCache<CollidingKey, Value>()
        val liveKey = CollidingKey(1)
        cache.getOrPut(liveKey) { Value() }
        repeat(3) { cycle ->
            val oldValues = addTemporaryEntries(cache, 100 + cycle * 1000, 128)
            GC.collect()
            // Interleave growth with maintenance, including tail moves after deletion.
            val appended = (0 until 128).map { index ->
                cache.getOrPut(liveKey) { error("live key removed") }
                addTemporaryEntries(cache, 500 + cycle * 1000 + index, 1).single()
            }
            GC.collect()
            repeat(16384) { cache.getOrPut(liveKey) { error("live key removed") } }
            GC.collect()
            assertTrue((oldValues + appended).all { it.value == null })
        }
    }

    @OptIn(ObsoleteWorkersApi::class)
    @Test
    fun concurrentMaintenanceAndGcKeepSharedValuesConsistent() {
        val cache = WeakKeysCache<CollidingKey, Value>()
        val keys = List(32) { CollidingKey(it) }
        val values = keys.map { cache.getOrPut(it) { Value() } }
        val workers = List(3) { Worker.start() }
        try {
            val futures = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { Triple(cache, keys, values) }) { input ->
                    repeat(4096) {
                        val index = it % input.second.size
                        check(input.first.getOrPut(input.second[index]) { error("shared key missed") }
                            === input.third[index])
                    }
                }
            }
            repeat(1024) {
                val index = it % keys.size
                assertSame(values[index], cache.getOrPut(keys[index]) { error("main key missed") })
                if (it % 256 == 0) GC.collect()
            }
            futures.forEach { it.result }
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }

    private fun addTemporaryEntries(
        cache: WeakKeysCache<CollidingKey, Value>,
        first: Int,
        count: Int
    ): List<WeakReference<Value>> = List(count) { index ->
        val key = CollidingKey(first + index)
        WeakReference(cache.getOrPut(key) { Value() })
    }
}
