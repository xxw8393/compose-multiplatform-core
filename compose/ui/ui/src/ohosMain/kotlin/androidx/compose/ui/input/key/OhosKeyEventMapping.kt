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

/**
 * Maps OH_NativeXComponent key fields into a Compose [KeyEvent].
 *
 * [nativeAction] follows Android-style conventions used by OpenHarmony key APIs:
 * `0` = pressed (down), `1` = released (up).
 *
 * [modifierKeyStates] is the bitmask from `OH_NativeXComponent_GetKeyEventModifierKeyStates`
 * ([ArkUI_ModifierKeyName](https://docs.openharmony.cn/pages/v5.0/en/application-dev/reference/apis-arkui/capi-native-xcomponent-key-event-h.md)):
 * `ARKUI_MODIFIER_KEY_CTRL = 1 << 0`, `SHIFT = 1 << 1`, `ALT = 1 << 2`, `FN = 1 << 3`.
 *
 * **Key code normalization:** Native key codes may be Android `KEYCODE_*` or ArkUI `KEY_*`
 * (e.g. `KEY_C` = 2019, `KEY_CTRL_LEFT` = 2072). [Key] on OHOS uses ASCII for letters and
 * small constants for Tab, etc. Without mapping, `KEY_C` (2019) would not equal [Key.C] (67).
 * See [ohosAndroidKeyCodeToComposeKey].
 *
 * **Unicode for hardware typing:** [ohosNativeKeyCodeToCodePoint] fills [KeyEvent.utf16CodePoint]
 * so [androidx.compose.foundation.text.isTypedEvent] can insert text from a physical keyboard.
 * Soft keyboard still uses IME `insertText`.
 */
internal fun ohosNativeKeyParamsToComposeKeyEvent(
    keyCode: Long,
    nativeAction: Int,
    modifierKeyStates: ULong,
): KeyEvent {
    val type = when (nativeAction) {
        0 -> KeyEventType.KeyDown
        1 -> KeyEventType.KeyUp
        else -> KeyEventType.Unknown
    }
    val ctrl = (modifierKeyStates and 1uL) != 0uL
    val shift = (modifierKeyStates and 2uL) != 0uL
    val alt = (modifierKeyStates and 4uL) != 0uL
    val mappedKey = ohosAndroidKeyCodeToComposeKey(keyCode)
    return KeyEvent(
        key = mappedKey,
        type = type,
        codePoint = ohosNativeKeyCodeToCodePoint(keyCode, shift, ctrl),
        isCtrlPressed = ctrl,
        isMetaPressed = false,
        isAltPressed = alt,
        isShiftPressed = shift,
        nativeEvent = null,
    )
}

/**
 * Maps native key codes to a printable UTF-16 code point for hardware keyboard input.
 * Returns `0` for non-printable keys and when Ctrl would block [isTypedEvent].
 */
internal fun ohosNativeKeyCodeToCodePoint(
    rawKeyCode: Long,
    shift: Boolean,
    ctrl: Boolean,
): Int {
    if (ctrl) {
        return 0
    }
    return when (rawKeyCode) {
        in 2017L..2042L -> (rawKeyCode - 2017L + if (shift) 65L else 97L).toInt() // KEY_A..KEY_Z
        in 29L..54L -> (rawKeyCode - 29L + if (shift) 65L else 97L).toInt() // KEYCODE_A..Z
        in 2000L..2009L -> (rawKeyCode - 2000L + 48L).toInt() // KEY_0..KEY_9
        in 7L..16L -> (rawKeyCode - 7L + 48L).toInt() // KEYCODE_0..9
        in 2103L..2112L -> (rawKeyCode - 2103L + 48L).toInt() // KEY_NUMPAD_0..9
        in 144L..153L -> (rawKeyCode - 144L + 48L).toInt() // KEYCODE_NUMPAD_0..9
        2050L, 62L -> 32 // KEY_SPACE / KEYCODE_SPACE
        2044L -> if (shift) 62 else 46 // KEY_PERIOD / '.'
        2043L -> if (shift) 60 else 44 // KEY_COMMA / ','
        else -> 0
    }
}

/**
 * Converts native key codes (Android `KEYCODE_*` and/or ArkUI `KEY_*`) into [Key] values
 * consistent with [Key.Companion] on OHOS.
 */
