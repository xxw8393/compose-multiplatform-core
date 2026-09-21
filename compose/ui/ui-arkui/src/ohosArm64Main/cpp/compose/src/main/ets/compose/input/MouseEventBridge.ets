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
/**
 * Aligns with ArkUI `UI_INPUT_EVENT_SOURCE_TYPE_MOUSE` (see `ui_input_event.h`).
 * Touch stream synthesized from mouse uses this source; skip `dispatchTouchEvent` to avoid
 * duplicate primary presses with [onMouse].
 */
const SOURCE_TYPE_MOUSE: number = 1;

/** Compose bridge action: 1=press, 2=release, 3=move. */
const MOUSE_ACTION_PRESS: number = 1;
const MOUSE_ACTION_RELEASE: number = 2;
const MOUSE_ACTION_MOVE: number = 3;

/** Payload for Kotlin `dispatchComposeMouseEvent` / NAPI (field names match Kotlin reader). */
export interface ComposeMouseDispatchPayload {
  action: number;
  buttonBit: number;
  x: number;
  y: number;
  windowX: number;
  windowY: number;
  timestamp: number;
  ctrlKey: boolean;
  altKey: boolean;
  shiftKey: boolean;
  metaKey: boolean;
}

interface TouchLikeForSource {
  source?: number;
}

interface ArkUIMouseLike {
  button?: number;
  action?: number;
  x?: number;
  y?: number;
  windowX?: number;
  windowY?: number;
  timestamp?: number;
  ctrlKey?: boolean;
  altKey?: boolean;
  shiftKey?: boolean;
  metaKey?: boolean;
  getModifierKeyState?: (keys: Array<string>) => boolean;
}

export function shouldSkipTouchDispatchForCompose(e: object): boolean {
  const s = (e as TouchLikeForSource).source;
  return typeof s === 'number' && !isNaN(s) && s === SOURCE_TYPE_MOUSE;
}

/** Maps ArkUI mouse buttons to Compose's primary, secondary, middle, back and forward bits. */
function mouseButtonToComposeBit(button: number): number {
  switch (button) {
    case MouseButton.Left:
      return 1;
    case MouseButton.Right:
      return 2;
    case MouseButton.Middle:
      return 4;
    case MouseButton.Back:
      return 8;
    case MouseButton.Forward:
      return 16;
    default:
      return 0;
  }
}

function mouseActionToComposeAction(action: number): number {
  switch (action) {
    case MouseAction.Press:
      return MOUSE_ACTION_PRESS;
    case MouseAction.Release:
      return MOUSE_ACTION_RELEASE;
    case MouseAction.Move:
      return MOUSE_ACTION_MOVE;
    default:
      return MOUSE_ACTION_MOVE;
  }
}

function readOptionalNumber(v: number | undefined, fallback: number): number {
  return typeof v === 'number' && !isNaN(v) ? v : fallback;
}

function readOptionalBool(v: boolean | undefined): boolean {
  return v === true;
}

/**
 * Normalizes ArkUI mouse callback [event] (typed as [object] for Kit API variance) into
 * [ComposeMouseDispatchPayload] for Kotlin.
 */
export function buildComposeMouseDispatchPayload(event: object): ComposeMouseDispatchPayload {
  const m = event as ArkUIMouseLike;
  const btnRaw = readOptionalNumber(m.button, MouseButton.None);
  const buttonBit = mouseButtonToComposeBit(btnRaw);
  const actionRaw = readOptionalNumber(m.action, MouseAction.Move);
  const action = mouseActionToComposeAction(actionRaw);
  const wx = readOptionalNumber(m.windowX, readOptionalNumber(m.x, 0));
  const wy = readOptionalNumber(m.windowY, readOptionalNumber(m.y, 0));
  const x = readOptionalNumber(m.x, wx);
  const y = readOptionalNumber(m.y, wy);
  const ts = readOptionalNumber(m.timestamp, Date.now() * 1_000_000);

  let ctrlKey = readOptionalBool(m.ctrlKey);
  let altKey = readOptionalBool(m.altKey);
  let shiftKey = readOptionalBool(m.shiftKey);
  if (m.getModifierKeyState !== undefined) {
    ctrlKey = m.getModifierKeyState(['Ctrl']);
    altKey = m.getModifierKeyState(['Alt']);
    shiftKey = m.getModifierKeyState(['Shift']);
  }

  const payload: ComposeMouseDispatchPayload = {
    action: action,
    buttonBit: buttonBit,
    x: x,
    y: y,
    windowX: wx,
    windowY: wy,
    timestamp: ts,
    ctrlKey: ctrlKey,
    altKey: altKey,
    shiftKey: shiftKey,
    metaKey: readOptionalBool(m.metaKey),
  };
  return payload;
}
