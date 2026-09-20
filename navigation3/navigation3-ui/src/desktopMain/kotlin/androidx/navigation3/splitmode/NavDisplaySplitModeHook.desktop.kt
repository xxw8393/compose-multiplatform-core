/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/** Desktop uses the no-op pass-through hook. */
internal actual fun defaultNavDisplaySplitModeHook(): NavDisplaySplitModeHook =
    NoOpNavDisplaySplitModeHook
