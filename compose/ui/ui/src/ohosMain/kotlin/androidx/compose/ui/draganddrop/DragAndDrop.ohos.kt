/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.compose.ui.draganddrop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.kLog

// TODO https://youtrack.jetbrains.com/issue/COMPOSE-743/Implement-commonMain-Dragdrop-developed-in-AOSP

/**
 * Drag and drop transfer data for HarmonyOS platform.
 *
 * Stores text data that will be transferred during drag and drop operation.
 */
actual class DragAndDropTransferData(
    /**
     * Text content to be transferred.
     */
    val text: String? = null
)

/**
 * Drag and drop event for HarmonyOS platform.
 * Represents an event sent by the platform during a drag and drop operation.
 */
actual class DragAndDropEvent internal constructor(
   /**
     * JSON string containing event data (legacy format, for backward compatibility).
     */
    internal val eventDataJson: String? = null
) {
    /**
     * Extract text data from the event.
     * Returns null if no text data is available.
     */
    fun getTextData(): String? {
        if (eventDataJson == null) {
            kLog.d("DragAndDropEvent: getTextData: both dragEvent and eventDataJson are null, cannot extract text")
            return null
        }

        return try {
            // Parse JSON format from ETS layer: {"type": "enter"|"move"|"drop"|..., "position": {...}, "data": {"type": "text", "content": "..."}}
            // Look for "data": {"type": "text", "content": "..."}
            val dataMatch = Regex(""""data"\s*:\s*\{[^}]*"type"\s*:\s*"text"[^}]*"content"\s*:\s*"([^"]+)"""").find(eventDataJson)
            val result = dataMatch?.groupValues?.get(1)
            if (result == null) {
                // Try fallback: directly match "content": "..."
                val fallbackMatch = Regex(""""content"\s*:\s*"([^"]+)"""").find(eventDataJson)
                val fallbackResult = fallbackMatch?.groupValues?.get(1)
                if (fallbackResult != null) {
                    return fallbackResult
                }
            }
            result
        } catch (e: Exception) {
            kLog.e("DragAndDropEvent: getTextData: error parsing JSON: ${e.message}")
            e.printStackTrace()
            null
        }
    }

    /**
     * Get position from the event.
     */
    fun getPosition(): Offset? {
        if (eventDataJson == null) {
            kLog.d("DragAndDropEvent: getPosition: both dragEvent and eventDataJson are null, returning null")
            return null
        }

        return try {
            // Simple JSON parsing using regex
            // Look for "position": {"x": number, "y": number}
            val positionMatch = Regex(""""position"\s*:\s*\{[^}]*"x"\s*:\s*([0-9.]+)[^}]*"y"\s*:\s*([0-9.]+)""").find(eventDataJson)
            if (positionMatch != null && positionMatch.groupValues.size >= 3) {
                val x = positionMatch.groupValues[1].toFloatOrNull() ?: 0f
                val y = positionMatch.groupValues[2].toFloatOrNull() ?: 0f
                Offset(x, y)
            } else {
                // Try alternative patterns
                val altMatch1 = Regex(""""x"\s*:\s*([0-9.]+)""").find(eventDataJson)
                val altMatch2 = Regex(""""y"\s*:\s*([0-9.]+)""").find(eventDataJson)
                if (altMatch1 != null && altMatch2 != null) {
                    val x = altMatch1.groupValues[1].toFloatOrNull() ?: 0f
                    val y = altMatch2.groupValues[1].toFloatOrNull() ?: 0f
                    Offset(x, y)
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            kLog.e("DragAndDropEvent: getPosition: error parsing JSON: ${e.message}")
            e.printStackTrace()
            null
        }
    }
}

/**
 * Returns the position of this [DragAndDropEvent] relative to the root Compose View in the
 * layout hierarchy.
 */
internal actual val DragAndDropEvent.positionInRoot: Offset
    get() = getPosition() ?: Offset.Zero
