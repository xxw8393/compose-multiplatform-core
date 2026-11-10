/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.scene.Scene

/**
 * Scene metadata contract between the split-mode scene implementation (HarmonyOS source
 * set) and its commonMain readers ([androidx.navigation3.ui.NavDisplay] root insets,
 * page-DPI two-pane skip).
 *
 * A two-pane scene writes [SPLIT_PANE_ROOT_INSETS_KEY] into its [Scene.metadata] when its
 * content should be measured against extended (split-pane) root insets, and
 * [SPLIT_PANES_VISIBLE_KEY] when both panes are visible.
 */
internal const val SPLIT_PANE_ROOT_INSETS_KEY: String = "androidx.navigation3.splitmode.RootInsets"
internal const val SPLIT_PANES_VISIBLE_KEY: String = "androidx.navigation3.splitmode.TwoPaneVisible"

/** True when the scene opts into extended (split-pane) root insets. */
internal val Scene<*>.usesSplitPaneRootInsets: Boolean
    get() = metadata[SPLIT_PANE_ROOT_INSETS_KEY] == true

/** True when the scene reports both split panes visible. */
internal val Scene<*>.showsSplitPanes: Boolean
    get() = metadata[SPLIT_PANES_VISIBLE_KEY] == true
