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

import kotlin.native.concurrent.ThreadLocal

/**
 * Last active LTPO controller id on the UI thread (Kotlin/Native [ThreadLocal]).
 *
 * Updated by [OhosLtpoSyncReportingScope] enter/exit hooks — not [kotlinx.coroutines.ThreadContextElement]
 * (unavailable / unsuitable on K/N OHOS). Persists after [OhosLtpoSyncReportingScope.withContext] pop so
 * [LtpoControllerRegistry] fallback works between frame pulses when the sync stack is empty.
 */
@ThreadLocal
private var ltpoActiveControllerId: String? = null

/**
 * Installs §4.6 Hybrid routing on OHOS (idempotent).
 */
internal fun installOhosLtpoHybridRouting() {
    if (OhosLtpoReportingRouter.registryFallbackProvider != null) {
        return
    }
    OhosLtpoSyncReportingScope.onEnterSyncScope = { ctx ->
        ltpoActiveControllerId = ctx.controllerId
    }
    OhosLtpoSyncReportingScope.onExitSyncScope = { ctx ->
        ltpoActiveControllerId = OhosLtpoSyncReportingScope.peek()?.controllerId ?: ctx.controllerId
    }
    OhosLtpoReportingRouter.registryFallbackProvider = {
        val controllerId = ltpoActiveControllerId
        if (controllerId == null) {
            null
        } else {
            LtpoControllerRegistry.get(controllerId)
        }
    }
    OhosLtpoReportingRouter.routeMissLogger = {
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            androidx.compose.ui.graphics.kLog.d(
                "CMP_LTPO route miss controllerId=${ltpoActiveControllerId ?: "null"}"
            )
        }
    }
}
