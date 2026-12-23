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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Schedules post-transition memory trim after route signature changes are observed.
 * Invoked from [OhosRouteMemoryObserver] (always-on) — not gated on accessibility session.
 */
internal object OhosRouteMemorySemanticsBridge {
    private val lock = platformLockObject()
    private val pendingJobs = mutableMapOf<String, Job>()
    private val scope = CoroutineScope(SupervisorJob() + MainDispatcherFactory.getDispatcher())

    fun onRouteSignaturesChanged(
        controllerId: String,
        oldRouteSignatures: Set<String>,
        newRouteSignatures: Set<String>,
        reclaimLeavingRouteMemory: Boolean = true,
    ) {
        if (!OhosImageMemoryPolicy.proactiveReclaimActive()) return
        if (controllerId.isBlank()) return
        if (oldRouteSignatures.isEmpty()) return
        if (!OhosRouteSurfaceSignatures.hasRouteLeft(oldRouteSignatures, newRouteSignatures)) return
        if (oldRouteSignatures == newRouteSignatures) return
        val from = oldRouteSignatures.sorted().joinToString("|")
        val to = newRouteSignatures.sorted().joinToString("|")
        // Soft settle (L2 keep_gen + dma + disposed evict) is the default for leave — does not
        // bump @gen / reshape text. Heavy text/Skia only when Back *and*
        // [OhosImageMemoryPolicy.heavyTrimOnRouteLeaveEnabled].
        val heavyOnBack = reclaimLeavingRouteMemory
        synchronized(lock) {
            pendingJobs.remove(controllerId)?.cancel()
            pendingJobs[controllerId] = scope.launch {
                delay(OhosImageMemoryPolicy.NAV_TRANSITION_TRIM_DELAY_MS)
                androidx.compose.ui.arkui.BasicArkUIViewController
                    .reapOrphanControllersWithoutSurface(
                        excludeControllerId = controllerId,
                        minAgeMs = OhosImageMemoryPolicy.NAV_TRANSITION_TRIM_DELAY_MS,
                    )
                if (heavyOnBack) {
                    composeMemoryReclaimLog { "autoTrimOnRouteChange heavy(back) controllerId=$controllerId from=$from to=$to" }
                    OhosImageMemoryPolicy.trimOnRouteDisposed(
                        controllerId = controllerId,
                        routeKey = "nav:$from->$to",
                    )
                } else {
                    val mode = if (heavyOnBack) "soft(back)" else "soft(forward)"
                    composeMemoryReclaimLog {
                        "autoTrimOnRouteChange $mode controllerId=$controllerId from=$from to=$to"
                    }
                    OhosImageMemoryPolicy.trimOnNavTransitionSettled(
                        controllerId = controllerId,
                        fromRoute = from,
                        toRoute = to,
                    )
                }
                synchronized(lock) {
                    pendingJobs.remove(controllerId)
                }
            }
        }
    }

    fun cancelPending(controllerId: String) {
        synchronized(lock) {
            pendingJobs.remove(controllerId)?.cancel()
        }
    }
}
