/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.ui.test

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.layout.RootColumnOverflowReporter
import androidx.compose.ui.unit.Constraints
import kotlin.math.abs

/**
 * Pure computation tests for [RootColumnOverflowReporter]: multi-handle resolution, owner takeover,
 * viewport gating, and request lifecycle.
 *
 * These cases call the reporter directly with synthetic handles; no Compose layout is involved.
 * Every case leaves the singleton clean via try/finally so tests cannot pollute each other.
 */
internal object RootColumnOverflowReporterTestCases {

    private const val Suite = "RootColumnOverflowReporterTests"
    private const val ScaleTolerance = 0.0001f

    fun registerAll() {
        registerMultiHandleResolve()
        registerMultiHandleDispose()
        registerUntrackedAndEmptyResolution()
        registerRequestUpdatesBothDirections()
        registerResolvedHandleCanReportAgain()
        registerViewportGateUpdates()
        registerOwnerTakeover()
    }

    private fun registerMultiHandleResolve() {
        ohosComputationTest("ui.root_column_overflow_multi_handle_resolve", Suite) {
            val log = CallbackLog()
            val h90 = Any()
            val h85 = Any()
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(log.owner, log.onScale, log.onReset)
            RootColumnOverflowReporter.updateViewportHeight(1000)
            try {
                RootColumnOverflowReporter.reportOverflow(h90, 1000, 900)
                RootColumnOverflowReporter.reportOverflow(h85, 1000, 850)
                RootColumnOverflowReporter.checkOverflowResolved(h85, 600, 850)
                RootColumnOverflowReporter.checkOverflowResolved(h90, 700, 900)
                assertEvents(log.events, 0.90f, 0.85f, 0.90f, null)
            } finally {
                RootColumnOverflowReporter.clearCallbacks(log.owner)
                RootColumnOverflowReporter.disposeColumn(h90)
                RootColumnOverflowReporter.disposeColumn(h85)
            }
        }
    }

    private fun registerMultiHandleDispose() {
        ohosComputationTest("ui.root_column_overflow_multi_handle_dispose", Suite) {
            val log = CallbackLog()
            val h90 = Any()
            val h85 = Any()
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(log.owner, log.onScale, log.onReset)
            RootColumnOverflowReporter.updateViewportHeight(1000)
            try {
                RootColumnOverflowReporter.reportOverflow(h90, 1000, 900)
                RootColumnOverflowReporter.reportOverflow(h85, 1000, 850)
                RootColumnOverflowReporter.disposeColumn(h85)
                RootColumnOverflowReporter.disposeColumn(h85)
                RootColumnOverflowReporter.disposeColumn(h90)
                RootColumnOverflowReporter.disposeColumn(h90)
                assertEvents(log.events, 0.90f, 0.85f, 0.90f, null)
            } finally {
                RootColumnOverflowReporter.clearCallbacks(log.owner)
                RootColumnOverflowReporter.disposeColumn(h90)
                RootColumnOverflowReporter.disposeColumn(h85)
            }
        }
    }

    private fun registerUntrackedAndEmptyResolution() {
        ohosComputationTest("ui.root_column_overflow_untracked_and_empty_resolution", Suite) {
            val log = CallbackLog()
            val active = Any()
            val untracked = Any()
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(log.owner, log.onScale, log.onReset)
            RootColumnOverflowReporter.updateViewportHeight(1000)
            try {
                RootColumnOverflowReporter.reportOverflow(active, 1000, 850)
                // An unrelated handle must never clear a sibling's scale request.
                RootColumnOverflowReporter.checkOverflowResolved(untracked, 1, Constraints.Infinity)
                assertEvents(log.events, 0.85f)
                // Empty content resolves the active request back to full scale.
                RootColumnOverflowReporter.checkOverflowResolved(active, 0, 850)
                assertEvents(log.events, 0.85f, null)
            } finally {
                RootColumnOverflowReporter.clearCallbacks(log.owner)
                RootColumnOverflowReporter.disposeColumn(active)
                RootColumnOverflowReporter.disposeColumn(untracked)
            }
        }
    }

    private fun registerRequestUpdatesBothDirections() {
        ohosComputationTest("ui.root_column_overflow_request_updates_both_directions", Suite) {
            val log = CallbackLog()
            val handle = Any()
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(log.owner, log.onScale, log.onReset)
            RootColumnOverflowReporter.updateViewportHeight(1000)
            try {
                // The newest request for the same handle always wins, whether the
                // requested scale shrinks or grows back.
                RootColumnOverflowReporter.reportOverflow(handle, 1000, 900)
                RootColumnOverflowReporter.reportOverflow(handle, 1000, 850)
                RootColumnOverflowReporter.reportOverflow(handle, 1000, 950)
                assertEvents(log.events, 0.90f, 0.85f, 0.95f)
            } finally {
                RootColumnOverflowReporter.clearCallbacks(log.owner)
                RootColumnOverflowReporter.disposeColumn(handle)
            }
        }
    }

