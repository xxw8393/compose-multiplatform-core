/*
 * Copyright 2026 Eazytec Co., Ltd.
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
package androidx.compose.ui.adaptive.breakpoint

/**
 * Shared width breakpoint thresholds (dp) for [BreakpointManager] naming tiers and grid six-tier layout.
 *
 * [BreakpointManager] uses xs…xl (five tiers). Grid adds [GRID_XXL_THRESHOLD_DP] as the sixth tier boundary.
 */
object AdaptiveBreakpointDefaults {
    /** Width (dp) at which [androidx.compose.ui.adaptive.grid.GridBreakpoint.XXL] starts. HarmonyOS API 20+: ≥ 1920vp. */
    const val GRID_XXL_THRESHOLD_DP = 1920f

    /**
     * Default right-edge thresholds for [androidx.compose.ui.adaptive.grid.GridBreakpoint]:
     * xs &lt; 320, sm &lt; 600, md &lt; 840, lg &lt; 1440, xl &lt; 1920, else xxl.
     */
    val GRID_WIDTH_THRESHOLDS: List<Float> =
        listOf(320f, 600f, 840f, 1440f, GRID_XXL_THRESHOLD_DP)
}
