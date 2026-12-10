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

package androidx.compose.ui

import androidx.compose.ui.geometry.Offset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LinearMotionStateTest {
    private data class Translation(
        val targetX: Float,
        val targetY: Float,
        val durationMillis: Int,
    )

    private class Flight {
        val state = LinearMotionState()
        var driver: NativeLinearMotionDriver? = null
        val placements = mutableListOf<Offset>()
        val stops = mutableListOf<Offset>()
        val calls = mutableListOf<Translation>()
        var accepted = true
        var fallback = false
        val id = Any()

        init {
            state.onUpdate = { changed ->
                if (changed) {
                    driver?.stop(state, 0) { x, y -> stops += Offset(x, y) }
                    driver = null
                    fallback = false
                }
            }
        }

        fun drawPlacement(elapsedMillis: Long = 0) {
            if (driver == null) {
                val position = state.positionAt(elapsedMillis)
                driver = NativeLinearMotionDriver(position)
                placements += position
            }
        }

        fun submit(elapsedMillis: Long = 0) {
            if (fallback) return
            drawPlacement(elapsedMillis)
            if (!state.running) return
            fallback = !checkNotNull(driver).update(
                state,
                elapsedMillis,
                submit = { x, y, duration ->
                    calls += Translation(x, y, duration)
                    accepted
                },
                place = { x, y -> stops += Offset(x, y) },
            )
        }

        fun frame(
            x: Float = 300f,
            remaining: Long = 8000,
            running: Boolean = true,
            rate: Float = 1f,
            id: Any = this.id,
        ) {
            state.update(x, 68f, -100f, 68f, remaining, running, id, rate)
            submit()
        }
    }

    @Test
    fun firstFramePlacesTheLayerAndNextFrameSubmitsOnlyTheTarget() {
        val flight = Flight()
        flight.state.update(300f, 68f, -100f, 68f, 8000, true, flight.id)
        flight.drawPlacement()
        assertEquals(listOf(Offset(300f, 68f)), flight.placements)
        assertTrue(flight.calls.isEmpty())
        flight.submit()
        flight.frame(299f, 7980)
        repeat(10) { flight.frame(298f - it, 7960L - it * 20) }
        assertEquals(Translation(-400f, 0f, 8000), flight.calls.single())
        assertFalse(flight.fallback)
    }

    @Test
    fun repeatedUpdatesCannotRejectAnAcceptedFlight() {
        val flight = Flight()
        flight.frame()
        flight.accepted = false
        repeat(3) { flight.frame() }
        flight.frame(299f, 7980)
        assertFalse(flight.fallback)
        assertEquals(1, flight.calls.size)
        flight.frame(299f, 7980, id = Any())
        assertTrue(flight.fallback)
        assertEquals(2, flight.calls.size)
    }

    @Test
    fun globalOrSingleItemPausePinsAndResumeStartsFromTheCurrentPosition() {
        val flight = Flight()
        flight.frame()
        flight.frame(299f, 7980)
        flight.frame(200f, 6000, running = false)
        flight.frame(200f, 6000, running = false)
        assertEquals(Offset(-100f, 0f), flight.stops.single())
        assertEquals(1, flight.calls.size)
        flight.frame(200f, 6000)
        flight.frame(199f, 5980)
        assertEquals(Translation(-300f, 0f, 6000), flight.calls.last())
        assertEquals(2, flight.calls.size)
    }

    @Test
    fun speedChangesAndSeekIdentityRestartTheNativeFlight() {
        val flight = Flight()
        flight.frame()
        flight.frame()
        flight.frame(200f, 6000, rate = 2f)
        flight.frame(198f, 5960, rate = 2f)
        assertEquals(Translation(-300f, 0f, 3000), flight.calls.last())
        flight.frame(300f, 8000, id = Any())
        assertEquals(Translation(-400f, 0f, 8000), flight.calls.last())
        assertEquals(3, flight.calls.size)
    }

    @Test
    fun rejectionFallsBackWithoutStartingUntilANewFlight() {
        val flight = Flight()
        var starts = 0
        flight.accepted = false
        flight.state.update(
            300f,
            68f,
            -100f,
            68f,
            8000,
            true,
            flight.id,
            autonomous = true,
            startWhenReady = true,
            onNativeStarted = { starts++ },
        )
        flight.submit()
        assertTrue(flight.fallback)
        assertEquals(0, starts)
        flight.accepted = true
        flight.frame(299f, 7980)
        assertEquals(1, flight.calls.size)
        flight.frame(290f, 7800, id = Any())
        assertEquals(Translation(-390f, 0f, 7800), flight.calls.last())
        assertFalse(flight.fallback)
    }

    @Test
    fun elapsedAutonomousFlightPlacesItsEndImmediately() {
        val flight = Flight()
        flight.state.update(100f, 10f, -20f, 50f, 600, true, flight.id, autonomous = true)
        flight.drawPlacement()
        flight.submit(elapsedMillis = 700)
        assertEquals(Offset(-120f, 40f), flight.stops.single())
        assertTrue(flight.calls.isEmpty())
    }

    @Test
    fun delayedPreparationKeepsFreshAutonomousFlightAtItsOrigin() {
        val flight = Flight()
        flight.state.update(
            300f,
            68f,
            -100f,
            68f,
            8000,
            true,
            flight.id,
            autonomous = true,
            startWhenReady = true,
        )
        flight.submit(elapsedMillis = 3000)
        repeat(100) { flight.submit(elapsedMillis = 4000L + it) }
        assertEquals(Translation(-400f, 0f, 8000), flight.calls.single())
    }

    @Test
    fun autonomousResumeProjectsTheCurrentPositionWithoutBusinessTicks() {
        val flight = Flight()
        flight.state.update(200f, 68f, -100f, 68f, 6000, true, flight.id, autonomous = true)
        flight.submit(elapsedMillis = 1000)
        val call = flight.calls.single()
        assertEquals(150f, flight.placements.single().x, 0.001f)
        assertEquals(-250f, call.targetX)
        assertEquals(5000, call.durationMillis)
    }

    @Test
    fun nativeStartRunsOnceWhenTheSegmentIsAccepted() {
        val flight = Flight()
        var starts = 0
        fun sample() =
            flight.state.update(
                300f,
                0f,
                -100f,
                0f,
                8000,
                true,
                flight.id,
                autonomous = true,
                startWhenReady = true,
                onNativeStarted = { starts++ },
            )
        sample()
        flight.submit()
        assertEquals(1, starts)
        repeat(3) {
            sample()
            flight.submit()
        }
        assertEquals(1, starts)
        assertEquals(1, flight.calls.size)
        assertFalse(flight.state.startWhenReady)
    }

    @Test
    fun initialPlacementAndTargetAreRelativeToTheFixedLayoutPosition() {
        val first = Flight()
        first.state.update(40.25f, -10.25f, 90f, 50f, 1000, true, first.id)
        first.submit()
        first.state.update(41f, -9f, 90f, 50f, 980, true, first.id)
        first.submit()
        assertEquals(Translation(50f, 60f, 1000), first.calls.single())

        val reused = Flight()
        reused.state.update(-20f, 30f, 0f, 0f, 100, true, reused.id, autonomous = true)
        reused.submit()
        assertEquals(Translation(20f, -30f, 100), reused.calls.single())
    }
}
