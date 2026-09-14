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
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isShiftPressed as pointerShiftPressed
import androidx.compose.ui.napi.JsEnv
import kotlin.math.abs
import org.jetbrains.skiko.currentNanoTime
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valuetype

/**
 * NAPI JSON field readers for multi-device input (mouse, wheel/axis, pinch) from ArkTS bridges.
 */
internal object OhosNapiMultiDeviceInputReader {
    private var nestedScrollWheelSeq: Long = 0

    internal fun nextNestedScrollWheelSeq(): Long = ++nestedScrollWheelSeq

    /** If true, invert vertical scroll delta at the mediator (single knob for OH vs Desktop convention). */
    private const val INVERT_SCROLL_DELTA_Y: Boolean = false

    fun readOptionalDouble(root: napi_value, name: String): Double? {
        val prop = JsEnv.getNamedProperty(root, name) ?: return null
        return if (JsEnv.isNumber(prop)) JsEnv.getValueDouble(prop) else null
    }

    fun readOptionalInt32(root: napi_value, name: String): Int? {
        val prop = JsEnv.getNamedProperty(root, name) ?: return null
        return if (JsEnv.isNumber(prop)) JsEnv.getValueInt32(prop, 0) else null
    }

    fun readMouseEventTimeMillis(root: napi_value): Long {
        val prop = JsEnv.getNamedProperty(root, "timestamp")
        val nanoTime = if (prop != null && JsEnv.isNumber(prop)) {
            JsEnv.getValueInt64(prop, currentNanoTime())
        } else {
            currentNanoTime()
        }
        return (nanoTime / 1E6).toLong()
    }

    fun composeBitToPointerButton(bit: Int): PointerButton? = when (bit) {
        1 -> PointerButton.Primary
        2 -> PointerButton.Secondary
        4 -> PointerButton.Tertiary
        8 -> PointerButton.Back
        16 -> PointerButton.Forward
        else -> null
    }

    fun readScrollAxisX(root: napi_value): Double {
        readOptionalDouble(root, "scrollDeltaX")?.let { return it }
        readOptionalDouble(root, "wheelDeltaX")?.let { return it }
        readOptionalDouble(root, "deltaX")?.let { return it }
        readOptionalDouble(root, "scrollX")?.let { return it }
        return 0.0
    }

    fun readScrollAxisY(root: napi_value): Double {
        readOptionalDouble(root, "scrollDeltaY")?.let { return it }
        readOptionalDouble(root, "wheelDeltaY")?.let { return it }
        readOptionalDouble(root, "deltaY")?.let { return it }
        readOptionalDouble(root, "scrollY")?.let { return it }
        return 0.0
    }

    /**
     * Reads wheel/axis deltas and maps to pixel [Offset].
     *
     * When [keyboardModifiers] is provided and Shift is held, vertical wheel motion is remapped
     * to horizontal scroll (MOUSE-08b), matching Web [ComposeWindow.w3c] wheel handling.
     */
    fun readScrollDeltaPixels(
        root: napi_value,
        density: Float,
        keyboardModifiers: PointerKeyboardModifiers? = null,
    ): Offset {
        val sxRaw = readScrollAxisX(root)
        val syRaw0 = readScrollAxisY(root)
        val syRaw = if (INVERT_SCROLL_DELTA_Y) -syRaw0 else syRaw0
        if (sxRaw == 0.0 && syRaw == 0.0) {
            return Offset.Zero
        }
        val shiftPressed = keyboardModifiers?.pointerShiftPressed == true
        val (mappedX, mappedY) = remapScrollAxesForShiftWheel(sxRaw, syRaw, shiftPressed)
        return Offset((mappedX * density).toFloat(), (mappedY * density).toFloat())
    }

    /** Shift+wheel: route dominant vertical notch to X; native X (e.g. trackpad) wins. */
    internal fun remapScrollAxesForShiftWheel(
        sxRaw: Double,
        syRaw: Double,
        shiftPressed: Boolean,
    ): Pair<Double, Double> {
        val horizontalRaw = when {
            abs(sxRaw) >= abs(syRaw) -> sxRaw
            shiftPressed -> syRaw
            else -> 0.0
        }
        val verticalRaw = if (horizontalRaw == 0.0) syRaw else 0.0
        return horizontalRaw to verticalRaw
    }

    fun readFallbackPositionPixels(root: napi_value, density: Float): Offset? {
        val x = readOptionalDouble(root, "x") ?: readOptionalDouble(root, "localX")
        val y = readOptionalDouble(root, "y") ?: readOptionalDouble(root, "localY")
        if (x == null || y == null) return null
        return Offset((x * density).toFloat(), (y * density).toFloat())
    }

    fun readBooleanProp(root: napi_value, name: String): Boolean {
        val prop = JsEnv.getNamedProperty(root, name) ?: return false
        return when (JsEnv.getType(prop) ?: return false) {
            napi_valuetype.napi_boolean -> JsEnv.getValueBool(prop) ?: false
            napi_valuetype.napi_number -> JsEnv.getValueInt32(prop, 0) != 0
            else -> false
        }
    }

    fun readKeyboardModifiers(root: napi_value): PointerKeyboardModifiers =
        PointerKeyboardModifiers(
            isCtrlPressed = readBooleanProp(root, "ctrlKey") || readBooleanProp(root, "control"),
            isMetaPressed = readBooleanProp(root, "metaKey"),
            isAltPressed = readBooleanProp(root, "altKey"),
            isShiftPressed = readBooleanProp(root, "shiftKey"),
        )

    fun pickChangedButton(changed: List<ComposeScenePointer>, type: PointerEventType): PointerButton? {
        if (changed.size != 1) return null
        val p = changed.first()
        if (p.type == PointerType.Mouse && (type == PointerEventType.Press || type == PointerEventType.Release)) {
            return PointerButton.Primary
        }
        return null
    }

    fun parsePointerType(event: napi_value, default: PointerType): PointerType {
        val prop = JsEnv.getNamedProperty(event, "pointerType")
            ?: JsEnv.getNamedProperty(event, "sourceTool")
            ?: return default
        if (JsEnv.getType(prop) == napi_valuetype.napi_string) {
            when (JsEnv.getValueStringUtf8(prop)?.lowercase()) {
                "mouse" -> return PointerType.Mouse
                "pen", "stylus" -> return PointerType.Stylus
                "touch" -> return PointerType.Touch
            }
        }
        if (JsEnv.isNumber(prop)) {
            return when (JsEnv.getValueInt32(prop, -1)) {
                1 -> PointerType.Mouse
                2 -> PointerType.Stylus
                0 -> PointerType.Touch
                else -> default
            }
        }
        return default
    }

    fun readPressure(event: napi_value, default: Float): Float {
        val prop = JsEnv.getNamedProperty(event, "force")
            ?: JsEnv.getNamedProperty(event, "pressure")
        val v = prop?.let { if (JsEnv.isNumber(it)) JsEnv.getValueDouble(it)?.toFloat() else null }
        return v ?: default
    }
}
