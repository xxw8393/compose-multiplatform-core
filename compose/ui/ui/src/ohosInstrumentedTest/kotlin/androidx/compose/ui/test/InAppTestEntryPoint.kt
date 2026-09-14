/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:Suppress("FunctionName")

package androidx.compose.ui.test

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * In-app test entry point exported via @CName.
 *
 * Initializes the Kotlin main handler and runs in-app Compose UI foundation API checks.
 * Results are stored in [OhosInAppTestResults] for NAPI access.
 *
 * The actual @CName export is in the ui-ohos-test-launcher module's Launcher.kt,
 * which forwards to [runUiFoundationTests] because @CName functions from dependency
 * klibs are not re-exported when a different module produces the shared library.
 */

/**
 * Run in-app Compose UI foundation API checks and store results in [OhosInAppTestResults].
 * Called from the ui-ohos-test-launcher module's Launcher.kt.
 */
fun runUiFoundationTests() {
    ohosClearInAppTestResults()

    // ---- Compose runtime in HAP context ----

    ohosUiFoundationTest("ui_foundation.mutableState_works") {
        val state = mutableStateOf(42)
        if (state.value != 42) throw AssertionError("Initial value should be 42")
        state.value = 100
        if (state.value != 100) throw AssertionError("Updated value should be 100")
    }

    ohosUiFoundationTest("ui_foundation.derivedState_computes") {
        val a = mutableStateOf(10)
        val b = mutableStateOf(20)
        val sum = derivedStateOf { a.value + b.value }
        if (sum.value != 30) throw AssertionError("10 + 20 should be 30, got ${sum.value}")
    }

    ohosUiFoundationTest("ui_foundation.derivedState_recomputes") {
        val base = mutableStateOf(5)
        val doubled = derivedStateOf { base.value * 2 }
        if (doubled.value != 10) throw AssertionError("5 * 2 should be 10")
        base.value = 7
        if (doubled.value != 14) throw AssertionError("7 * 2 should be 14, got ${doubled.value}")
    }

    ohosUiFoundationTest("ui_foundation.snapshot_atomicity") {
        val a = mutableStateOf(0)
        val b = mutableStateOf(0)
        Snapshot.withMutableSnapshot {
            a.value = 1
            b.value = 2
        }
        if (a.value != 1 || b.value != 2) throw AssertionError("Both should be committed: a=${a.value}, b=${b.value}")
    }

    ohosUiFoundationTest("ui_foundation.snapshot_isolation") {
        val state = mutableStateOf("global")
        val snapshot = Snapshot.takeMutableSnapshot()
        try {
            snapshot.enter { state.value = "isolated" }
            if (state.value != "global") throw AssertionError("Global should be unchanged: ${state.value}")
        } finally {
            snapshot.dispose()
        }
    }

    ohosUiFoundationTest("ui_foundation.snapshot_apply") {
        val state = mutableStateOf(10)
        val snapshot = Snapshot.takeMutableSnapshot()
        try {
            snapshot.enter { state.value = 20 }
            snapshot.apply()
        } finally {
            snapshot.dispose()
        }
        if (state.value != 20) throw AssertionError("Should be 20 after apply, got ${state.value}")
    }

    // ---- Snapshot-aware collections ----

    ohosUiFoundationTest("ui_foundation.stateList_operations") {
        val list = SnapshotStateList<Int>()
        list.add(1)
        list.add(2)
        list.add(3)
        if (list.size != 3) throw AssertionError("Expected 3 elements, got ${list.size}")
        if (list[1] != 2) throw AssertionError("list[1] should be 2, got ${list[1]}")
        list.removeAt(1)
        if (list.toList() != listOf(1, 3)) throw AssertionError("After remove: [1, 3], got ${list.toList()}")
        list[0] = 10
        if (list[0] != 10) throw AssertionError("After set: list[0]=10, got ${list[0]}")
    }

    ohosUiFoundationTest("ui_foundation.stateMap_operations") {
        val map = SnapshotStateMap<String, Int>()
        map["width"] = 1080
        map["height"] = 1920
        if (map.size != 2) throw AssertionError("Expected 2 entries, got ${map.size}")
        if (map["width"] != 1080) throw AssertionError("width should be 1080, got ${map["width"]}")
        map["width"] = 1440
        if (map["width"] != 1440) throw AssertionError("width should be 1440 after update, got ${map["width"]}")
        map.remove("height")
        if (map.containsKey("height")) throw AssertionError("height should be removed")
    }

    ohosUiFoundationTest("ui_foundation.stateList_snapshot_isolation") {
        val list = SnapshotStateList<Int>()
        list.addAll(listOf(1, 2, 3))
        val snapshot = Snapshot.takeMutableSnapshot()
        try {
            snapshot.enter { list.add(4) }
            if (list.size != 3) throw AssertionError("Global list should still have 3 elements, got ${list.size}")
        } finally {
            snapshot.dispose()
        }
    }

    // ---- Snapshot observer (recomposition trigger mechanism) ----

    ohosUiFoundationTest("ui_foundation.snapshot_observer_detects_reads") {
        val state = mutableStateOf(42)
        val reads = mutableListOf<Any>()
        Snapshot.observe(readObserver = { reads.add(it) }) {
            state.value // trigger read
        }
        if (reads.isEmpty()) throw AssertionError("Read observer should capture state reads")
    }

    ohosUiFoundationTest("ui_foundation.snapshot_observer_detects_writes") {
        val state = mutableStateOf(0)
        val writes = mutableListOf<Any>()
        Snapshot.observe(writeObserver = { writes.add(it) }) {
            state.value = 99
        }
        if (writes.isEmpty()) throw AssertionError("Write observer should capture state writes")
        if (state.value != 99) throw AssertionError("State should be 99, got ${state.value}")
    }

    // ---- Layout infrastructure ----

    ohosUiFoundationTest("ui_foundation.density_dp_to_px") {
        val density = Density(density = 3.0f)
        val px = with(density) { 10.dp.toPx() }
        if (px != 30.0f) throw AssertionError("10dp at 3x density should be 30px, got $px")
    }

    ohosUiFoundationTest("ui_foundation.density_px_to_dp") {
        val density = Density(density = 2.0f)
        val dp = with(density) { 20f.toDp() }
        if (dp.value != 10.0f) throw AssertionError("20px at 2x density should be 10dp, got ${dp.value}")
    }

    ohosUiFoundationTest("ui_foundation.constraints_bounded") {
        val constraints = Constraints(minWidth = 100, maxWidth = 500, minHeight = 200, maxHeight = 800)
        if (!constraints.hasBoundedWidth) throw AssertionError("Should have bounded width")
        if (constraints.minWidth != 100) throw AssertionError("minWidth should be 100, got ${constraints.minWidth}")
        if (constraints.maxWidth != 500) throw AssertionError("maxWidth should be 500, got ${constraints.maxWidth}")
    }

    ohosUiFoundationTest("ui_foundation.int_size_and_offset") {
        val size = IntSize(1080, 1920)
        if (size.width != 1080) throw AssertionError("width should be 1080, got ${size.width}")
        val offset = IntOffset(100, 200)
        if (offset.x != 100) throw AssertionError("x should be 100, got ${offset.x}")
    }

    // ---- Geometry (used in drawing and clipping) ----

    ohosUiFoundationTest("ui_foundation.rect_contains_point") {
        val rect = Rect(0f, 0f, 100f, 100f)
        val inside = Offset(50f, 50f)
        val outside = Offset(150f, 150f)
        if (!rect.contains(inside)) throw AssertionError("(50,50) should be inside [0,0,100,100]")
        if (rect.contains(outside)) throw AssertionError("(150,150) should be outside [0,0,100,100]")
    }

    ohosUiFoundationTest("ui_foundation.rect_intersect") {
        val a = Rect(0f, 0f, 100f, 100f)
        val b = Rect(50f, 50f, 150f, 150f)
        val intersection = a.intersect(b)
        if (intersection != Rect(50f, 50f, 100f, 100f)) {
            throw AssertionError("Intersection should be [50,50,100,100], got $intersection")
        }
    }

    ohosUiFoundationTest("ui_foundation.size_operations") {
        val size = Size(200f, 300f)
        if (size.width != 200f) throw AssertionError("width should be 200, got ${size.width}")
        if (size.height != 300f) throw AssertionError("height should be 300, got ${size.height}")
        val doubled = Size(size.width * 2, size.height * 2)
        if (doubled.width != 400f) throw AssertionError("doubled width should be 400, got ${doubled.width}")
    }

    // ---- Color (used in drawing) ----

    ohosUiFoundationTest("ui_foundation.color_argb") {
        val red = Color(red = 1f, green = 0f, blue = 0f, alpha = 1f)
        if (red.alpha != 1f) throw AssertionError("Alpha should be 1.0, got ${red.alpha}")
        if (red.red != 1f) throw AssertionError("Red should be 1.0, got ${red.red}")
        val semiTransparent = Color(red = 0f, green = 1f, blue = 0f, alpha = 0.5f)
        // Color uses 8-bit internal storage, so 0.5 rounds to ~0.502
        if (kotlin.math.abs(semiTransparent.alpha - 0.5f) > 0.01f) {
            throw AssertionError("Alpha should be ~0.5, got ${semiTransparent.alpha}")
        }
    }

    ohosUiFoundationTest("ui_foundation.color_copy") {
        val original = Color(red = 1f, green = 0f, blue = 0f, alpha = 1f)
        val modified = original.copy(alpha = 0.5f)
        if (modified.red != original.red) throw AssertionError("Red should be preserved")
        if (kotlin.math.abs(modified.alpha - 0.5f) > 0.01f) {
            throw AssertionError("Alpha should be ~0.5, got ${modified.alpha}")
        }
    }

    // ---- Batch state update (frame commit pattern) ----

    ohosUiFoundationTest("ui_foundation.batch_state_commit") {
        val states = (0..9).map { mutableStateOf(it) }
        Snapshot.withMutableSnapshot {
            states.forEachIndexed { i, state -> state.value = i * 10 }
        }
        states.forEachIndexed { i, state ->
            if (state.value != i * 10) {
                throw AssertionError("states[$i] should be ${i * 10}, got ${state.value}")
            }
        }
    }

}

