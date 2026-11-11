/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.compositionLocalOf

/**
 * True while composing inside an active split-mode [androidx.navigation3.splitmode.TwoPaneScene].
 *
 * Declared in commonMain because [TwoPaneScene] (the shared scene implementation) reads it;
 * the value is provided by the split-mode integration that drives the scene.
 */
internal val LocalIsInsideSplitMode = compositionLocalOf { false }
