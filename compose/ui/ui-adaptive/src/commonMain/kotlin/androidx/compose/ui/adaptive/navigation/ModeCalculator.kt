/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.ui.unit.Dp

/**
 * Mode resolution helper for [NavigationSplitContainer].
 *
 * For [NavigationSplitMode.Auto], resolves to [NavigationSplitMode.Split] when the container
 * width is at least [threshold], otherwise [NavigationSplitMode.Stack]. Explicit
 * [NavigationSplitMode.Stack] / [NavigationSplitMode.Split] values are passed through.
 */
internal object ModeCalculator {

    fun calculateActualMode(
        declared: NavigationSplitMode,
        containerWidth: Dp,
        threshold: Dp,
    ): NavigationSplitMode = when (declared) {
        NavigationSplitMode.Stack, NavigationSplitMode.Split -> declared
        NavigationSplitMode.Auto ->
            if (containerWidth >= threshold) NavigationSplitMode.Split
            else NavigationSplitMode.Stack
    }
}
