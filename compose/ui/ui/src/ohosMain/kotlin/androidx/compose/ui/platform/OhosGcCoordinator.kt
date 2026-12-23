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

import androidx.compose.ui.graphics.kLog
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coordinates explicit Kotlin/Native GC requests so image-memory trimming never fires while a
 * gesture or page-show critical section is active.
 *
 * [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.internalStartGCSuppressor] /
 * `internalStopGCSuppressor` call [startSuppress] / [stopSuppress]. Explicit collectors should call
 * [requestCollect] instead of calling `GC.collect()` directly; a request made while suppressed is
 * deferred until the last suppressor is released.
 *
 * Throttle: at most one explicit collect per [MIN_GC_INTERVAL_MS]. Requests that arrive during the
 * cooldown are coalesced into a single pending reason and flushed when the interval elapses (then
 * re-checked in case another collect landed in between). If that flush fires while still
 * suppressed, [stopSuppress] drains the cooldown queue when the last layer is released.
 *
 * Note: reclaim entry points are framework-internal; they are intentionally **not** a public API.
 */
@OptIn(NativeRuntimeApi::class)
internal object OhosGcCoordinator {
    internal const val MIN_GC_INTERVAL_MS = 500L

    private const val TAG = "OhosGcCoordinator"

    private val orchestrator = OhosGcSuppressCooldownOrchestrator(MIN_GC_INTERVAL_MS)

    private val flushScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
    private var flushJob: Job? = null

    fun startSuppress() {
        orchestrator.startSuppress()
    }

    fun stopSuppress() {
        val nowMs = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
        applyDecisions(orchestrator.stopSuppress(nowMs))
    }

    fun requestCollect(reason: String) {
        val nowMs = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
        val newlySuppressed = booleanArrayOf(false)
        val decision = orchestrator.requestCollect(nowMs, reason, newlySuppressed)
        if (newlySuppressed[0]) {
            kLog.d(TAG, "GC deferred while suppressed: $reason")
        }
        applyDecision(decision, reason)
    }

    private fun applyDecisions(decisions: List<OhosGcCooldownDecision>) {
        for (decision in decisions) {
            applyDecision(decision, reason = null)
        }
    }

    private fun applyDecision(decision: OhosGcCooldownDecision?, reason: String?) {
        when (decision) {
            null -> Unit
            OhosGcCooldownDecision.RunNow -> {
                runCatching {
                    GC.collect()
                    kLog.d(TAG, "GC executed: ${reason ?: "cooldown flush"}")
                }
            }
            is OhosGcCooldownDecision.Defer -> {
                kLog.d(TAG, "GC deferred (throttled): ${reason ?: "cooldown flush"}")
                armCooldownFlush(decision.delayMs)
            }
        }
    }

    private fun armCooldownFlush(delayMs: Long) {
        flushJob?.cancel()
        flushJob =
            flushScope.launch {
                delay(delayMs)
                flushJob = null
                val nowMs = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
                // If still suppressed, pending stays in the orchestrator until stopSuppress drains
                // it.
                applyDecision(orchestrator.onCooldownTimer(nowMs), reason = null)
            }
    }
}
