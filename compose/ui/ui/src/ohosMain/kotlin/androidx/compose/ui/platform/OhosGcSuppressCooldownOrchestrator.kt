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
 * Suppress depth + cooldown coalesce for [OhosGcCoordinator] (no coroutines / no GC).
 *
 * Controllable-clock tests drive [requestCollect] / [onCooldownTimer] / [stopSuppress] with an
 * explicit [nowMs]. The coordinator arms [OhosGcCooldownDecision.Defer] delays on the Main scope.
 */
internal class OhosGcSuppressCooldownOrchestrator(
    minIntervalMs: Long = OhosGcCoordinator.MIN_GC_INTERVAL_MS,
) {
    private var suppressDepth: Int = 0
    private var suppressPendingReason: String? = null
    private val cooldown = OhosGcCooldownPolicy(minIntervalMs)

    internal val suppressDepthForTest: Int
        get() = suppressDepth

    internal val cooldownPendingReason: String?
        get() = cooldown.pendingReason

    fun startSuppress() {
        suppressDepth++
    }

    /**
     * Drop one suppress layer. When depth reaches 0: drain any cooldown pending that a timer may
     * have failed to run while suppressed, then admit a request deferred during suppress.
     */
    fun stopSuppress(nowMs: Long): List<OhosGcCooldownDecision> {
        if (suppressDepth > 0) {
            suppressDepth--
        }
        if (suppressDepth != 0) return emptyList()
        val out = ArrayList<OhosGcCooldownDecision>(2)
        // Timer may have fired under suppress (job cleared, pending left). Drain first.
        cooldown.onFlush(nowMs)?.let { out.add(it) }
        val reason = suppressPendingReason
        suppressPendingReason = null
        if (reason != null) {
            out.add(cooldown.onRequest(nowMs, reason))
        }
        return out
    }

    /**
     * @return decision to run/defer, or null when absorbed into suppress (see [newlySuppressed]).
     * @param newlySuppressed out-flag: true when this call first recorded [suppressPendingReason].
     */
    fun requestCollect(
        nowMs: Long,
        reason: String,
        newlySuppressed: BooleanArray? = null,
    ): OhosGcCooldownDecision? {
        if (suppressDepth > 0) {
            val first = suppressPendingReason == null
            if (first) {
                suppressPendingReason = reason
            }
            newlySuppressed?.set(0, first)
            return null
        }
        newlySuppressed?.set(0, false)
        return cooldown.onRequest(nowMs, reason)
    }

    /**
     * Cooldown delay elapsed. Returns null when suppressed (caller must not drop [cooldown]
     * pending — [stopSuppress] will drain it) or when nothing was pending.
     */
    fun onCooldownTimer(nowMs: Long): OhosGcCooldownDecision? {
        if (suppressDepth > 0) return null
        return cooldown.onFlush(nowMs)
    }
}
