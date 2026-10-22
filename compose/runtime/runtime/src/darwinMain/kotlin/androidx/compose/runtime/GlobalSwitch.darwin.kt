/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.runtime

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.OsFamily
import kotlin.native.Platform

@OptIn(ExperimentalNativeApi::class)
public actual val CurrentPlatform: PlatformType =
    when (Platform.osFamily) {
        OsFamily.IOS -> PlatformType.IOS
        OsFamily.MACOSX -> PlatformType.MACOS
        else -> PlatformType.UNKNOWN
    }
