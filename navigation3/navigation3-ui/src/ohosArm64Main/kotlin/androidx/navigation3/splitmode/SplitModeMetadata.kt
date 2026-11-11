/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/** Metadata keys used by split mode for detail navigation compatibility. */
internal object SplitModeMetadata {
    internal const val NODE_ROLE: String = "splitModeNodeRole"
    internal const val DETAIL_NAVIGATION_MODE: String = "splitModeDetailNavigationMode"

    internal const val NODE_ROLE_DETAIL_ROOT: String = "detailRoot"
    internal const val NODE_ROLE_DETAIL_CHILD: String = "detailChild"

    internal const val DETAIL_MODE_REPLACE: String = "replace"
    internal const val DETAIL_MODE_STACK: String = "stack"
}
