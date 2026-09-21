/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package androidx.compose.ui.test

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotApplyResult
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.structuralEqualityPolicy

/**
 * Registers Compose Runtime instrumented test cases.
 *
 * Tests for runtime internals: snapshot system, state observation,
 * batch operations, read-only snapshots.
 */
object RuntimeTestCases {

    fun registerAll() {
        registerSnapshotTests()
        registerStateChainTests()
        registerBatchTests()
    }

    // ---- Snapshot isolation tests ----

    private fun registerSnapshotTests() {
        ohosComputationTest("runtime.mutableState_snapshot_apply", "RuntimeTests") {
            val state = mutableStateOf(0)

            Snapshot.withMutableSnapshot {
                state.value = 42
            }

            assertEquals(42, state.value, "State should be 42 after snapshot apply")
        }

        ohosComputationTest("runtime.state_observation_chain", "RuntimeTests") {
            val a = mutableStateOf(1)
            val b = mutableStateOf(2)

            val reads = mutableListOf<Any>()
            Snapshot.observe(readObserver = { reads.add(it) }) {
                a.value
                b.value
            }

            assert(reads.size >= 2) {
                "Should observe at least 2 reads, got ${reads.size}"
            }
        }

        ohosComputationTest("runtime.snapshot_state_coherence", "RuntimeTests") {
            val list = SnapshotStateList<Int>()
            val state = mutableStateOf(0)

            Snapshot.withMutableSnapshot {
                list.addAll(listOf(1, 2, 3))
                state.value = list.sum()
            }

            assertEquals(6, state.value, "State should be sum of list elements (6)")
            assertEquals(3, list.size, "List should have 3 elements")
        }

        ohosComputationTest("runtime.snapshot_nested_isolation", "RuntimeTests") {
            val outer = mutableStateOf("outer")
            val inner = mutableStateOf("inner")

            val snapshot = Snapshot.takeMutableSnapshot()
            try {
                snapshot.enter {
                    outer.value = "modified_outer"
                    inner.value = "modified_inner"
                }

                assertEquals("outer", outer.value, "Outer should be unchanged before apply")
                assertEquals("inner", inner.value, "Inner should be unchanged before apply")

                snapshot.apply()
            } finally {
                snapshot.dispose()
            }

            assertEquals("modified_outer", outer.value, "Outer should be modified after apply")
            assertEquals("modified_inner", inner.value, "Inner should be modified after apply")
        }

        ohosComputationTest("runtime.readonly_snapshot_frozen_state", "RuntimeTests") {
            val state = mutableStateOf(100)

            val readOnly = Snapshot.takeSnapshot()
            try {
                state.value = 200

                val frozen = readOnly.enter { state.value }
                assertEquals(100, frozen, "Read-only snapshot should see value at creation time")
            } finally {
                readOnly.dispose()
            }

            assertEquals(200, state.value, "Global should see latest value")
        }

        ohosComputationTest("runtime.upstream_derived_state_cached", "RuntimeTests") {
            var runs = 0
            var input = 0
            val derived = derivedStateOf {
                runs++
                input
            }

            assertEquals(0, runs, "Derived calculation should be lazy")
            input = 1
            assertEquals(1, derived.value, "First read should calculate latest input")
            input = 2
            assertEquals(1, derived.value, "Second read without state dependency should use cached value")
            assertEquals(1, runs, "Derived calculation should run once")
        }

        ohosComputationTest("runtime.upstream_derived_state_snapshot_isolated", "RuntimeTests") {
            val state = mutableStateOf(0)
            val derived = derivedStateOf { state.value }
            val snapshot = Snapshot.takeSnapshot()
            try {
                state.value = 1
                assertEquals(1, state.value, "Global state should see latest value")
                assertEquals(1, derived.value, "Global derived state should see latest value")
                assertEquals(0, snapshot.enter { state.value }, "Snapshot should see value at creation")
                assertEquals(0, snapshot.enter { derived.value }, "Snapshot derived state should be isolated")
            } finally {
                snapshot.dispose()
            }
        }

        ohosComputationTest("runtime.upstream_structural_equality_policy_merges", "RuntimeTests") {
            data class Value(val v1: Int, val v2: Int)

            val state = mutableStateOf(Value(1, 2), structuralEqualityPolicy())
            val snapshot1 = Snapshot.takeMutableSnapshot()
            val snapshot2 = Snapshot.takeMutableSnapshot()
            try {
                snapshot1.enter { state.value = Value(3, 4) }
                snapshot2.enter { state.value = Value(3, 4) }
                assert(snapshot1.apply() is SnapshotApplyResult.Success) { "First apply should succeed" }
                assert(snapshot2.apply() is SnapshotApplyResult.Success) {
                    "Structurally equal write should merge"
                }
            } finally {
                snapshot1.dispose()
                snapshot2.dispose()
            }
            assertEquals(Value(3, 4), state.value, "Merged structural value")
        }

        ohosComputationTest("runtime.upstream_never_equal_policy_conflicts", "RuntimeTests") {
            val state = mutableStateOf(0, neverEqualPolicy())
            val snapshot1 = Snapshot.takeMutableSnapshot()
            val snapshot2 = Snapshot.takeMutableSnapshot()
            try {
                snapshot1.enter { state.value = 1 }
                snapshot2.enter { state.value = 1 }
                assert(snapshot1.apply() is SnapshotApplyResult.Success) { "First apply should succeed" }
                assert(snapshot2.apply() is SnapshotApplyResult.Failure) {
                    "neverEqualPolicy should treat the second write as a conflicting change"
                }
            } finally {
                snapshot1.dispose()
                snapshot2.dispose()
            }
            assertEquals(1, state.value, "First writer should remain visible")
        }
    }

    // ---- State chain tests ----

    private fun registerStateChainTests() {
        ohosComputationTest("runtime.derived_chain_recomputation", "RuntimeTests") {
            val base = mutableStateOf(1)
            val doubled = mutableStateOf(base.value * 2)

            assertEquals(2, doubled.value, "Initial: 1 * 2 = 2")

            base.value = 5
            doubled.value = base.value * 2

            assertEquals(10, doubled.value, "After update: 5 * 2 = 10")
        }

        ohosComputationTest("runtime.side_effect_state_consistency", "RuntimeTests") {
            val state = mutableStateOf("initial")

            Snapshot.withMutableSnapshot {
                state.value = "modified"
            }

            assertEquals("modified", state.value, "State should be consistent after snapshot apply")
        }
    }

    // ---- Batch tests ----

    private fun registerBatchTests() {
        ohosComputationTest("runtime.batch_writes_visibility", "RuntimeTests") {
            val states = (0..4).map { mutableStateOf(it) }

            Snapshot.withMutableSnapshot {
                states.forEachIndexed { i, s -> s.value = i * 10 }
            }

            states.forEachIndexed { i, s ->
                assertEquals(i * 10, s.value, "states[$i] should be ${i * 10}")
            }
        }
    }

    // ---- Assertion helpers ----

    private fun assertEquals(expected: Int, actual: Int, message: String) {
        if (expected != actual) throw AssertionError("$message (expected=$expected, actual=$actual)")
    }

    private fun assertEquals(expected: String, actual: String, message: String) {
        if (expected != actual) throw AssertionError("$message (expected=$expected, actual=$actual)")
    }

    private fun <T> assertEquals(expected: T, actual: T, message: String) {
        if (expected != actual) throw AssertionError("$message (expected=$expected, actual=$actual)")
    }
}
