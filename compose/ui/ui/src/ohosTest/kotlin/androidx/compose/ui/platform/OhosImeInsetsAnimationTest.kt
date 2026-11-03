/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.BroadcastFrameClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
class OhosImeInsetsAnimationTest {
    @Test
    fun compatibilityAnimation_publishesIntermediateHeightBeforeTarget() = runTest {
        val clock = BroadcastFrameClock()
        val time = TestTimeSource()
        val animation = OhosImeInsetsAnimation(0f, CoroutineScope(coroutineContext + clock), time)
        try {
            animation.animateTo(800f)
            runCurrent()
            time += 125.milliseconds
            clock.sendFrame(125_000_000L)
            runCurrent()
            assertEquals(400f, animation.heightPx)

            time += 125.milliseconds
            clock.sendFrame(250_000_000L)
            runCurrent()
            assertEquals(800f, animation.heightPx)
        } finally {
            animation.dispose()
        }
    }

    @Test
    fun systemAnimation_firstFrameIncludesTimeSinceEvent() = runTest {
        val clock = BroadcastFrameClock()
        val time = TestTimeSource()
        val animation = OhosImeInsetsAnimation(0f, CoroutineScope(coroutineContext + clock), time)
        try {
            animation.animateSystemTo(800f, linear(200.0))
            time += 8.milliseconds
            runCurrent()
            clock.sendFrame(8_000_000L)
            // Publish before a dispatched continuation can miss this frame's layout.
            assertEquals(32f, animation.heightPx, 0.001f)
            runCurrent()

            time += 192.milliseconds
            clock.sendFrame(200_000_000L)
            runCurrent()
            assertEquals(800f, animation.heightPx)
        } finally {
            animation.dispose()
        }
    }

    @Test
    fun repeatedAvoidAreaTarget_doesNotRestartSystemAnimation() = runTest {
        val clock = BroadcastFrameClock()
        val time = TestTimeSource()
        val animation = OhosImeInsetsAnimation(0f, CoroutineScope(coroutineContext + clock), time)
        try {
            animation.animateSystemTo(800f, linear(200.0))
            runCurrent()
            time += 80.milliseconds
            clock.sendFrame(80_000_000L)
            runCurrent()
            assertEquals(320f, animation.heightPx)

            animation.animateTo(800f)
            time += 80.milliseconds
            clock.sendFrame(160_000_000L)
            runCurrent()
            assertEquals(640f, animation.heightPx)
        } finally {
            animation.dispose()
        }
    }

    @Test
    fun changedAvoidAreaTarget_interruptsSystemAnimationFromCurrentHeight() = runTest {
        val clock = BroadcastFrameClock()
        val time = TestTimeSource()
        val animation = OhosImeInsetsAnimation(0f, CoroutineScope(coroutineContext + clock), time)
        try {
            animation.animateSystemTo(800f, linear(400.0))
            runCurrent()
            time += 100.milliseconds
            clock.sendFrame(100_000_000L)
            runCurrent()
            assertEquals(200f, animation.heightPx)

            animation.animateTo(0f)
            runCurrent()
            assertEquals(200f, animation.heightPx)
            time += 125.milliseconds
            clock.sendFrame(225_000_000L)
            runCurrent()
            assertEquals(100f, animation.heightPx)

            time += 125.milliseconds
            clock.sendFrame(350_000_000L)
            runCurrent()
            assertEquals(0f, animation.heightPx)
        } finally {
            animation.dispose()
        }
    }

    @Test
    fun zeroDuration_appliesTargetImmediately() = runTest {
        val animation = OhosImeInsetsAnimation(0f, CoroutineScope(coroutineContext))
        try {
            animation.animateSystemTo(800f, linear(0.0))
            assertEquals(800f, animation.heightPx)
        } finally {
            animation.dispose()
        }
    }

    @Test
    fun dispose_preventsFurtherHeightUpdates() = runTest {
        val clock = BroadcastFrameClock()
        val time = TestTimeSource()
        val animation = OhosImeInsetsAnimation(0f, CoroutineScope(coroutineContext + clock), time)
        animation.animateSystemTo(800f, linear(200.0))
        runCurrent()
        time += 80.milliseconds
        clock.sendFrame(80_000_000L)
        runCurrent()
        val heightBeforeDispose = animation.heightPx

        animation.dispose()
        animation.animateTo(900f)
        animation.animateSystemTo(1000f, linear(200.0))
        time += 200.milliseconds
        clock.sendFrame(280_000_000L)
        runCurrent()

        assertEquals(heightBeforeDispose, animation.heightPx)
    }

    @Test
    fun cubicBezier_usesSystemControlPointsAndReachesTarget() {
        val spec =
            assertNotNull(createOhosImeAnimationSpec(2, 200.0, doubleArrayOf(0.25, 0.1, 0.25, 1.0)))
        assertEquals(0f, spec.fractionAt(0.0))
        assertTrue(spec.fractionAt(100.0) > 0.5f)
        assertEquals(1f, spec.fractionAt(200.0))
        assertNull(createOhosImeAnimationSpec(2, 200.0, doubleArrayOf(-0.1, 0.0, 1.0, 1.0)))
    }

    @Test
    fun spring_usesPhysicalParametersAndRejectsInvalidValues() {
        val spec =
            assertNotNull(createOhosImeAnimationSpec(1, 0.0, doubleArrayOf(0.0, 1.0, 228.0, 30.0)))
        assertEquals(0f, spec.fractionAt(0.0), 0.0001f)
        assertTrue(spec.durationMillis > 0.0)
        assertTrue(spec.fractionAt(spec.durationMillis / 2) > 0f)
        assertEquals(1f, spec.fractionAt(spec.durationMillis))
        assertNull(createOhosImeAnimationSpec(1, 0.0, doubleArrayOf(0.0, 0.0, 228.0, 30.0)))
        assertNull(createOhosImeAnimationSpec(1, 0.0, doubleArrayOf(0.0, 1.0, 228.0, -1.0)))
        assertNull(createOhosImeAnimationSpec(0, Double.NaN, doubleArrayOf()))
    }

    private fun linear(durationMillis: Double): OhosImeAnimationSpec =
        checkNotNull(createOhosImeAnimationSpec(0, durationMillis, doubleArrayOf()))
}
