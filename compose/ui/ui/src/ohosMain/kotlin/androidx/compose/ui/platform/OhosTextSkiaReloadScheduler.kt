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
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.kLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Deferred reload after text / Skia glyph caches were reclaimed (Route, LowMemory, opt-in Hide).
 *
 * Pair with [androidx.compose.ui.res.OhosSessionBoundImageReloadScheduler]:
 * - Image: session `@gen` / EGL drift → async bitmap reload
 * - Text/Skia: layout/font/process-wide purge → deferred resolver refresh + invalidate
 *
 * Reclaim may be aggressive for RSS; reload stays off the Ability lifecycle / LowMemory callback
 * stack. Critical spreads work across frames with the GC suppressor.
 *
 * All **guard** delays are ≤ [MAX_GUARD_MS] (500) so resume hitch stays user-acceptable.
 */
internal object OhosTextSkiaReloadScheduler {
    enum class Severity {
        /** Route / Low: one deferred refreshTextLayout + invalidate. */
        Normal,

        /** Critical / process-wide Skia purge: staggered reload + GC suppressor. */
        Critical,
    }

    /** Hard cap for user-visible gate delays (Normal / Critical resume). */
    const val MAX_GUARD_MS: Long = 500L

    /** Ability foreground half-timeout is ~3s; Normal reload after this (≤ [MAX_GUARD_MS]). */
    const val NORMAL_GUARD_MS: Long = 300L

    /** Escape LowMemory callback / current frame when already visible. */
    const val CRITICAL_ACTIVE_GUARD_MS: Long = 64L

    /** After background Critical reclaim, clear the Ability foreground window first (≤ [MAX_GUARD_MS]). */
    const val CRITICAL_RESUME_GUARD_MS: Long = 500L

    private const val CRITICAL_PRE_INVALIDATE_YIELD_MS: Long = 32L
    private const val CRITICAL_BETWEEN_CONTROLLERS_MS: Long = 48L
    /** GC suppress window after invalidate; not a content gate (still ≤ [MAX_GUARD_MS]). */
    private const val CRITICAL_GC_SUPPRESS_SETTLE_MS: Long = 300L

    private val lock = platformLockObject()
    private var dirtyEpoch: Int = 0
    private var appliedEpoch: Int = 0
    private var lastReason: String = ""
    private var pendingSeverity: Severity = Severity.Normal
    private var resumeGuard: Boolean = false
    private val pendingControllers = LinkedHashSet<String>()
    private var reloadJob: Job? = null

