/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.InternalComposeApi
import platform.ArkUI.OH_DisplayManager.DISPLAY_MANAGER_LANDSCAPE
import platform.ArkUI.OH_DisplayManager.DISPLAY_MANAGER_LANDSCAPE_INVERTED
import platform.ArkUI.OH_DisplayManager.DISPLAY_MANAGER_PORTRAIT
import platform.ArkUI.OH_DisplayManager.DISPLAY_MANAGER_PORTRAIT_INVERTED

/**
 * Wraps valid layout values for OHOS DISPLAY_ORIENTATION
 *
 * The Orientation of current display, see [Huawei Developer](https://developer.huawei.com/consumer/cn/doc/best-practices/bpta-matext-guide#section6795030182116)

 * - [Portrait] = [DISPLAY_MANAGER_PORTRAIT] = 0
 * - [PortraitUpsideDown] = [DISPLAY_MANAGER_PORTRAIT_INVERTED] = 2
 * - [LandscapeLeft] = [DISPLAY_MANAGER_LANDSCAPE] = 1
 * - [LandscapeRight] = [DISPLAY_MANAGER_LANDSCAPE_INVERTED] = 3
 */
@InternalComposeApi
@Immutable
enum class InterfaceOrientation(private val rawValue: UInt) {
    Portrait(DISPLAY_MANAGER_PORTRAIT),
    PortraitUpsideDown(DISPLAY_MANAGER_PORTRAIT_INVERTED),
    LandscapeLeft(DISPLAY_MANAGER_LANDSCAPE),
    LandscapeRight(DISPLAY_MANAGER_LANDSCAPE_INVERTED);

    companion object {

        fun getByRawValue(orientation: UInt): InterfaceOrientation? {
            return entries.firstOrNull {
                it.rawValue == orientation
            }
        }

    }
}
