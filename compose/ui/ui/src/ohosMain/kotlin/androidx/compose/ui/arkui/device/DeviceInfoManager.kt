/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui.device

import androidx.annotation.MainThread
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.arkui.messenger.Messenger

public class DeviceInfoManager internal constructor(
    private val messenger: Messenger
) {
    @MainThread
    public fun getDeviceType(): String {
        return try {
            messenger.send("compose.device:getDeviceType", "") ?: "unknown"
        } catch (_: Exception) {
            "unknown"
        }
    }
}

public val LocalDeviceInfoManager = staticCompositionLocalOf<DeviceInfoManager> {
    error("DeviceInfoManager not provided.")
}
