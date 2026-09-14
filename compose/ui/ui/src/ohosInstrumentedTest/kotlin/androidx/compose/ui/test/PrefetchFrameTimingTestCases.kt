/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package androidx.compose.ui.test

import androidx.compose.ui.platform.ChoreographerManager
import androidx.compose.ui.platform.PrefetchBudgetSource
import androidx.compose.ui.platform.PrefetchFrameCallback
import androidx.compose.ui.platform.PrefetchFrameTiming
import org.jetbrains.skiko.currentNanoTime

/**
 * Covers the prefetch-frame callback contract and the onIdle deadline-freezing logic
 * introduced for the DVSync future-time overrun fix:
 *  - [ChoreographerManager.onFusionFrameIdle] freezes `localDeadline = now + timeLeft`
 *    (onIdle clock domain) and dispatches a [PrefetchFrameTiming] to every registered
 *    [PrefetchFrameCallback]; `timeLeft <= 0` and `now + timeLeft` overflow must skip
 *    dispatch.
 *  - [PrefetchFrameTiming] / [PrefetchBudgetSource] / [PrefetchFrameCallback] contract.
 *
 * Pure computation tests: no ArkUI lifecycle, no HAP, no real vsync. The trace calls
 * inside [ChoreographerManager.onFusionFrameIdle] no-op when no traceImpl is installed.
 */
internal object PrefetchFrameTimingTestCases {
    private const val Suite = "PrefetchFrameTimingTests"

    fun registerAll() {
        registerDispatchTests()
        registerGuardTests()
        registerRegistrationTests()
        registerContractTests()
    }

    private fun registerDispatchTests() {
        ohosComputationTest("prefetch.idle_dispatches_deadline_to_callback", Suite) {
            val received = mutableListOf<PrefetchFrameTiming>()
            val callback = PrefetchFrameCallback { timing -> received += timing }
            val timeLeft = 5_000_000L
            val frameSeqBefore = ChoreographerManager.getCurFrameTimeNs()
            val nowBefore = currentNanoTime()

            ChoreographerManager.registerPrefetchFrameCallback(callback)
            try {
                ChoreographerManager.onFusionFrameIdle(timeLeft)
                val nowAfter = currentNanoTime()

                assertEquals(
                    1,
                    received.size,
                    "onFusionFrameIdle must dispatch exactly once to a single callback",
                )
                val timing = received.first()
                assertEquals(
                    PrefetchBudgetSource.ArkUiIdleTimeLeft,
                    timing.budgetSource,
                    "idle budget source must be ArkUiIdleTimeLeft",
                )
                assertEquals(
                    frameSeqBefore,
                    timing.frameSequence,
                    "frameSequence must equal curFrameTimeNs at call time",
                )
                // deadline = currentNanoTime()(inside) + timeLeft, and that inner now is
                // bounded by [nowBefore, nowAfter].
                val slack = 2_000_000L
                val lower = nowBefore + timeLeft - slack
                val upper = nowAfter + timeLeft + slack
                assert(timing.localDeadlineNs in lower..upper) {
                    "localDeadlineNs=${timing.localDeadlineNs} must be ~now+timeLeft within [$lower, $upper]"
                }
            } finally {
                ChoreographerManager.removePrefetchFrameCallback(callback)
            }
        }

        ohosComputationTest("prefetch.idle_dispatches_all_registered_callbacks", Suite) {
            val receivedA = mutableListOf<PrefetchFrameTiming>()
            val receivedB = mutableListOf<PrefetchFrameTiming>()
            val a = PrefetchFrameCallback { timing -> receivedA += timing }
            val b = PrefetchFrameCallback { timing -> receivedB += timing }

            ChoreographerManager.registerPrefetchFrameCallback(a)
            ChoreographerManager.registerPrefetchFrameCallback(b)
            try {
                ChoreographerManager.onFusionFrameIdle(1_000_000L)

                assertEquals(1, receivedA.size, "callback A must be dispatched once")
                assertEquals(1, receivedB.size, "callback B must be dispatched once")
                assertEquals(
                    receivedA.first(),
                    receivedB.first(),
                    "all callbacks must receive the same PrefetchFrameTiming",
                )
                assertEquals(
                    PrefetchBudgetSource.ArkUiIdleTimeLeft,
                    receivedA.first().budgetSource,
                    "dispatched budget source must be ArkUiIdleTimeLeft",
                )
            } finally {
                ChoreographerManager.removePrefetchFrameCallback(a)
                ChoreographerManager.removePrefetchFrameCallback(b)
            }
        }
    }