    private val scope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + MainDispatcherFactory.getDispatcher())
    }

    /** Record that text/Skia content caches were cleared and need a deferred UI reload. */
    fun markAfterCacheReclaim(
        reason: String,
        controllerId: String? = null,
        severity: Severity = Severity.Normal,
    ) {
        val scheduleNow = synchronized(lock) {
            dirtyEpoch++
            lastReason = reason
            // Critical wins over Normal if both happen in the same reclaim window.
            if (severity == Severity.Critical || pendingSeverity != Severity.Critical) {
                pendingSeverity = severity
            }
            if (!controllerId.isNullOrBlank()) {
                pendingControllers.add(controllerId)
            }
            composeMemoryReclaimLog {
                "TextSkiaReload mark reason=$reason severity=$severity epoch=$dirtyEpoch " +
                "pending=${pendingControllers.size}"
            }
            BasicArkUIViewController.getActiveControllerCount() > 0
        }
        if (scheduleNow) {
            schedule(fromPageShow = false)
        }
    }

    /**
     * Called from [androidx.compose.ui.window.ComposeArkUIViewContainer.onPageShow].
     * Uses the Critical resume guard so Ability foreground can finish first.
     */
    fun onPageShow(controllerId: String) {
        val needs = synchronized(lock) {
            val dirty = dirtyEpoch != appliedEpoch
            if (dirty) {
                pendingControllers.add(controllerId)
                resumeGuard = true
            }
            dirty || pendingControllers.contains(controllerId)
        }
        if (!needs) return
        schedule(fromPageShow = true)
    }

    fun removeController(controllerId: String) {
        synchronized(lock) {
            pendingControllers.remove(controllerId)
        }
    }

    private fun schedule(fromPageShow: Boolean) {
        synchronized(lock) {
            if (fromPageShow) resumeGuard = true
            if (reloadJob?.isActive == true) return
            val epochAtSchedule = dirtyEpoch
            val guardMs = guardMsLocked()
            val sev = pendingSeverity
            reloadJob = scope.launch {
                delay(guardMs)
                flush(epochAtSchedule, sev, guardMs)
            }
        }
    }

    private fun guardMsLocked(): Long {
        return when (pendingSeverity) {
            Severity.Normal -> NORMAL_GUARD_MS.coerceAtMost(MAX_GUARD_MS)
            Severity.Critical ->
                if (resumeGuard) {
                    CRITICAL_RESUME_GUARD_MS.coerceAtMost(MAX_GUARD_MS)
                } else {
                    CRITICAL_ACTIVE_GUARD_MS.coerceAtMost(MAX_GUARD_MS)
                }
        }
    }

    private data class FlushPlan(
        val targets: List<String>,
        val reason: String,
        val severity: Severity,
        val epochApplied: Int,
    )

    private suspend fun flush(epochAtSchedule: Int, sevAtSchedule: Severity, guardMs: Long) {
        val plan = synchronized(lock) {
            if (dirtyEpoch == appliedEpoch && pendingControllers.isEmpty()) {
                reloadJob = null
                resumeGuard = false
                return
            }
            val targets = pendingControllers.toList()
            pendingControllers.clear()
            val reason = lastReason
            val sev =
                if (pendingSeverity == Severity.Critical) Severity.Critical else sevAtSchedule
            appliedEpoch = dirtyEpoch
            val epochApplied = appliedEpoch
            pendingSeverity = Severity.Normal
            resumeGuard = false
            reloadJob = null
            FlushPlan(targets, reason, sev, epochApplied)
        }
        val resolvedTargets =
            if (plan.targets.isEmpty()) {
                OhosSkiaDirectContextRegistry.registeredControllerIds()
            } else {
                plan.targets
            }
        composeMemoryReclaimLog {
            "TextSkiaReload flush reason=${plan.reason} severity=${plan.severity} " +
                "epoch=$epochAtSchedule→${plan.epochApplied} " +
                "targets=${resolvedTargets.size} guardMs=$guardMs"
        }
        var first = true
        var reloadedActive = 0
        for (id in resolvedTargets) {
            val controller = BasicArkUIViewController.getController(id)
            if (controller == null || !controller.isActive()) {
                // Keep pending for onPageShow / next active mark. Do NOT bump dirtyEpoch or
                // reschedule here — that caused a 64ms Critical flush storm while instances
                // stayed hidden (hide_skia → flush → inactive → dirty++ → schedule → …).
                synchronized(lock) {
                    pendingControllers.add(id)
                    if (plan.severity == Severity.Critical) {
                        pendingSeverity = Severity.Critical
                    }
                }
                continue
            }
            if (!first && plan.severity == Severity.Critical) {
                delay(CRITICAL_BETWEEN_CONTROLLERS_MS)
            }
            first = false
            runCatching {
                reloadOne(controller, plan.severity)
                reloadedActive++
            }.onFailure {
                kLog.w("OhosComposeMemory:", "TextSkiaReload failed id=$id: ${it.message}")
            }
        }
        val stillPending = synchronized(lock) {
            // Only chain another flush when a newer mark arrived during this flush.
            // Inactive leftovers stay in pendingControllers until onPageShow.
            pendingControllers.isNotEmpty() && dirtyEpoch != appliedEpoch
        }
        if (stillPending) {
            schedule(fromPageShow = false)
        } else if (reloadedActive == 0) {
            composeMemoryReclaimLog {
                "TextSkiaReload defer reason=${plan.reason} pendingInactive=" +
                    synchronized(lock) { pendingControllers.size }
            }
        }
    }

    private suspend fun reloadOne(controller: BasicArkUIViewController, sev: Severity) {
        when (sev) {
            Severity.Normal -> {
                controller.refreshTextLayoutAfterSkiaSessionChange()
                controller.invalidate()
            }
            Severity.Critical -> {
                // Split the resolver refresh from the tree invalidate across frames so the Critical
                // refill does not land as one multi-second main-thread block (LIFECYCLE_TIMEOUT).
                controller.startSoftRebuildGcSuppress()
                try {
                    controller.refreshTextLayoutAfterSkiaSessionChange()
                    delay(CRITICAL_PRE_INVALIDATE_YIELD_MS)
                    controller.invalidate()
                    delay(CRITICAL_GC_SUPPRESS_SETTLE_MS)
                } finally {
                    controller.stopSoftRebuildGcSuppress()
                }
            }
        }
    }
}
