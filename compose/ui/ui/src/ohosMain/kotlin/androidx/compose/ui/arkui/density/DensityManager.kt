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

package androidx.compose.ui.arkui.density

import androidx.compose.ui.arkui.messenger.MessengerOwner
import androidx.compose.ui.arkui.messenger.send

/**
 * Density Manager
 *
 * @author gavinbaoliu
 * @since 2025/3/27
 */
internal class DensityManager(
    messengerOwner: MessengerOwner
) : MessengerOwner by messengerOwner {

    private var cachedDensity: Float? = null
    private var cachedFontScale: Float? = null
    private var cachedFontWeightScale: Float? = null
    private var cachedBoldTextEnabled: Boolean? = null
    private var cachedColorMode: Int? = null

    fun getDensity(): Float {
        cachedDensity?.let { return it }
        val result = messenger.send(SEND_GET_DENSITY)
        if (result == null) {
            androidx.compose.ui.graphics.kLog.e("DensityManager:getDensity failed to invoke getDensity().")
            return 1f
        }
        val density = result.toFloatOrNull()
        if (density == null) {
            androidx.compose.ui.graphics.kLog.e("DensityManager:getDensity failed to parse density: $result")
            return 1f
        }
        cachedDensity = density
        return density
    }

    fun getFontScale(): Float {
        cachedFontScale?.let { return it }
        val result = messenger.send(SEND_GET_FONT_SCALE)
        if (result == null) {
            return 1f
        }
        val fontScale = result.toFloatOrNull() ?: 1f
        androidx.compose.ui.graphics.kLog.d("FONT DensityManager:getFontScale result=$result, fontScale=$fontScale")
        cachedFontScale = fontScale
        return fontScale
    }

    fun getFontWeightScale(): Float {
        cachedFontWeightScale?.let { return it }
        val result = messenger.send(SEND_GET_FONT_WEIGHT_SCALE)
        if (result == null) {
            return 1f
        }
        val fontWeightScale = result.toFloatOrNull() ?: 1f
        androidx.compose.ui.graphics.kLog.d("FONT DensityManager:getFontWeightScale result=$result, fontWeightScale=$fontWeightScale")
        cachedFontWeightScale = fontWeightScale
        return fontWeightScale
    }

    fun getBoldTextEnabled(): Boolean {
        cachedBoldTextEnabled?.let { return it }
        val result = messenger.send(SEND_GET_BOLD_TEXT_ENABLED)
        if (result == null) {
            return false
        }
        val boldTextEnabled = result.toBooleanStrictOrNull() ?: false
        androidx.compose.ui.graphics.kLog.d("FONT DensityManager:getBoldTextEnabled result=$result, boldTextEnabled=$boldTextEnabled")
        cachedBoldTextEnabled = boldTextEnabled
        return boldTextEnabled
    }

    fun getColorMode(): Int {
        cachedColorMode?.let { return it }
        val result = messenger.send(SEND_GET_COLOR_MODE)
        if (result == null) {
            return OHOS_COLOR_MODE_UNRESOLVED
        }
        val colorMode = result.toIntOrNull() ?: OHOS_COLOR_MODE_UNRESOLVED
        androidx.compose.ui.graphics.kLog.d("FONT DensityManager:getColorMode result=$result, colorMode=$colorMode")
        cachedColorMode = colorMode
        return colorMode
    }

    fun invalidateColorModeCache() {
        cachedColorMode = null
    }

    fun resetCache() {
        androidx.compose.ui.graphics.kLog.d("FONT DensityManager:resetCache")
        cachedDensity = null
        cachedFontScale = null
        cachedFontWeightScale = null
        cachedBoldTextEnabled = null
        cachedColorMode = null
    }

    companion object {
        /** ArkTS [DensityManager.getColorMode]: NOT_SET or unresolved — use Skiko / host fallback. */
        internal const val OHOS_COLOR_MODE_UNRESOLVED = -1

        private const val SEND_GET_DENSITY = "compose.ui:Density.getDensity"
        private const val SEND_GET_FONT_SCALE = "compose.ui:Density.getFontScale"
        private const val SEND_GET_FONT_WEIGHT_SCALE = "compose.ui:Density.getFontWeightScale"
        private const val SEND_GET_BOLD_TEXT_ENABLED = "compose.ui:Density.getBoldTextEnabled"
        private const val SEND_GET_COLOR_MODE = "compose.ui:Density.getColorMode"
    }
}