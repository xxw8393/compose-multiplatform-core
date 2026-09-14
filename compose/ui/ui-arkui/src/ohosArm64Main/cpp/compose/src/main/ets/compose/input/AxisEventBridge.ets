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

interface AxisEventLike {
  action?: number;
  horizontalAxis?: number;
  axisHorizontal?: number;
  scrollDeltaX?: number;
  deltaX?: number;
  verticalAxis?: number;
  axisVertical?: number;
  scrollDeltaY?: number;
  deltaY?: number;
  axisPinch?: number | boolean;
  scrollStep?: number;
  timestamp?: number;
  x?: number;
  y?: number;
  windowX?: number;
  windowY?: number;
  localX?: number;
  localY?: number;
  source?: number;
  ctrlKey?: boolean;
  controlKey?: boolean;
  shiftKey?: boolean;
  altKey?: boolean;
  metaKey?: boolean;
  getHorizontalAxisValue?: () => number;
  getVerticalAxisValue?: () => number;
  getPinchAxisScaleValue?: () => number;
  getModifierKeyState?: (keys: Array<string>) => boolean;
}

interface ComposeAxisDispatchPayload {
  type: number;
  timestamp: number;
  isComposeAxisEvent: boolean;
  axisAction: number;
  axisHorizontal: number;
  axisVertical: number;
  isMouseWheel: boolean;
  scrollStep: number;
  x: number;
  y: number;
  localX: number;
  localY: number;
  source: number;
  ctrlKey: boolean;
  shiftKey: boolean;
  altKey: boolean;
  metaKey: boolean;
}

interface ModifierFlags {
  ctrl: boolean;
  shift: boolean;
  alt: boolean;
}

function readModifierFlags(event: AxisEventLike): ModifierFlags {
  if (event.getModifierKeyState !== undefined) {
    return {
      ctrl: event.getModifierKeyState(['Ctrl']),
      shift: event.getModifierKeyState(['Shift']),
      alt: event.getModifierKeyState(['Alt']),
    };
  }
  return {
    ctrl: event.ctrlKey === true || event.controlKey === true,
    shift: event.shiftKey === true,
    alt: event.altKey === true,
  };
}

/** Routes ArkUI AxisEvent through the existing NAPI touch payload boundary. */
export function dispatchAxisToCompose(
  controller: InternalArkUIViewController,
  event: object,
): boolean {
  const axisEvent = event as AxisEventLike;
  const horizontal = axisEvent.getHorizontalAxisValue !== undefined
    ? axisEvent.getHorizontalAxisValue()
    : Number(axisEvent.axisHorizontal ?? axisEvent.horizontalAxis ?? axisEvent.scrollDeltaX ?? axisEvent.deltaX ?? 0);
  const vertical = axisEvent.getVerticalAxisValue !== undefined
    ? axisEvent.getVerticalAxisValue()
    : Number(axisEvent.axisVertical ?? axisEvent.verticalAxis ?? axisEvent.scrollDeltaY ?? axisEvent.deltaY ?? 0);
  const pinch = axisEvent.getPinchAxisScaleValue !== undefined
    ? axisEvent.getPinchAxisScaleValue()
    : Number(typeof axisEvent.axisPinch === 'number' ? axisEvent.axisPinch : 0);
  const action = Number(axisEvent.action ?? 0);

  // Pinch has a separate Compose gesture contract. Do not reinterpret a pinch-only event as pan.
  if (horizontal === 0 && vertical === 0 && pinch !== 0) {
    return false;
  }

  const modifiers = readModifierFlags(axisEvent);
  const x = Number(axisEvent.x ?? axisEvent.windowX ?? axisEvent.localX ?? 0);
  const y = Number(axisEvent.y ?? axisEvent.windowY ?? axisEvent.localY ?? 0);
  const hasScrollStep = typeof axisEvent.scrollStep === 'number';
  const timestamp = typeof axisEvent.timestamp === 'number'
    ? axisEvent.timestamp
    : Date.now() * 1_000_000;
  const payload: ComposeAxisDispatchPayload = {
    type: 2,
    timestamp: timestamp,
    isComposeAxisEvent: true,
    axisAction: action,
    axisHorizontal: horizontal,
    axisVertical: vertical,
    isMouseWheel: hasScrollStep,
    scrollStep: Number(axisEvent.scrollStep ?? 0),
    x: x,
    y: y,
    localX: x,
    localY: y,
    source: Number(axisEvent.source ?? 0),
    ctrlKey: modifiers.ctrl,
    shiftKey: modifiers.shift,
    altKey: modifiers.alt,
    metaKey: axisEvent.metaKey === true,
  };

  return controller.dispatchTouchEvent(payload, true);
}
