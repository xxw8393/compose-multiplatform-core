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

package androidx.compose.foundation.layout

import kotlin.concurrent.Volatile

internal object OffsetLayoutOptimizations {
    /**
     * When true, Dp [OffsetNode] uses [placeWithLayer] instead of [place].
     * Tradeoff: ~N GfxLayer RSS for dense motion (e.g. BouncingBalls @1500).
     * Default false to match mainline Compose; enable from demo via [OffsetLayoutOptimizationsConfig].
     */
    @Volatile var enableDpOffsetPlaceWithLayer: Boolean = false
}

/**
 * Runtime toggle for Dp offset layout fast path (demo / dogfood / A/B only).
 *
 * Default is false to preserve mainline layer-creation behaviour. Stress demos such as
 * BouncingBalls may opt in for higher FPS at the cost of N× GfxLayer RSS on all render backends.
 */
object OffsetLayoutOptimizationsConfig {
    var enableDpOffsetPlaceWithLayer: Boolean
        get() = OffsetLayoutOptimizations.enableDpOffsetPlaceWithLayer
        set(value) {
            OffsetLayoutOptimizations.enableDpOffsetPlaceWithLayer = value
        }
}