fun ohosUiFoundationTest(
    name: String,
    block: () -> Unit
) {
    try {
        block()
        OhosInAppTestResults.addResult(name, true)
    } catch (e: Exception) {
        OhosInAppTestResults.addResult(name, false)
    }
}

fun ohosRecordInAppTestResult(name: String, passed: Boolean = true) {
    OhosInAppTestResults.addResult(name, passed)
}

fun ohosClearInAppTestResults() {
    OhosInAppTestResults.clear()
}

fun ohosRenderingVisualResult(casePrefix: String, marker: String, passed: Boolean = true) {
    require(casePrefix.isNotBlank()) { "rendering visual test prefix must not be blank" }
    require(marker.isNotBlank()) { "visual marker must not be blank" }
    ohosRecordInAppTestResult("$casePrefix.$marker", passed)
}

fun ohosRenderingVisualContentComposed(casePrefix: String, passed: Boolean = true) {
    ohosRenderingVisualResult(casePrefix, "compose_visual_content_composed", passed)
}

/**
 * Shared holder for in-app test results produced in controller context
 * and consumed by OhosComputationTestRegistry NAPI exports.
 */
object OhosInAppTestResults {
    private val resultMap = mutableMapOf<String, Boolean>()

    var results: List<Pair<String, Boolean>>
        get() = resultMap.map { it.key to it.value }
        set(value) {
            resultMap.clear()
            value.forEach { (name, passed) ->
                resultMap[name] = passed
            }
        }

    fun addResult(name: String, passed: Boolean) {
        resultMap[name] = passed
    }

    fun clear() {
        resultMap.clear()
    }
}
