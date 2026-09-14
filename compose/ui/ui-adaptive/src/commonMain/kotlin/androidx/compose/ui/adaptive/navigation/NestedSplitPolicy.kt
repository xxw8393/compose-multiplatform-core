/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.navigation

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.ProvidableCompositionLocal

/**
 * Declares how nested split-capable navigation components should behave in the current subtree.
 */
public enum class NestedSplitPolicy {
    /**
     * Nested navigation components may use their own split behavior.
     */
    Allow,

    /**
     * Nested navigation components should render as a single pane because an outer container is
     * already responsible for the split layout.
     */
    ForceSinglePane,
}

/**
 * Policy used by outer adaptive containers to prevent nested navigation components from applying
 * another split layout in the same content area.
 */
public val LocalNestedSplitPolicy: ProvidableCompositionLocal<NestedSplitPolicy> =
    staticCompositionLocalOf { NestedSplitPolicy.Allow }
