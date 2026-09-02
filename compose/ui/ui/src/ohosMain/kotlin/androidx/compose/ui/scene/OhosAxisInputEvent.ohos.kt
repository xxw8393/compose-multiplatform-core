/*
 * Copyright 2026 Eazytec Co., Ltd.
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

package androidx.compose.ui.scene

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType

internal enum class OhosAxisAction(val nativeValue: Int) {
    None(0),
    Begin(1),
    Update(2),
    End(3),
    Cancel(4),
    Unknown(-1);

    companion object {
        fun fromNative(value: Int): OhosAxisAction =
            entries.firstOrNull { it.nativeValue == value } ?: Unknown
    }
}

internal data class OhosAxisDispatch(
    val eventType: PointerEventType,
    val scrollDelta: Offset = Offset.Zero,
    val panOffset: Offset = Offset.Zero,
)

/**
 * Resolves mouse wheel events to Scroll and continuous trackpad actions to the 1.12 Pan lifecycle.
 */
internal fun resolveOhosAxisDispatch(
    actionValue: Int,
    isMouseWheel: Boolean,
    delta: Offset,
): OhosAxisDispatch? {
    val action = OhosAxisAction.fromNative(actionValue)
    if (isMouseWheel || action == OhosAxisAction.None || action == OhosAxisAction.Unknown) {
        return if (delta == Offset.Zero) null
        else OhosAxisDispatch(eventType = PointerEventType.Scroll, scrollDelta = delta)
    }

    return when (action) {
        OhosAxisAction.Begin -> OhosAxisDispatch(eventType = PointerEventType.PanStart)
        OhosAxisAction.Update ->
            OhosAxisDispatch(eventType = PointerEventType.PanMove, panOffset = delta)
        OhosAxisAction.End -> OhosAxisDispatch(eventType = PointerEventType.PanEnd)
        OhosAxisAction.Cancel -> OhosAxisDispatch(eventType = PointerEventType.PanEnd)
        OhosAxisAction.None,
        OhosAxisAction.Unknown -> error("Handled above")
    }
}
