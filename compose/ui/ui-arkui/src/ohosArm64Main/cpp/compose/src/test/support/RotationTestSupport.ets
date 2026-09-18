/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { expect } from '@ohos/hypium';
import { WindowReadyRetryScheduler } from '../../main/ets/compose/window/WindowStageManager';

export class Deferred<T> {
  readonly promise: Promise<T>;
  resolve: (value: T) => void = () => {};
  reject: (reason: Error) => void = () => {};

  constructor() {
    this.promise = new Promise<T>((resolve, reject) => {
      this.resolve = resolve;
      this.reject = reject;
    });
  }
}

// Drain bounded Promise chains without sleeping or changing global platform timers.
export async function flush(): Promise<void> {
  for (let i = 0; i < 20; i++) {
    await Promise.resolve();
  }
}

export class ManualRetryScheduler implements WindowReadyRetryScheduler {
  readonly timers: Map<number, () => void> = new Map();
  readonly delays: number[] = [];
  private nextTimer: number = 1;

  schedule(callback: () => void, delayMs: number): number {
    const id = this.nextTimer++;
    this.timers.set(id, callback);
    this.delays.push(delayMs);
    return id;
  }

  cancel(timerId: number): void {
    this.timers.delete(timerId);
  }

  async retry(): Promise<void> {
    expect(this.timers.size).assertEqual(1);
    const ids = Array.from(this.timers.keys());
    const callback = this.timers.get(ids[0]);
    this.timers.delete(ids[0]);
    if (callback === undefined) {
      throw new Error('Expected exactly one pending readiness retry');
    }
    callback();
    await flush();
  }
}
