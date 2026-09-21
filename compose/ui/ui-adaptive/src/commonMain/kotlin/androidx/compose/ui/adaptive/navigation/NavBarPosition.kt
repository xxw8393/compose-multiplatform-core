/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.runtime.Immutable

/**
 * Position of the navigation pane relative to the content pane in [NavigationSplitMode.Split].
 *
 * - [Start]: navigation pane is placed before the content (left in LTR, right in RTL).
 * - [End]: navigation pane is placed after the content (right in LTR, left in RTL).
 */
@Immutable
enum class NavBarPosition {
    Start,
    End,
}
