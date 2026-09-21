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
/** Measures unconstrained horizontal tab row width for scrollability decisions. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp

/** Measures total horizontal tab row width without bar width cap to decide if scrolling is needed. */
@Composable
internal fun rememberHorizontalTabRowContentWidth(
    tabCount: Int,
    remeasureKey: Any?,
    measureTab: @Composable (index: Int) -> Unit,
): Dp {
    var widthPx by remember(tabCount, remeasureKey) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    Layout(
        content = {
            repeat(tabCount) { index ->
                measureTab(index)
            }
        },
        measurePolicy =
            object : MeasurePolicy {
                override fun MeasureScope.measure(
                    measurables: List<Measurable>,
                    constraints: Constraints,
                ) = layout(0, 0) {
                    val loose = Constraints(maxWidth = Constraints.Infinity)
                    widthPx = measurables.sumOf { it.measure(loose).width }
                }
            },
    )
    return with(density) { widthPx.toDp() }
}
