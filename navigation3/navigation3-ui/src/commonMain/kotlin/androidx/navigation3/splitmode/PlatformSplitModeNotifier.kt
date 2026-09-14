/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable

/**
 * Platform hook called inside [TwoPaneScene]'s composition when split mode is
 * actually rendering (TwoPane or DetailFullScreen layout).
 *
 * On HarmonyOS this notifies [ArkUIViewController] to disable overflow DPI scaling.
 * On other platforms this is a no-op.
 */
@Composable
internal expect fun NotifySplitModeActive()
