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
        kLog.i(
            "MEMPROBE:",
            "routeSigChanged controllerId=$controllerId heavyOnBack=$reclaimLeavingRouteMemory " +
                "old=${oldRouteSignatures.sorted()} new=${newRouteSignatures.sorted()}",
        ) // MEMPROBE(remove)
        if (!OhosImageMemoryPolicy.proactiveReclaimActive()) return
        if (controllerId.isBlank()) return
        if (oldRouteSignatures.isEmpty()) return
        if (!OhosRouteSurfaceSignatures.hasRouteLeft(oldRouteSignatures, newRouteSignatures)) return
        if (oldRouteSignatures == newRouteSignatures) return
        val from = oldRouteSignatures.sorted().joinToString("|")
        val to = newRouteSignatures.sorted().joinToString("|")
        // Soft settle (L2 keep_gen + dma) is safe on forward — does not bump @gen.
        // Heavy trim (text/Skia) only on back so newly visible forward screens are not reshaped.
        val heavyOnBack = reclaimLeavingRouteMemory
        if (!heavyOnBack) {
            composeMemoryReclaimLog { "autoTrimOnRouteChange soft(forward) controllerId=$controllerId from=$from to=$to" }
        }
        synchronized(lock) {
            pendingJobs.remove(controllerId)?.cancel()
            pendingJobs[controllerId] = scope.launch {
                delay(OhosImageMemoryPolicy.NAV_TRANSITION_TRIM_DELAY_MS)
                kLog.i(
                    "MEMPROBE:",
                    "routeTrimDelayFired controllerId=$controllerId heavyOnBack=$heavyOnBack from=$from to=$to",
                ) // MEMPROBE(remove)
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