    private fun registerResolvedHandleCanReportAgain() {
        ohosComputationTest("ui.root_column_overflow_resolved_handle_can_report_again", Suite) {
            val log = CallbackLog()
            val handle = Any()
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(log.owner, log.onScale, log.onReset)
            RootColumnOverflowReporter.updateViewportHeight(1000)
            try {
                RootColumnOverflowReporter.reportOverflow(handle, 1100, 1000)
                RootColumnOverflowReporter.checkOverflowResolved(handle, 800, 1000)
                RootColumnOverflowReporter.reportOverflow(handle, 1100, 1000)
                assertEvents(log.events, 1000f / 1100f, null, 1000f / 1100f)
            } finally {
                RootColumnOverflowReporter.clearCallbacks(log.owner)
                RootColumnOverflowReporter.disposeColumn(handle)
            }
        }
    }

    private fun registerViewportGateUpdates() {
        ohosComputationTest("ui.root_column_overflow_viewport_gate_updates", Suite) {
            val log = CallbackLog()
            val h1 = Any()
            val h2 = Any()
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(log.owner, log.onScale, log.onReset)
            RootColumnOverflowReporter.updateViewportHeight(1000)
            RootColumnOverflowReporter.updateViewportHeight(0) // non-positive: ignored
            try {
                // Below the 60% page-viewport gate: no scale.
                RootColumnOverflowReporter.reportOverflow(h1, 1000, 599)
                // At the gate boundary the request clamps to the 0.85 minimum.
                RootColumnOverflowReporter.reportOverflow(h1, 1000, 600)
                RootColumnOverflowReporter.updateViewportHeight(2000)
                RootColumnOverflowReporter.disposeColumn(h1)
                // Gate follows the new viewport height.
                RootColumnOverflowReporter.reportOverflow(h2, 2000, 1199)
                RootColumnOverflowReporter.reportOverflow(h2, 2000, 1200)
                assertEvents(log.events, 0.85f, null, 0.85f)
            } finally {
                RootColumnOverflowReporter.clearCallbacks(log.owner)
                RootColumnOverflowReporter.disposeColumn(h1)
                RootColumnOverflowReporter.disposeColumn(h2)
            }
        }
    }

    private fun registerOwnerTakeover() {
        ohosComputationTest("ui.root_column_overflow_owner_takeover", Suite) {
            val a = CallbackLog()
            val b = CallbackLog()
            val columnA = Any()
            val columnB = Any()
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(a.owner, a.onScale, a.onReset)
            RootColumnOverflowReporter.updateViewportHeight(1000)
            try {
                RootColumnOverflowReporter.reportOverflow(columnA, 1000, 850)
                assertEvents(a.events, 0.85f)

                // Owner switch restores full scale through the old owner's callbacks.
                RootColumnOverflowReporter.setCallbacks(b.owner, b.onScale, b.onReset)
                assertEvents(a.events, 0.85f, null)
                RootColumnOverflowReporter.updateViewportHeight(1000)

                // The cleared columnA request must not affect the new owner.
                RootColumnOverflowReporter.checkOverflowResolved(columnA, 1, 850)
                assertEvents(b.events)

                RootColumnOverflowReporter.reportOverflow(columnB, 1000, 900)
                assertEvents(b.events, 0.90f)

                // Clearing with a non-owner is a no-op.
                RootColumnOverflowReporter.clearCallbacks(a.owner)
                assertEvents(b.events, 0.90f)

                RootColumnOverflowReporter.clearCallbacks(b.owner)
                assertEvents(b.events, 0.90f, null)
            } finally {
                // Only clears when b is still the owner; a no-op otherwise.
                RootColumnOverflowReporter.clearCallbacks(b.owner)
                RootColumnOverflowReporter.disposeColumn(columnA)
                RootColumnOverflowReporter.disposeColumn(columnB)
            }
        }
    }

    // ---- Helpers ----

    private class CallbackLog {
        val owner = Any()
        val events = mutableListOf<Float?>()
        val onScale: (Float) -> Unit = { scale -> events.add(scale) }
        val onReset: () -> Unit = { events.add(null) }
    }

    /** Exact sequence match; a [Float] is a scale event, `null` is a reset event. */
    private fun assertEvents(actual: List<Float?>, vararg expected: Float?) {
        if (actual.size != expected.size) {
            throw AssertionError(
                "Event count mismatch (expected=${expected.toList()}, actual=$actual)"
            )
        }
        for (index in expected.indices) {
            val expectedEvent = expected[index]
            val actualEvent = actual[index]
            if (expectedEvent == null || actualEvent == null) {
                if (expectedEvent != actualEvent) {
                    throw AssertionError(
                        "Event[$index] mismatch " +
                            "(expected=$expectedEvent, actual=$actualEvent, all=$actual)"
                    )
                }
            } else if (abs(expectedEvent - actualEvent) > ScaleTolerance) {
                throw AssertionError(
                    "Event[$index] scale mismatch " +
                        "(expected=$expectedEvent, actual=$actualEvent, all=$actual)"
                )
            }
        }
    }
}
