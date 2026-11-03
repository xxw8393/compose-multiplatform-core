/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable

/** Whether a surrounding adaptive container requires this display to remain single-pane. */
@Composable
internal expect fun isNestedSplitModeSuppressed(): Boolean

/** Provides ForceSinglePane to nested NavDisplays so they do not double-split. */
@Composable
internal expect fun provideForceSinglePane(content: @Composable () -> Unit)
