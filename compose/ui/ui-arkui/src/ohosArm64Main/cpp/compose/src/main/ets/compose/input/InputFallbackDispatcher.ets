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
import { deviceInfo } from '@kit.BasicServicesKit';
import { ArkUIViewController, InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { tryBuildComposePinchDispatchPayload } from './PinchEventBridge';
import { dispatchAxisToCompose as dispatchAxisToComposeV12 } from './AxisEventBridge';

/** Aligned with C++ `OHOS_KEY_EVENT_MODIFIER_KEY_STATES_API_MIN`. */
const NATIVE_KEY_MODIFIER_API_MIN = 20;

/**
 * Fusion (backendId=1) always uses ArkTS onKeyEvent.
 * Skia (backendId=0) on API < 20 cannot safely read modifier keys from Native XComponent;
 * route via ArkTS getModifierKeyState instead.
 * Skia on API >= 20 uses xcomponent_render OnKeyEventCB to avoid duplicate dispatch.
 */
function shouldForwardKeyViaArkTs(backendId: number): boolean {
  if (backendId === 1) {
    return true;
  }
  return backendId === 0 && deviceInfo.sdkApiVersion < NATIVE_KEY_MODIFIER_API_MIN;
}

export interface KeyFallbackEventLike {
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
}

interface ArkUIKeyEventLike extends KeyFallbackEventLike {
  /** ArkUI KeyEvent.getModifierKeyState (API 13+): 'Ctrl' | 'Shift' | 'Alt'. */
  getModifierKeyState?: (keys: Array<string>) => boolean;
}

export interface AxisFallbackEventLike {
  horizontalAxis?: number;
  axisHorizontal?: number;
  scrollDeltaX?: number;
  deltaX?: number;
  verticalAxis?: number;
  axisVertical?: number;
  scrollDeltaY?: number;
  deltaY?: number;
  x?: number;
  windowX?: number;
  localX?: number;
  y?: number;
  windowY?: number;
  localY?: number;
  ctrlKey?: boolean;
  controlKey?: boolean;
  shiftKey?: boolean;
  altKey?: boolean;
  getModifierKeyState?: (keys: Array<string>) => boolean;
}

interface AxisModifierFlags {
  ctrl: boolean;
  shift: boolean;
  alt: boolean;
}

interface TouchScrollFallbackPayload {
  type: number;
  timestamp: number;
  x: number;
  y: number;
  localX: number;
  localY: number;
  scrollDeltaX: number;
  scrollDeltaY: number;
  deltaX: number;
  deltaY: number;
  ctrlKey: boolean;
  shiftKey: boolean;
  altKey: boolean;
}

function keyEventActionToNativeAction(event: object): number {
  const e = event as KeyFallbackEventLike;
  const raw = e.action ?? e.type;
  if (typeof raw === "number") {
    if (raw === 0 || raw === 1) return raw;
    if (raw === 2) return 0;
    if (raw === 3) return 1;
    return 0;
  }
  if (typeof raw === "string") {
    const upper = raw.toUpperCase();
    if (upper.includes("DOWN")) return 0;
    if (upper.includes("UP")) return 1;
  }
  return 0;
}

function keyEventModifierBits(event: object): number {
  const e = event as ArkUIKeyEventLike;
  if (e.getModifierKeyState !== undefined) {
    let bits = 0;
    if (e.getModifierKeyState(['Ctrl'])) {
      bits |= 1;
    }
    if (e.getModifierKeyState(['Shift'])) {
      bits |= 2;
    }
    if (e.getModifierKeyState(['Alt'])) {
      bits |= 4;
    }
    return bits;
  }
  let bits = 0;
  if (e.ctrlKey === true || e.controlKey === true || e.isCtrlPressed === true) {
    bits |= 1;
  }
  if (e.shiftKey === true || e.isShiftPressed === true) {
    bits |= 2;
  }
  if (e.altKey === true || e.isAltPressed === true) {
    bits |= 4;
  }
  return bits;
}

/**
 * Forward a host-page onKeyEvent payload into Compose.
 * Fusion always; Skia only when API < 20 (native modifier API unavailable).
 */
export function forwardHostKeyEvent(
  controller: ArkUIViewController,
  event?: object,
): boolean {
  if (!event) {
    return false;
  }
  const ctrl = controller as InternalArkUIViewController;
  if (!shouldForwardKeyViaArkTs(ctrl.getRenderBackendId())) {
    return false;
  }
  return dispatchComposeKeyFromArkTs(ctrl, event);
}

export function dispatchComposeKeyFromArkTs(
  ctrl: InternalArkUIViewController,
  event: object,
): boolean {
  const e = event as KeyFallbackEventLike;
  const keyCode = typeof e.keyCode === "number" ? e.keyCode : -1;
  const nativeAction = keyEventActionToNativeAction(event);
  const modifierKeyStates = keyEventModifierBits(event);
  return ctrl.dispatchComposeKeyEvent(keyCode, nativeAction, modifierKeyStates);
}

function axisEventModifierFlags(event: object): AxisModifierFlags {
  const e = event as AxisFallbackEventLike;
  if (e.getModifierKeyState !== undefined) {
    const flags: AxisModifierFlags = {
      ctrl: e.getModifierKeyState(['Ctrl']),
      shift: e.getModifierKeyState(['Shift']),
      alt: e.getModifierKeyState(['Alt']),
    };
    return flags;
  }
  const flags: AxisModifierFlags = {
    ctrl: e.ctrlKey === true || e.controlKey === true,
    shift: e.shiftKey === true,
    alt: e.altKey === true,
  };
  return flags;
}

/**
 * Routes axis events: trackpad pinch → synthetic two-finger touch; otherwise the Compose axis contract.
 */
export function dispatchAxisToCompose(
  ctrl: InternalArkUIViewController,
  event: object,
): boolean {
  const pinchPayload = tryBuildComposePinchDispatchPayload(event);
  if (pinchPayload !== null) {
    return ctrl.dispatchComposePinchEvent(pinchPayload);
  }
  return dispatchAxisToComposeV12(ctrl, event);
}

export function dispatchAxisAsTouchFallback(
  ctrl: InternalArkUIViewController,
  event: object,
): boolean {
  const e = event as AxisFallbackEventLike;
  const sx = Number(e.horizontalAxis ?? e.axisHorizontal ?? e.scrollDeltaX ?? e.deltaX ?? 0);
  const sy = Number(e.verticalAxis ?? e.axisVertical ?? e.scrollDeltaY ?? e.deltaY ?? 0);
  if (sx === 0 && sy === 0) return false;
  const x = Number(e.x ?? e.windowX ?? e.localX ?? 0);
  const y = Number(e.y ?? e.windowY ?? e.localY ?? 0);
  const mods = axisEventModifierFlags(event);
  const nano = Date.now() * 1_000_000;
  const payload: TouchScrollFallbackPayload = {
    type: 2,
    timestamp: nano,
    x: x,
    y: y,
    localX: x,
    localY: y,
    scrollDeltaX: sx,
    scrollDeltaY: sy,
    deltaX: sx,
    deltaY: sy,
    ctrlKey: mods.ctrl,
    shiftKey: mods.shift,
    altKey: mods.alt,
  };
  return ctrl.dispatchTouchEvent(payload, true);
}
