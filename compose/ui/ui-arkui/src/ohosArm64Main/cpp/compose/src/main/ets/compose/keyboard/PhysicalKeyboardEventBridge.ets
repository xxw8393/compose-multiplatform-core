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

import { InternalArkUIViewController } from 'libcompose_arkui_utils.so';

interface ArkUIKeyEventLike {
  keyCode?: number;
  action?: number | string;
  type?: number | string;
  ctrlKey?: boolean;
  controlKey?: boolean;
  isCtrlPressed?: boolean;
  shiftKey?: boolean;
  isShiftPressed?: boolean;
  altKey?: boolean;
  isAltPressed?: boolean;
  getModifierKeyState?: (keys: Array<string>) => boolean;
}

function keyEventActionToNativeAction(event: ArkUIKeyEventLike): number {
  const raw = event.action ?? event.type;
  if (typeof raw === 'number') {
    if (raw === 0 || raw === 1) return raw;
    if (raw === 2) return 0;
    if (raw === 3) return 1;
  }
  if (typeof raw === 'string') {
    const upper = raw.toUpperCase();
    if (upper.includes('DOWN')) return 0;
    if (upper.includes('UP')) return 1;
  }
  return -1;
}

function keyEventModifierBits(event: ArkUIKeyEventLike): number {
  if (event.getModifierKeyState !== undefined) {
    let bits = 0;
    if (event.getModifierKeyState(['Ctrl'])) bits |= 1;
    if (event.getModifierKeyState(['Shift'])) bits |= 2;
    if (event.getModifierKeyState(['Alt'])) bits |= 4;
    return bits;
  }
  let bits = 0;
  if (event.ctrlKey === true || event.controlKey === true || event.isCtrlPressed === true) bits |= 1;
  if (event.shiftKey === true || event.isShiftPressed === true) bits |= 2;
  if (event.altKey === true || event.isAltPressed === true) bits |= 4;
  return bits;
}

/** Routes an ArkUI key event returned by the IME into the focused Compose scene. */
export function dispatchFusionPhysicalKeyEvent(
  controller: InternalArkUIViewController,
  event: object,
): boolean {
  const keyEvent = event as ArkUIKeyEventLike;
  const keyCode = typeof keyEvent.keyCode === 'number' ? keyEvent.keyCode : -1;
  const nativeAction = keyEventActionToNativeAction(keyEvent);
  const modifierKeyStates = keyEventModifierBits(keyEvent);
  if (keyCode < 0 || nativeAction < 0) {
    return false;
  }
  return controller.dispatchComposeKeyEvent(keyCode, nativeAction, modifierKeyStates);
}
