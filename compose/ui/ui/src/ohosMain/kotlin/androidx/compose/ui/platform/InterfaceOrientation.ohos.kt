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
import androidx.compose.runtime.staticCompositionLocalOf
import platform.LocalizationKit.Resourcemanager.*

/**
 * InterfaceOrientation enum
 * HarmonyOS implementation: add rawValue to store the native HarmonyOS direction value
 */
@InternalComposeApi
@Immutable
enum class InterfaceOrientation(private val rawValue: ResourceManager_Direction) {
    Portrait(DIRECTION_VERTICAL),  // Portrait
    PortraitUpsideDown(DIRECTION_VERTICAL),  // Portrait upside down (may not be supported on HarmonyOS, use VERTICAL)
    LandscapeLeft(DIRECTION_HORIZONTAL),  // Landscape (left)
    LandscapeRight(DIRECTION_HORIZONTAL);  // Landscape (right)

    companion object {
        /**
         * Converts from native HarmonyOS direction value to InterfaceOrientation
         * HarmonyOS implementation: convert from ResourceManager_Direction to InterfaceOrientation
         */
        fun getByRawValue(orientation: ResourceManager_Direction): InterfaceOrientation? {
            return entries.firstOrNull {
                it.rawValue == orientation
            }
        }

        /**
         * Get InterfaceOrientation from ResourceManager_Configuration
         * Get the screen orientation from the system configuration's direction field
         */
        fun fromConfiguration(config: ResourceManager_Configuration): InterfaceOrientation? {
            return getByRawValue(config.direction)
        }

        /**
         * Get InterfaceOrientation from RotationChangeInfo.orientation (API 19+, 4 directions).
         * HarmonyOS: 0=竖屏, 1=反向横屏, 2=反向竖屏, 3=横屏.
         */
        fun fromRotation(orientation: Int): InterfaceOrientation? {
            return when (orientation) {
                0 -> Portrait
                1 -> LandscapeLeft   // 反向横屏
                2 -> PortraitUpsideDown  // 反向竖屏
                3 -> LandscapeRight  // 横屏
                else -> null
            }
        }
    }
}