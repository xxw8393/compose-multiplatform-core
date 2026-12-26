/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OhosMemoryArchitectureTest {

    @Test
    fun coordinatorRunsPhasesInStrictOrderAndIsIdempotent() {
        val log = mutableListOf<String>()
        val coordinator = OhosDisposableCoordinator()

        coordinator.register(TeardownOrder.RELEASE_NATIVE_HANDLES, "native") { log.add("phase4") }
        coordinator.register(TeardownOrder.UNREGISTER_REGISTRIES, "registry") { log.add("phase3") }
        coordinator.register(TeardownOrder.CLOSE_RENDER_AND_GPU, "render") { log.add("phase2") }
        coordinator.register(TeardownOrder.STOP_INPUT_AND_CALLBACKS, "input") { log.add("phase1") }

        coordinator.dispose()
        coordinator.dispose()

        assertTrue(coordinator.isDisposingOrDisposed)
        assertEquals(listOf("phase1", "phase2", "phase3", "phase4"), log)
    }

    @Test
    fun coordinatorIsolatesErrorsAndContinuesRemainingPhases() {
        val log = mutableListOf<String>()
        val errors = mutableListOf<Pair<TeardownOrder, String>>()
        val coordinator = OhosDisposableCoordinator { phase, name, _ ->
            errors.add(phase to name)
        }

        coordinator.register(TeardownOrder.CLOSE_RENDER_AND_GPU, "boom") {
            throw IllegalStateException("simulated failure")
        }
        coordinator.register(TeardownOrder.UNREGISTER_REGISTRIES, "cleanup") {
            log.add("unregistered")
        }

        coordinator.dispose()

        assertEquals(listOf(TeardownOrder.CLOSE_RENDER_AND_GPU to "boom"), errors)
        assertEquals(listOf("unregistered"), log)
    }

    @Test
    fun memoryPolicyMatrixCoversAllOrthogonalStates() {
        assertEquals(
            OhosMemoryAction.NONE,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.VISIBLE, OhosMemoryLevel.NORMAL)
        )
        assertEquals(
            OhosMemoryAction.TRIM_BACKGROUND_TAIL,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.VISIBLE, OhosMemoryLevel.LOW)
        )
        assertEquals(
            OhosMemoryAction.SOFT_RECLAIM_REBUILDABLE,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.VISIBLE, OhosMemoryLevel.CRITICAL)
        )
        assertEquals(
            OhosMemoryAction.TRIM_BACKGROUND_TAIL,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.HIDDEN, OhosMemoryLevel.NORMAL)
        )
        assertEquals(
            OhosMemoryAction.SOFT_RECLAIM_REBUILDABLE,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.HIDDEN, OhosMemoryLevel.MODERATE)
        )
        assertEquals(
            OhosMemoryAction.AGGRESSIVE_RECLAIM,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.HIDDEN, OhosMemoryLevel.CRITICAL)
        )
        assertEquals(
            OhosMemoryAction.FULL_TEARDOWN,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.DISPOSING, OhosMemoryLevel.NORMAL)
        )
        assertEquals(
            OhosMemoryAction.NONE,
            OhosMemoryPolicyEngine.decide(OhosLifecycleAxis.DISPOSED, OhosMemoryLevel.CRITICAL)
        )
    }
}
