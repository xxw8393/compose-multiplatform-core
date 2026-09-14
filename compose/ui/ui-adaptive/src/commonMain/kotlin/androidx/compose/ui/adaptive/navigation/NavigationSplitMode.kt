/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.runtime.Immutable

/**
 * Display mode of [NavigationSplitContainer].
 *
 * - [Stack]: single-pane mode. The content fills the whole container; the navigation pane is
 *   shown as an overlay only when [NavigationSplitState.isNavBarVisible] is true and is toggled
 *   by the application.
 * - [Split]: two-pane mode. The navigation pane and the content pane are placed side by side
 *   according to [NavBarPosition]; the divider between them is draggable to resize the
 *   navigation pane.
 * - [Auto]: automatically switches between [Stack] and [Split] based on the container width
 *   (default threshold is 600dp).
 */
@Immutable
enum class NavigationSplitMode {
    Stack,
    Split,
    Auto,
}
