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

/**
 * Orthogonal lifecycle axis derived from official Lifecycle / onShow / onHide / onDispose
 * events without modifying commonMain state machines.
 */
internal enum class OhosLifecycleAxis {
    VISIBLE,
    HIDDEN,
    DISPOSING,
    DISPOSED
}

/**
 * Orthogonal memory pressure axis mapped from OHOS onMemoryLevel signals.
 */
internal enum class OhosMemoryLevel {
    NORMAL,
    MODERATE,
    LOW,
    CRITICAL
}

/**
 * Unified reclaim action decided from (OhosLifecycleAxis, OhosMemoryLevel).
 */
internal enum class OhosMemoryAction {
    /** Keep active caches and image pixel pins intact. */
    NONE,

    /** Trim non-visible reuse pools and LRU tails only; keep current-screen textures. */
    TRIM_BACKGROUND_TAIL,

    /** Release rebuildable text/font temp caches and inactive image pixels. */
    SOFT_RECLAIM_REBUILDABLE,

    /** Aggressively release GPU rebuildable resources, DirectContext caches, and reuse pools. */
    AGGRESSIVE_RECLAIM,

    /** Ignore memory pressure and execute 4-phase idempotent teardown. */
    FULL_TEARDOWN
}

/**
 * Single decision entry point for OHOS memory policies (GPU trim, image policy, text cache,
 * and reuse pool trimming) so individual modules do not compete or over-reclaim.
 */
internal object OhosMemoryPolicyEngine {

    fun decide(lifecycle: OhosLifecycleAxis, level: OhosMemoryLevel): OhosMemoryAction =
        when (lifecycle) {
            OhosLifecycleAxis.DISPOSED -> OhosMemoryAction.NONE
            OhosLifecycleAxis.DISPOSING -> OhosMemoryAction.FULL_TEARDOWN
            OhosLifecycleAxis.VISIBLE -> when (level) {
                OhosMemoryLevel.NORMAL -> OhosMemoryAction.NONE
                OhosMemoryLevel.MODERATE,
                OhosMemoryLevel.LOW -> OhosMemoryAction.TRIM_BACKGROUND_TAIL
                OhosMemoryLevel.CRITICAL -> OhosMemoryAction.SOFT_RECLAIM_REBUILDABLE
            }
            OhosLifecycleAxis.HIDDEN -> when (level) {
                OhosMemoryLevel.NORMAL -> OhosMemoryAction.TRIM_BACKGROUND_TAIL
                OhosMemoryLevel.MODERATE,
                OhosMemoryLevel.LOW -> OhosMemoryAction.SOFT_RECLAIM_REBUILDABLE
                OhosMemoryLevel.CRITICAL -> OhosMemoryAction.AGGRESSIVE_RECLAIM
            }
        }
}
