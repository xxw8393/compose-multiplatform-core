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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.coroutines.CoroutineContext

/**
 * Binds a page-scoped [CoroutineScope] to [OhosDisposableScope] so async decodes, animations,
 * and listeners are automatically cancelled when the page enters DISPOSING (#14).
 */
internal fun OhosDisposableScope.createScopedCoroutineScope(
    parentContext: CoroutineContext,
    name: String = "pageCoroutineScope"
): CoroutineScope {
    val scope = CoroutineScope(parentContext + SupervisorJob())
    register(TeardownOrder.STOP_INPUT_AND_CALLBACKS, name) {
        scope.cancel()
    }
    return scope
}

/**
 * Default limits for SubcomposeLayout / Lazy reuse pool trimming (#12)
 * and SaveableStateHolder orphan key pruning (#13).
 */
internal object OhosReusePoolPolicy {
    const val DEFAULT_MAX_REUSABLE_SLOTS_VISIBLE: Int = 8
    const val DEFAULT_MAX_REUSABLE_SLOTS_HIDDEN: Int = 2

    fun maxSlotsFor(action: OhosMemoryAction): Int = when (action) {
        OhosMemoryAction.NONE -> DEFAULT_MAX_REUSABLE_SLOTS_VISIBLE
        OhosMemoryAction.TRIM_BACKGROUND_TAIL,
        OhosMemoryAction.SOFT_RECLAIM_REBUILDABLE -> DEFAULT_MAX_REUSABLE_SLOTS_HIDDEN
        OhosMemoryAction.AGGRESSIVE_RECLAIM,
        OhosMemoryAction.FULL_TEARDOWN -> 0
    }
}
