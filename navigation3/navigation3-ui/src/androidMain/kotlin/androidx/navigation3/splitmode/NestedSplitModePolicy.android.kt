/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the
 * license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable

@Composable
internal actual fun isNestedSplitModeSuppressed(): Boolean = false

@Composable
internal actual fun provideForceSinglePane(content: @Composable () -> Unit) = content()
