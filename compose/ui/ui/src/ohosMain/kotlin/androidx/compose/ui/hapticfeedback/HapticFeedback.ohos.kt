/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.hapticfeedback

import androidx.compose.ui.arkui.messenger.Messenger
import androidx.compose.ui.graphics.kLog

/**
 * HarmonyOS implementation of [HapticFeedback]
 *
 * Uses Messenger to send haptic feedback requests to ArkTS runtime,
 * which then calls @ohos.vibrator API to provide haptic feedback.
 *
 * Reference: iOS implementation in HapticFeedback.uikit.kt
 */
internal class HarmonyOSHapticFeedback(
    private val messenger: Messenger
) : HapticFeedback {

    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
        val messageType = hapticFeedbackType.toMessageType()
        try {
            val result = messenger.send(MESSAGE_TYPE_PERFORM, messageType)
            kLog.d("HarmonyOSHapticFeedback: messenger.send returned result=$result")
        } catch (e: Exception) {
            kLog.w("HarmonyOSHapticFeedback: messenger.send threw exception: ${e::class.simpleName}")
            e.printStackTrace()
        }
    }

    /**
     * Converts HapticFeedbackType to message type string for ArkTS side
     *
     * Mapping:
     * - Confirm/Reject → "confirm"/"reject" → VIBRATION_EFFECT_TYPE_HEAVY_CLICK
     * - ContextClick/LongPress → "medium" → VIBRATION_EFFECT_TYPE_MEDIUM_CLICK
     * - GestureEnd/VirtualKey/ToggleOn/ToggleOff → "light" → VIBRATION_EFFECT_TYPE_LIGHT_CLICK
     * - SegmentTick/TextHandleMove → "selection" → VIBRATION_EFFECT_TYPE_LIGHT_CLICK
     */
    private fun HapticFeedbackType.toMessageType(): String {
        return when (this) {
            HapticFeedbackType.Confirm -> MESSAGE_CONFIRM
            HapticFeedbackType.Reject -> MESSAGE_REJECT
            HapticFeedbackType.ContextClick,
            HapticFeedbackType.LongPress -> MESSAGE_MEDIUM
            HapticFeedbackType.GestureEnd,
            HapticFeedbackType.VirtualKey,
            HapticFeedbackType.ToggleOn,
            HapticFeedbackType.ToggleOff -> MESSAGE_LIGHT
            HapticFeedbackType.SegmentTick,
            HapticFeedbackType.TextHandleMove -> MESSAGE_SELECTION
            else -> MESSAGE_LIGHT // Default fallback
        }
    }

    companion object {
        const val MESSAGE_TYPE_PERFORM = "compose.ui.HapticFeedback:perform"
        const val MESSAGE_CONFIRM = "confirm"
        const val MESSAGE_REJECT = "reject"
        const val MESSAGE_MEDIUM = "medium"
        const val MESSAGE_LIGHT = "light"
        const val MESSAGE_SELECTION = "selection"
    }
}
