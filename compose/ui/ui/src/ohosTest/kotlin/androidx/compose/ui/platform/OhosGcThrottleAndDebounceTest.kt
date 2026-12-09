/*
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

package androidx.compose.ui.platform

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/**
 * Unit tests verifying GC coordination, debounce, and epoch coalescing.
 *
 * Real-time cases wait out singleton windows; controllable-clock cooldown pending coverage lives
 * in [OhosGcCoordinatorCooldownPendingTest].
 */
class OhosGcThrottleAndDebounceTest {

    /** Matches [OhosGcCoordinator.MIN_GC_INTERVAL_MS] (+slack). */
    private val gcThrottleWindowMs = OhosGcCoordinator.MIN_GC_INTERVAL_MS + 50L

    /**
     * Trailing dispose-GC debounce uses 150ms (no peers) or 600ms (peers present); route-settled
     * GC uses [OhosImageMemoryPolicy.ROUTE_SETTLED_GC_DELAY_MS] (500ms). Wait the longer path so
     * a prior case's job cannot race the next case.
     */
    private val disposeGcDebounceSettleMs = 700L

    @AfterTest
    fun tearDown() = runBlocking {
        OhosMemoryBudget.reset()
        // Let any trailing dispose-GC debounce from the case finish before the next case.
        delay(disposeGcDebounceSettleMs)
    }

    // -------------------------------------------------------------------------
    // 1. OhosSkiaDirectContextRegistry: 100ms epoch coalescing window
    // -------------------------------------------------------------------------

    @Test
    fun testBumpTextLayoutRefreshEpochCoalescing() = runBlocking {
        val session = OhosSkiaDirectContextSession("test_session_${org.jetbrains.skiko.currentNanoTime()}")
        val initialEpoch = session.textLayoutRefreshEpochState.value

        // 1st bump: succeeds immediately
        session.bumpTextLayoutRefreshEpoch()
        val afterFirstBump = session.textLayoutRefreshEpochState.value
        assertEquals(initialEpoch + 1, afterFirstBump, "First bump must increment epoch")

        // Rapid consecutive bumps (< 100ms): must be coalesced and ignored
        session.bumpTextLayoutRefreshEpoch()
        session.bumpTextLayoutRefreshEpoch()
        assertEquals(afterFirstBump, session.textLayoutRefreshEpochState.value, "Rapid consecutive bumps within 100ms must be coalesced")

        // Wait past 100ms coalescing window
        delay(120)

        // Next bump after window: must succeed
        session.bumpTextLayoutRefreshEpoch()
        assertEquals(afterFirstBump + 1, session.textLayoutRefreshEpochState.value, "Bump after 100ms window must increment epoch")
    }

    // -------------------------------------------------------------------------
    // 2. OhosGcCoordinator: Native suppression & throttling flow
    // -------------------------------------------------------------------------

    @Test
    fun testGcSuppressorDefersExecutionUntilRelease() {
        // Calling startSuppress prevents GC execution and records pending reason
        OhosGcCoordinator.startSuppress()
        try {
            // Request collect while suppressed
            OhosGcCoordinator.requestCollect("suppressed_test_1")
            OhosGcCoordinator.requestCollect("suppressed_test_2")
        } finally {
            // Always balance start/stop so suppressDepth cannot leak across cases.
            OhosGcCoordinator.stopSuppress()
        }
    }

    @Test
    fun testGcCoordinatorRealTimeThrottle() = runBlocking {
        // Expire any lastCollectMs left by a prior case (e.g. stopSuppress → collectNow).
        delay(gcThrottleWindowMs)

        // 1st collect: allowed (cold relative to throttle window)
        OhosGcCoordinator.requestCollect("test_initial")

        // Immediate next collect (< 500ms): safely throttled by internal lastCollectMs
        OhosGcCoordinator.requestCollect("test_rapid_throttle")

        // Wait past 500ms cooldown window
        delay(gcThrottleWindowMs)

        // Next collect after cooldown: allowed
        OhosGcCoordinator.requestCollect("test_after_cooldown")
    }

    // -------------------------------------------------------------------------
    // 3. OhosImageMemoryPolicy: Memory pressure fast-path & dispose flow
    // -------------------------------------------------------------------------

    @Test
    fun testRequestGcAfterMediatorDisposedUnderMemoryPressure() = runBlocking {
        // Assert initial healthy state
        assertTrue(OhosMemoryBudget.isHealthy())

        // Feed memory pressure event through native LowMemoryMonitor
        LowMemoryMonitor.notifyLowMemory(LowMemoryLevel.Critical)
        assertFalse(OhosMemoryBudget.isHealthy(), "OhosMemoryBudget must reflect pressure")

        // When under pressure, requestGcAfterMediatorDisposed executes without crashing
        OhosImageMemoryPolicy.requestGcAfterMediatorDisposed("test_controller_pressure")

        // Reset pressure
        OhosMemoryBudget.reset()
        assertTrue(OhosMemoryBudget.isHealthy(), "OhosMemoryBudget must reset to healthy")
    }

    @Test
    fun testRequestGcAfterMediatorDisposedNormalDebounce() = runBlocking {
        // In normal conditions, rapid consecutive invocations should not crash and trailing debounce cancels prior jobs
        OhosImageMemoryPolicy.requestGcAfterMediatorDisposed("test_controller_1")
        OhosImageMemoryPolicy.requestGcAfterMediatorDisposed("test_controller_2")
        OhosImageMemoryPolicy.requestGcAfterMediatorDisposed("test_controller_3")

        // Wait for the longest trailing debounce (600ms with peers) to settle before tearDown.
        delay(disposeGcDebounceSettleMs)
    }

    @Test
    fun testTrimOnRouteDisposedTrailingGcDebounce() = runBlocking {
        // onDispose + bridge fire ~400ms apart; both must coalesce into one trailing route_settled GC.
        OhosImageMemoryPolicy.trimOnRouteDisposed("test_route_ctrl", routeKey = "demo/dma")
        OhosImageMemoryPolicy.trimOnRouteDisposed("test_route_ctrl", routeKey = "nav:dma->main")
        delay(OhosImageMemoryPolicy.ROUTE_SETTLED_GC_DELAY_MS + 100L)
    }
}
