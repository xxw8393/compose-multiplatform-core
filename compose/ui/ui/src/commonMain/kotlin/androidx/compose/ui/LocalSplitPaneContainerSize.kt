/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Provides the pixel size of the current split pane container (e.g., left/right pane in parallel vision).
 *
 * Used by Dialog and similar components to center within the current pane and constrain width,
 * rather than using the full screen window as the reference.
 *
 * Default is [IntSize.Zero], meaning not inside a split pane container (default full-screen behavior).
 * Injected by `TwoPaneLayout` via `onSizeChanged` when rendering left/right panes.
 */
public val LocalSplitPaneContainerSize = compositionLocalOf { IntSize.Zero }

/**
 * Provides the pixel offset of the current split pane container in window coordinates.
 *
 * Used with [LocalSplitPaneContainerSize] to calculate absolute position for Dialog centering
 * within the current pane, rather than centering relative to the screen origin.
 *
 * Default is [IntOffset.Zero], meaning not inside a split pane container (default behavior).
 * Injected by `TwoPaneLayout` via `onGloballyPositioned` when rendering left/right panes.
 */
public val LocalSplitPaneContainerOffset = compositionLocalOf { IntOffset.Zero }

/**
 * Provides the pixel size of the currently composed split pane content in window coordinates.
 *
 * Unlike [LocalSplitPaneContainerSize], which may point at the target pane used by dialogs,
 * this value always describes the pane that owns the current content subtree. Window inset
 * implementations can use it to translate full-window avoid areas into pane-local values.
 *
 * Default is [IntSize.Zero], meaning the current subtree is not inside a split pane.
 */
public val LocalSplitPaneContentSize = compositionLocalOf { IntSize.Zero }

/**
 * Provides the pixel offset of the currently composed split pane content in window coordinates.
 *
 * Used with [LocalSplitPaneContentSize] to calculate pane-local window insets for content rendered
 * inside a split pane. Default is [IntOffset.Zero].
 */
public val LocalSplitPaneContentOffset = compositionLocalOf { IntOffset.Zero }

/**
 * Indicates that the current subtree is the root container of a split-pane scene.
 *
 * Window inset implementations can use this to avoid applying left/right cutout insets to the
 * whole split container. Top/bottom cutouts still belong to the full split root, while side
 * cutout avoidance is applied inside each pane using [LocalSplitPaneContentSize] and
 * [LocalSplitPaneContentOffset].
 */
public val LocalSplitPaneRootInsets = compositionLocalOf { false }
