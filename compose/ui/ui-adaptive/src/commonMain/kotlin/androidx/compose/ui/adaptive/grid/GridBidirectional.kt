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
package androidx.compose.ui.adaptive.grid

import androidx.compose.ui.unit.Dp

/** Default column counts per tier: xs=2, sm=4, md=8, lg/xl/xxl=12. */
internal val API_20_DEFAULT_COLUMNS = intArrayOf(2, 4, 8, 12, 12, 12)

/** Default span per tier when unset. */
internal val DEFAULT_SPAN_VALUES = intArrayOf(1, 1, 1, 1, 1, 1)

/** Default offset/order per tier when unset. */
internal val DEFAULT_ZERO_VALUES = intArrayOf(0, 0, 0, 0, 0, 0)

/**
 * Bidirectional inheritance for six breakpoints.
 *
 * - Unset smaller tier → borrow nearest configured larger tier.
 * - Unset larger tier → inherit nearest configured smaller tier.
 * - Fully unset → [defaults] per index.
 */
internal fun resolveBidirectionalInt(
    defaults: IntArray,
    xs: Int? = null,
    sm: Int? = null,
    md: Int? = null,
    lg: Int? = null,
    xl: Int? = null,
    xxl: Int? = null,
): IntArray =
    resolveBidirectionalInt(
        defaults = defaults,
        values = arrayOf(xs, sm, md, lg, xl, xxl),
    )

internal fun resolveBidirectionalInt(
    defaults: IntArray,
    values: Array<Int?>,
): IntArray {
    require(defaults.size == GridBreakpoint.entries.size)
    require(values.size == GridBreakpoint.entries.size)
    val result = IntArray(GridBreakpoint.entries.size)
    for (i in result.indices) {
        result[i] =
            values[i]
                ?: borrowFromLargerBreakpoint(values, i)
                ?: borrowFromSmallerBreakpoint(values, i)
                ?: defaults[i]
    }
    return result
}

internal fun resolveBidirectionalDp(
    defaults: Array<Dp>,
    xs: Dp? = null,
    sm: Dp? = null,
    md: Dp? = null,
    lg: Dp? = null,
    xl: Dp? = null,
    xxl: Dp? = null,
): Array<Dp> =
    resolveBidirectionalDp(
        defaults = defaults,
        values = arrayOf(xs, sm, md, lg, xl, xxl),
    )

internal fun resolveBidirectionalDp(
    defaults: Array<Dp>,
    values: Array<Dp?>,
): Array<Dp> {
    require(defaults.size == GridBreakpoint.entries.size)
    require(values.size == GridBreakpoint.entries.size)
    val result = Array(GridBreakpoint.entries.size) { defaults[it] }
    for (i in result.indices) {
        result[i] =
            values[i]
                ?: borrowFromLargerBreakpoint(values, i)
                ?: borrowFromSmallerBreakpoint(values, i)
                ?: defaults[i]
    }
    return result
}

private fun <T> borrowFromLargerBreakpoint(values: Array<T?>, index: Int): T? {
    for (j in index + 1 until values.size) {
        val value = values[j]
        if (value != null) return value
    }
    return null
}

private fun <T> borrowFromSmallerBreakpoint(values: Array<T?>, index: Int): T? {
    for (j in index - 1 downTo 0) {
        val value = values[j]
        if (value != null) return value
    }
    return null
}

/** Column width: (availableWidth × span / totalColumns) + (span − 1) × gutter. */
internal fun proportionalSpanWidth(
    availableWidth: Int,
    span: Int,
    totalColumns: Int,
    gutterPx: Int,
): Int {
    if (totalColumns <= 0 || span <= 0) return 0
    val guttersInItem = (span - 1).coerceAtLeast(0) * gutterPx
    return ((availableWidth * span) / totalColumns + guttersInItem).coerceAtLeast(0)
}

/** Returns sanitized ascending thresholds or [fallback] when invalid. */
internal fun sanitizeGridThresholds(
    thresholds: List<Float>,
    fallback: List<Float>,
): List<Float> {
    val effective = thresholds.take(GridBreakpoint.entries.size - 1)
    if (effective.isEmpty()) return fallback
    if (effective.any { it <= 0f }) return fallback
    for (i in 1 until effective.size) {
        if (effective[i] <= effective[i - 1]) return fallback
    }
    return effective
}
