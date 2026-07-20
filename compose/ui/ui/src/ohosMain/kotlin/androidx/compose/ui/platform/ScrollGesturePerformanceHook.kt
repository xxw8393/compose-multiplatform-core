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

import kotlin.concurrent.Volatile

/**
 * Entry points for [androidx.compose.foundation.gestures.ScrollableState] scroll blocks.
 * OHOS wires this from scene setup; other targets keep no-ops.
 *
 * @param scrollPriorityOrdinal [androidx.compose.foundation.MutatePriority.ordinal] of the
 *   [androidx.compose.foundation.gestures.ScrollableState.scroll] invocation (see foundation
 *   `DefaultScrollableState`). This module cannot depend on foundation types in `commonMain`;
 *   callers in `:compose:foundation` pass [androidx.compose.foundation.MutatePriority.ordinal].
 * @param blockKindOrdinal Refinement for [scrollPriorityOrdinal] (esp. [MutatePriority.Default]):
 *   see [BLOCK_KIND_UNSPECIFIED], [BLOCK_KIND_VELOCITY_FLING], [BLOCK_KIND_SEMANTICS_ANIMATED].
 *   Foundation sets this via coroutine context around fling vs semantics paths.
 */
object ScrollGesturePerformanceHook {
    /** Caller did not set [androidx.compose.foundation.gestures.ScrollGestureBlockKindContext]. */
    const val BLOCK_KIND_UNSPECIFIED = 0

    /** Inertial fling from [androidx.compose.foundation.gestures.ScrollingLogic.doFlingAnimation]. */
    const val BLOCK_KIND_VELOCITY_FLING = 1

    /** Semantics animated scroll ([androidx.compose.foundation.gestures.ScrollingLogic.semanticsScrollBy]). */
    const val BLOCK_KIND_SEMANTICS_ANIMATED = 2

    @Volatile
    var onGestureBlockEntered: (scrollPriorityOrdinal: Int, blockKindOrdinal: Int) -> Unit =
        { _, _ -> }

    @Volatile
    var onGestureBlockExited: (scrollPriorityOrdinal: Int, blockKindOrdinal: Int) -> Unit =
        { _, _ -> }
}
