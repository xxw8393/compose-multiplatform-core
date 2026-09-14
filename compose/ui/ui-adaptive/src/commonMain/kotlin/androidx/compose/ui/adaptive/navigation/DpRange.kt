/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A closed interval [min, max] in the Dp dimension, used to constrain the navigation bar width.
 *
 * Invalid input (min < 0 or max < min) is normalized to safe values at runtime.
 */
@Immutable
data class DpRange(
    val min: Dp,
    val max: Dp,
) {
    init {
        // Defensive checks are performed at runtime; please pass valid values when constructing.
    }

    /** Coerces [value] into the [min, max] range. */
    fun coerceIn(value: Dp): Dp {
        val safeMin = if (min < 0.dp) 0.dp else min
        val safeMax = if (max < safeMin) safeMin else max
        return value.coerceIn(safeMin, safeMax)
    }

    companion object {
        /** Default navigation bar width range (240dp - 432dp). */
        val Default: DpRange = DpRange(min = 240.dp, max = 432.dp)
    }
}
