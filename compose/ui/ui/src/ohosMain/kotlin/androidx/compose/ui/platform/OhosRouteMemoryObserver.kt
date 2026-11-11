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

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.semantics.SemanticsOwner
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skiko.currentNanoTime

/**
 * Always-on route observer (independent of accessibility session).
 *
 * **Not** wired from per-node semantics callbacks — those fire O(n) times during large trees.
 * [onFrameTick] runs at most once per drawn frame from [androidx.compose.ui.scene.ComposeSceneMediator].
 */
internal object OhosRouteMemoryObserver {
    private const val OBSERVER_DEBOUNCE_MS: Long = 50L

    private class ControllerState {
        var pendingOwner: SemanticsOwner? = null
        var lastRouteSignatures: Set<String>? = null
        val routeNavigationTracker = OhosRouteNavigationTracker()
        val lastActivityNs = atomic(0L)
        val scanJob = atomic<Job?>(null)
    }

    private val lock = platformLockObject()
    private val states = mutableMapOf<String, ControllerState>()
    private val scope = CoroutineScope(SupervisorJob() + MainDispatcherFactory.getDispatcher())

    fun onFrameTick(controllerId: String, owner: SemanticsOwner?) {
        if (!OhosImageMemoryPolicy.proactiveReclaimActive()) return
        if (controllerId.isBlank() || owner == null) return

        val state = synchronized(lock) {
            states.getOrPut(controllerId) { ControllerState() }.also { it.pendingOwner = owner }
        }
        state.lastActivityNs.value = currentNanoTime()

        if (state.scanJob.value?.isActive == true) return

        state.scanJob.value = scope.launch {
            while (true) {
                delay(OBSERVER_DEBOUNCE_MS)
                val idleForMs = (currentNanoTime() - state.lastActivityNs.value) / 1_000_000L
                if (idleForMs < OBSERVER_DEBOUNCE_MS) continue

                val settledOwner = synchronized(lock) { state.pendingOwner } ?: return@launch
                processSettledSemantics(controllerId, state, settledOwner)
                state.scanJob.value = null
                return@launch
            }
        }
    }

    private fun processSettledSemantics(
        controllerId: String,
        state: ControllerState,
        owner: SemanticsOwner,
    ) {
        val newSignatures = OhosRouteSurfaceSignatures.fromSemanticsOwner(owner)
        val oldSignatures = synchronized(lock) {
            val previous = state.lastRouteSignatures
            state.lastRouteSignatures = newSignatures
            previous
        }
        if (oldSignatures == null) {
            state.routeNavigationTracker.seedIfEmpty(newSignatures)
            return
        }

        if (!OhosRouteSurfaceSignatures.hasRouteLeft(oldSignatures, newSignatures)) return

        val reclaimLeavingRoute = state.routeNavigationTracker.shouldReclaimLeavingRouteMemory(
            oldSignatures,
            newSignatures,
        )

        composeMemoryReclaimLog {
            "routeObserver controllerId=$controllerId from=$oldSignatures to=$newSignatures " +
            "removed=${oldSignatures - newSignatures} reclaimLeavingRoute=$reclaimLeavingRoute"
        }
        OhosRouteMemorySemanticsBridge.onRouteSignaturesChanged(
            controllerId = controllerId,
            oldRouteSignatures = oldSignatures,
            newRouteSignatures = newSignatures,
            reclaimLeavingRouteMemory = reclaimLeavingRoute,
        )
    }

    fun cancelPending(controllerId: String) {
        synchronized(lock) {
            states.remove(controllerId)?.scanJob?.value?.cancel()
        }
        OhosRouteMemorySemanticsBridge.cancelPending(controllerId)
    }
}
