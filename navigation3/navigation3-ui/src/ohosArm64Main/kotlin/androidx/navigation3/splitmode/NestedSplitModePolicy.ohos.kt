/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.adaptive.navigation.LocalNestedSplitPolicy
import androidx.compose.ui.adaptive.navigation.NestedSplitPolicy

@Composable
internal actual fun isNestedSplitModeSuppressed(): Boolean =
    LocalNestedSplitPolicy.current == NestedSplitPolicy.ForceSinglePane

@Composable
internal actual fun provideForceSinglePane(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalNestedSplitPolicy provides NestedSplitPolicy.ForceSinglePane) {
        content()
    }
}
