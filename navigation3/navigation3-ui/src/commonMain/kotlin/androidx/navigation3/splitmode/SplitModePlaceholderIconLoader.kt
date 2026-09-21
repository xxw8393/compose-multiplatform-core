/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Renders the default split mode placeholder icon.
 *
 * On OHOS this loads the current application icon through [AppIconProvider].
 * Other platforms intentionally render nothing here.
 */
@Composable
internal expect fun SplitModePlaceholderIcon(modifier: Modifier = Modifier)
