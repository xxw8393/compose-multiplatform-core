/*
 * Copyright 2020 The Android Open Source Project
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

package androidx.compose.foundation.gestures

import androidx.compose.ui.platform.ScrollGesturePerformanceHook
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Refines [ScrollGesturePerformanceHook] for [MutatePriority.Default] scroll blocks that would
 * otherwise be indistinguishable (e.g. velocity fling vs semantics animated scroll).
 */
internal enum class ScrollGestureBlockKind {
    Unspecified,
    VelocityFling,
    SemanticsAnimated,
}

internal class ScrollGestureBlockKindContext(
    val kind: ScrollGestureBlockKind,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ScrollGestureBlockKindContext>
}

internal suspend fun scrollGestureBlockKindOrdinalForPerformanceHook(): Int {
    return when (currentCoroutineContext()[ScrollGestureBlockKindContext]?.kind) {
        null, ScrollGestureBlockKind.Unspecified ->
            ScrollGesturePerformanceHook.BLOCK_KIND_UNSPECIFIED

        ScrollGestureBlockKind.VelocityFling ->
            ScrollGesturePerformanceHook.BLOCK_KIND_VELOCITY_FLING

        ScrollGestureBlockKind.SemanticsAnimated ->
            ScrollGesturePerformanceHook.BLOCK_KIND_SEMANTICS_ANIMATED
    }
}
