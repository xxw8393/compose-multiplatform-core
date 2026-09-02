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
/** Payload for Kotlin `dispatchComposePinchEvent` / NAPI (field names match Kotlin reader). */
export interface ComposePinchDispatchPayload {
  /** 0=start, 1=update, 2=end */
  phase: number;
  /** Cumulative pinch scale (ratio to initial finger distance); 1.0 at gesture start. */
  scale: number;
  x: number;
  y: number;
  windowX: number;
  windowY: number;
  timestamp: number;
}

/** Matches ArkTS `AxisAction`. */
const AXIS_ACTION_BEGIN: number = 1;
const AXIS_ACTION_UPDATE: number = 2;
const AXIS_ACTION_END: number = 3;
const AXIS_ACTION_CANCEL: number = 4;

/** Matches `InputEvent_AxisType.AXIS_TYPE_PINCH`. */
const AXIS_TYPE_PINCH: number = 2;

const PINCH_PHASE_START: number = 0;
const PINCH_PHASE_UPDATE: number = 1;
const PINCH_PHASE_END: number = 2;

interface AxisPinchEventLike {
  action?: number;
  axisPinch?: boolean;
  x?: number;
  y?: number;
  windowX?: number;
  windowY?: number;
  localX?: number;
  localY?: number;
  timestamp?: number;
  getPinchAxisScaleValue?: () => number;
  hasAxis?: (axisType: number) => boolean;
}

function readOptionalNumber(v: number | undefined, fallback: number): number {
  return typeof v === 'number' && !isNaN(v) ? v : fallback;
}

function readPinchAxisScale(event: object): number | null {
  const e = event as AxisPinchEventLike;
  if (e.getPinchAxisScaleValue !== undefined) {
    const raw = e.getPinchAxisScaleValue();
    if (typeof raw === 'number' && !isNaN(raw) && raw > 0) {
      return raw;
    }
  }
  return null;
}

function axisEventHasPinchAxis(event: object, scale: number | null): boolean {
  const e = event as AxisPinchEventLike;
  if (e.hasAxis !== undefined) {
    try {
      if (e.hasAxis(AXIS_TYPE_PINCH)) {
        return true;
      }
    } catch (_err) {
      // ignore unsupported axis probe
    }
  }
  if (e.axisPinch === true) {
    return true;
  }
  return scale !== null;
}

function axisActionToPinchPhase(action: number, sessionActive: boolean): number {
  if (action === AXIS_ACTION_END || action === AXIS_ACTION_CANCEL) {
    return PINCH_PHASE_END;
  }
  if (action === AXIS_ACTION_BEGIN || !sessionActive) {
    return PINCH_PHASE_START;
  }
  return PINCH_PHASE_UPDATE;
}

let pinchSessionActive: boolean = false;

/**
 * Normalizes ArkUI axis callback [event] into [ComposePinchDispatchPayload] when a pinch axis is present.
 * Returns null for scroll-only axis events.
 */
export function tryBuildComposePinchDispatchPayload(event: object): ComposePinchDispatchPayload | null {
  const scale = readPinchAxisScale(event);
  const hasPinch = axisEventHasPinchAxis(event, scale);
  if (!hasPinch && !pinchSessionActive) {
    return null;
  }

  const e = event as AxisPinchEventLike;
  const action = readOptionalNumber(e.action, pinchSessionActive ? AXIS_ACTION_UPDATE : AXIS_ACTION_BEGIN);
  const phase = axisActionToPinchPhase(action, pinchSessionActive);
  if (phase === PINCH_PHASE_END) {
    pinchSessionActive = false;
  } else {
    pinchSessionActive = true;
  }

  const wx = readOptionalNumber(e.windowX, readOptionalNumber(e.x, 0));
  const wy = readOptionalNumber(e.windowY, readOptionalNumber(e.y, 0));
  const x = readOptionalNumber(e.x, wx);
  const y = readOptionalNumber(e.y, wy);
  const ts = readOptionalNumber(e.timestamp, Date.now() * 1_000_000);

  const payload: ComposePinchDispatchPayload = {
    phase: phase,
    scale: scale ?? 1,
    x: x,
    y: y,
    windowX: wx,
    windowY: wy,
    timestamp: ts,
  };
  return payload;
}
