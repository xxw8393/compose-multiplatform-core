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

/**
 * Pure cooldown / coalesce policy for explicit GC requests.
 *
 * Requests inside [minIntervalMs] of the last run keep one pending reason and report the remaining
 * delay; [onFlush] re-admits that pending request and may defer again if still too soon.
 */
internal sealed class OhosGcCooldownDecision {
    object RunNow : OhosGcCooldownDecision()
    data class Defer(val delayMs: Long) : OhosGcCooldownDecision()
}

internal class OhosGcCooldownPolicy(
    private val minIntervalMs: Long = OhosGcCoordinator.MIN_GC_INTERVAL_MS,
) {
    var lastCollectMs: Long? = null
        private set
    var pendingReason: String? = null
        private set

    fun onRequest(nowMs: Long, reason: String): OhosGcCooldownDecision {
        val last = lastCollectMs
        if (last != null && nowMs - last < minIntervalMs) {
            if (pendingReason == null) {
                pendingReason = reason
            }
            return OhosGcCooldownDecision.Defer((last + minIntervalMs - nowMs).coerceAtLeast(0L))
        }
        pendingReason = null
        lastCollectMs = nowMs
        return OhosGcCooldownDecision.RunNow
    }

    /** Re-check coalesced pending; null when nothing was pending. */
    fun onFlush(nowMs: Long): OhosGcCooldownDecision? {
        val reason = pendingReason ?: return null
        pendingReason = null
        return onRequest(nowMs, reason)
    }
}