    private fun registerGuardTests() {
        ohosComputationTest("prefetch.idle_zero_or_negative_budget_skips", Suite) {
            val received = mutableListOf<PrefetchFrameTiming>()
            val callback = PrefetchFrameCallback { timing -> received += timing }

            ChoreographerManager.registerPrefetchFrameCallback(callback)
            try {
                ChoreographerManager.onFusionFrameIdle(0L)
                ChoreographerManager.onFusionFrameIdle(-1L)

                assertEquals(
                    0,
                    received.size,
                    "timeLeft <= 0 must not dispatch any prefetch callback",
                )
            } finally {
                ChoreographerManager.removePrefetchFrameCallback(callback)
            }
        }

        ohosComputationTest("prefetch.idle_overflow_skips_callback", Suite) {
            val received = mutableListOf<PrefetchFrameTiming>()
            val callback = PrefetchFrameCallback { timing -> received += timing }

            ChoreographerManager.registerPrefetchFrameCallback(callback)
            try {
                // now > Long.MAX_VALUE - Long.MAX_VALUE == 0 always holds, so the overflow
                // guard must short-circuit before computing now + timeLeft.
                ChoreographerManager.onFusionFrameIdle(Long.MAX_VALUE)

                assertEquals(
                    0,
                    received.size,
                    "now + Long.MAX_VALUE must overflow and skip dispatch",
                )
            } finally {
                ChoreographerManager.removePrefetchFrameCallback(callback)
            }
        }
    }

    private fun registerRegistrationTests() {
        ohosComputationTest("prefetch.remove_callback_stops_dispatch", Suite) {
            val received = mutableListOf<PrefetchFrameTiming>()
            val callback = PrefetchFrameCallback { timing -> received += timing }

            ChoreographerManager.registerPrefetchFrameCallback(callback)
            ChoreographerManager.removePrefetchFrameCallback(callback)
            ChoreographerManager.onFusionFrameIdle(1_000_000L)

            assertEquals(
                0,
                received.size,
                "removed callback must not be dispatched",
            )
        }

        ohosComputationTest("prefetch.reregister_callback_resumes_dispatch", Suite) {
            val received = mutableListOf<PrefetchFrameTiming>()
            val callback = PrefetchFrameCallback { timing -> received += timing }

            ChoreographerManager.registerPrefetchFrameCallback(callback)
            ChoreographerManager.removePrefetchFrameCallback(callback)
            ChoreographerManager.registerPrefetchFrameCallback(callback)
            try {
                ChoreographerManager.onFusionFrameIdle(1_000_000L)

                assertEquals(
                    1,
                    received.size,
                    "re-registered callback must be dispatched again",
                )
            } finally {
                ChoreographerManager.removePrefetchFrameCallback(callback)
            }
        }
    }

    private fun registerContractTests() {
        ohosComputationTest("prefetch.frame_timing_data_contract", Suite) {
            val original = PrefetchFrameTiming(
                frameSequence = 10L,
                localDeadlineNs = 20L,
                budgetSource = PrefetchBudgetSource.TrustedVsyncDeadline,
            )
            val copied = original.copy(localDeadlineNs = 30L)

            assertEquals(20L, original.localDeadlineNs, "copy must not mutate the original")
            assertEquals(30L, copied.localDeadlineNs, "copy must apply the new localDeadlineNs")
            assertEquals(original.frameSequence, copied.frameSequence, "copy preserves frameSequence")
            assertEquals(original.budgetSource, copied.budgetSource, "copy preserves budgetSource")
            assert(original != copied) {
                "copy with different localDeadlineNs must not equal original"
            }
        }

        ohosComputationTest("prefetch.budget_source_enum_values", Suite) {
            val names = PrefetchBudgetSource.values().map { it.name }.toSet()
            assert("ArkUiIdleTimeLeft" in names) {
                "PrefetchBudgetSource must expose ArkUiIdleTimeLeft"
            }
            assert("TrustedVsyncDeadline" in names) {
                "PrefetchBudgetSource must expose TrustedVsyncDeadline"
            }
        }

        ohosComputationTest("prefetch.frame_callback_lambda_receives_timing", Suite) {
            val expected = PrefetchFrameTiming(
                frameSequence = 7L,
                localDeadlineNs = 99L,
                budgetSource = PrefetchBudgetSource.ArkUiIdleTimeLeft,
            )
            val callback = PrefetchFrameCallback { timing ->
                assertEquals(expected, timing, "lambda must receive the exact timing")
            }
            callback.doPrefetchFrame(expected)
        }
    }

    // ---- assertion helpers ----

    private fun <T> assertEquals(expected: T, actual: T, message: String) {
        if (expected != actual) {
            throw AssertionError("$message. Expected <$expected>, actual <$actual>")
        }
    }

    private fun assertEquals(expected: Long, actual: Long, message: String) {
        if (expected != actual) {
            throw AssertionError("$message. Expected <$expected>, actual <$actual>")
        }
    }

    private fun assertEquals(expected: Int, actual: Int, message: String) {
        if (expected != actual) {
            throw AssertionError("$message. Expected <$expected>, actual <$actual>")
        }
    }

    private fun assert(condition: Boolean, lazyMessage: () -> String) {
        if (!condition) throw AssertionError(lazyMessage())
    }
}