internal fun ohosAndroidKeyCodeToComposeKey(rawKeyCode: Long): Key =
    when (rawKeyCode) {
        // ArkUI Input_KeyCode (oh_key_code.h); also accept Android KEYCODE_* where they differ.
        -1L -> Key.Unknown // KEYCODE_UNKNOWN
        1L, 3L -> Key.Home // KEYCODE_HOME / KEYCODE_HOME (Android)
        2L, 4L -> Key.Back // KEYCODE_BACK / KEYCODE_BACK (Android)
        2049L, 61L, 9L -> Key.Tab // KEY_TAB / KEYCODE_TAB
        2050L, 62L -> Key.Spacebar // KEY_SPACE / KEYCODE_SPACE
        2054L, 66L -> Key.Enter // KEY_ENTER / KEYCODE_ENTER
        2119L, 160L -> Key.NumPadEnter // KEY_NUMPAD_ENTER / KEYCODE_NUMPAD_ENTER
        2055L, 67L -> Key.Backspace // KEY_DEL / KEYCODE_DEL (backspace)
        2071L, 112L -> Key.Delete // KEY_FORWARD_DEL / KEYCODE_FORWARD_DEL
        2070L, 111L -> Key.Escape // KEY_ESCAPE / KEYCODE_ESCAPE
        2012L, 19L -> Key.DirectionUp // KEY_DPAD_UP
        2013L, 20L -> Key.DirectionDown
        2014L, 21L -> Key.DirectionLeft
        2015L, 22L -> Key.DirectionRight
        2016L, 23L -> Key.DirectionCenter // KEY_DPAD_CENTER / KEYCODE_DPAD_CENTER
        2068L, 92L -> Key.PageUp
        2069L, 93L -> Key.PageDown
        2081L, 122L -> Key.MoveHome
        2082L, 123L -> Key.MoveEnd
        2083L, 124L -> Key.Insert // KEY_INSERT / KEYCODE_INSERT
        2072L, 113L -> Key.CtrlLeft // KEY_CTRL_LEFT / KEYCODE_CTRL_LEFT
        2073L, 114L -> Key.CtrlRight // KEY_CTRL_RIGHT / KEYCODE_CTRL_RIGHT
        2047L, 59L -> Key.ShiftLeft // KEY_SHIFT_LEFT / KEYCODE_SHIFT_LEFT
        2048L, 60L -> Key.ShiftRight // KEY_SHIFT_RIGHT / KEYCODE_SHIFT_RIGHT
        2074L, 115L -> Key.CapsLock // KEY_CAPS_LOCK / KEYCODE_CAPS_LOCK
        2075L, 116L -> Key.ScrollLock // KEY_SCROLL_LOCK / KEYCODE_SCROLL_LOCK
        2102L, 143L -> Key.NumLock // KEY_NUM_LOCK / KEYCODE_NUM_LOCK
        2045L, 57L -> Key.AltLeft // KEY_ALT_LEFT / KEYCODE_ALT_LEFT
        2046L, 58L -> Key.AltRight // KEY_ALT_RIGHT / KEYCODE_ALT_RIGHT
        2076L, 117L -> Key.MetaLeft // KEY_META_LEFT / KEYCODE_META_LEFT (HarmonyOS LOGO)
        2077L, 118L -> Key.MetaRight // KEY_META_RIGHT / KEYCODE_META_RIGHT
        81L, 2066L -> Key.Plus // KEYCODE_PLUS / KEY_PLUS
        69L, 173L, 2057L -> Key.Minus // KEYCODE_MINUS / KEY_MINUS
        70L, 2058L -> Key.Equals // KEYCODE_EQUALS / KEY_EQUALS
        2043L, 55L -> Key.Comma // KEY_COMMA / KEYCODE_COMMA
        2044L, 56L -> Key.Period // KEY_PERIOD / KEYCODE_PERIOD
        2056L, 68L -> Key.Grave // KEY_GRAVE / KEYCODE_GRAVE
        2059L, 71L -> Key.LeftBracket // KEY_LEFT_BRACKET / KEYCODE_LEFT_BRACKET
        2060L, 72L -> Key.RightBracket // KEY_RIGHT_BRACKET / KEYCODE_RIGHT_BRACKET
        2061L, 73L -> Key.Backslash // KEY_BACKSLASH / KEYCODE_BACKSLASH
        2062L, 74L -> Key.Semicolon // KEY_SEMICOLON / KEYCODE_SEMICOLON
        2063L, 75L -> Key.Apostrophe // KEY_APOSTROPHE / KEYCODE_APOSTROPHE
        2064L, 76L -> Key.Slash // KEY_SLASH / KEYCODE_SLASH
        157L, 2116L -> Key.NumPadAdd // KEYCODE_NUMPAD_ADD / KEY_NUMPAD_ADD
        156L, 2115L -> Key.NumPadSubtract // KEYCODE_NUMPAD_SUBTRACT / KEY_NUMPAD_SUBTRACT
        154L, 2113L -> Key.NumPadDivide // KEYCODE_NUMPAD_DIVIDE / KEY_NUMPAD_DIVIDE
        155L, 2114L -> Key.NumPadMultiply // KEYCODE_NUMPAD_MULTIPLY / KEY_NUMPAD_MULTIPLY
        158L, 2117L -> Key.NumPadDot // KEYCODE_NUMPAD_DOT / KEY_NUMPAD_DOT
        2067L -> Key.Menu // KEYCODE_MENU
        in 2090L..2101L -> Key(rawKeyCode - 2090L + Key.F1.keyCode) // KEY_F1..KEY_F12
        in 131L..142L -> Key(rawKeyCode - 131L + Key.F1.keyCode) // KEYCODE_F1..KEYCODE_F12
        in 2103L..2112L -> Key(rawKeyCode - 2103L + Key.NumPad0.keyCode) // KEY_NUMPAD_0..9
        in 144L..153L -> Key(rawKeyCode - 144L + Key.NumPad0.keyCode) // KEYCODE_NUMPAD_0..9
        in 2000L..2009L -> Key(rawKeyCode - 2000L + 48L) // KEY_0..KEY_9
        in 2017L..2042L -> Key(rawKeyCode - 2017L + 65L) // KEY_A..KEY_Z
        in 29L..54L -> Key(rawKeyCode - 29L + 65L) // KEYCODE_A..Z
        in 7L..16L -> Key(rawKeyCode - 7L + 48L) // KEYCODE_0..9
        else -> Key(rawKeyCode)
    }
