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
package androidx.compose.ui.input.key

/** Converts ArkUI key fields into the Compose representation used by the focused scene. */
internal fun ohosNativeKeyParamsToComposeKeyEvent(
    keyCode: Long,
    nativeAction: Int,
    modifierKeyStates: ULong,
): KeyEvent {
    val type =
        when (nativeAction) {
            0 -> KeyEventType.KeyDown
            1 -> KeyEventType.KeyUp
            else -> KeyEventType.Unknown
        }
    val ctrl = (modifierKeyStates and 1uL) != 0uL
    val shift = (modifierKeyStates and 2uL) != 0uL
    val alt = (modifierKeyStates and 4uL) != 0uL
    return KeyEvent(
        key = ohosNativeKeyCodeToComposeKey(keyCode),
        type = type,
        codePoint = ohosNativeKeyCodeToCodePoint(keyCode, shift, ctrl),
        isCtrlPressed = ctrl,
        isMetaPressed = false,
        isAltPressed = alt,
        isShiftPressed = shift,
        nativeEvent = null,
    )
}

/** Returns the printable UTF-16 code point represented by an ArkUI hardware key. */
internal fun ohosNativeKeyCodeToCodePoint(rawKeyCode: Long, shift: Boolean, ctrl: Boolean): Int {
    if (ctrl) return 0
    return when (rawKeyCode) {
        in 2017L..2042L -> (rawKeyCode - 2017L + if (shift) 65L else 97L).toInt()
        in 29L..54L -> (rawKeyCode - 29L + if (shift) 65L else 97L).toInt()
        in 2000L..2009L -> (rawKeyCode - 2000L + 48L).toInt()
        in 7L..16L -> (rawKeyCode - 7L + 48L).toInt()
        in 2103L..2112L -> (rawKeyCode - 2103L + 48L).toInt()
        in 144L..153L -> (rawKeyCode - 144L + 48L).toInt()
        2050L,
        62L -> 32
        2044L -> if (shift) 62 else 46
        2043L -> if (shift) 60 else 44
        else -> 0
    }
}

/** Normalizes ArkUI and Android-compatible key codes to Compose [Key] values. */
internal fun ohosNativeKeyCodeToComposeKey(rawKeyCode: Long): Key =
    when (rawKeyCode) {
        -1L -> Key.Unknown
        1L,
        3L -> Key.Home
        2L,
        4L -> Key.Back
        2049L,
        61L,
        9L -> Key.Tab
        2050L,
        62L -> Key.Spacebar
        2054L,
        66L -> Key.Enter
        2119L,
        160L -> Key.NumPadEnter
        2055L,
        67L -> Key.Backspace
        2071L,
        112L -> Key.Delete
        2070L,
        111L -> Key.Escape
        2012L,
        19L -> Key.DirectionUp
        2013L,
        20L -> Key.DirectionDown
        2014L,
        21L -> Key.DirectionLeft
        2015L,
        22L -> Key.DirectionRight
        2016L,
        23L -> Key.DirectionCenter
        2068L,
        92L -> Key.PageUp
        2069L,
        93L -> Key.PageDown
        2081L,
        122L -> Key.MoveHome
        2082L,
        123L -> Key.MoveEnd
        2083L,
        124L -> Key.Insert
        2072L,
        113L -> Key.CtrlLeft
        2073L,
        114L -> Key.CtrlRight
        2047L,
        59L -> Key.ShiftLeft
        2048L,
        60L -> Key.ShiftRight
        2074L,
        115L -> Key.CapsLock
        2075L,
        116L -> Key.ScrollLock
        2102L,
        143L -> Key.NumLock
        2045L,
        57L -> Key.AltLeft
        2046L,
        58L -> Key.AltRight
        2076L,
        117L -> Key.MetaLeft
        2077L,
        118L -> Key.MetaRight
        81L,
        2066L -> Key.Plus
        69L,
        173L,
        2057L -> Key.Minus
        70L,
        2058L -> Key.Equals
        2043L,
        55L -> Key.Comma
        2044L,
        56L -> Key.Period
        2056L,
        68L -> Key.Grave
        2059L,
        71L -> Key.LeftBracket
        2060L,
        72L -> Key.RightBracket
        2061L,
        73L -> Key.Backslash
        2062L,
        74L -> Key.Semicolon
        2063L,
        75L -> Key.Apostrophe
        2064L,
        76L -> Key.Slash
        157L,
        2116L -> Key.NumPadAdd
        156L,
        2115L -> Key.NumPadSubtract
        154L,
        2113L -> Key.NumPadDivide
        155L,
        2114L -> Key.NumPadMultiply
        158L,
        2117L -> Key.NumPadDot
        2067L -> Key.Menu
        in 2090L..2101L -> Key(rawKeyCode - 2090L + Key.F1.keyCode)
        in 131L..142L -> Key(rawKeyCode - 131L + Key.F1.keyCode)
        in 2103L..2112L -> Key(rawKeyCode - 2103L + Key.NumPad0.keyCode)
        in 144L..153L -> Key(rawKeyCode - 144L + Key.NumPad0.keyCode)
        in 2000L..2009L -> Key(rawKeyCode - 2000L + 48L)
        in 2017L..2042L -> Key(rawKeyCode - 2017L + 65L)
        in 29L..54L -> Key(rawKeyCode - 29L + 65L)
        in 7L..16L -> Key(rawKeyCode - 7L + 48L)
        else -> Key(rawKeyCode)
    }
