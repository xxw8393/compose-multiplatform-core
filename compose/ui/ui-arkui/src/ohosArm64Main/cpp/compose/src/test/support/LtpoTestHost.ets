/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

import { displaySync } from '@kit.ArkGraphics2D';
import { FrameCallback } from '@kit.ArkUI';
import { LtpoVoteStatus, RenderFrameManager } from '../../main/ets/compose/RenderFrameManager';

class FrameContext {
  frameCount: number = 0;
  postFrameCallback(_callback: FrameCallback): void { this.frameCount++; }
}

class RecordingDisplaySync {
  readonly calls: string[] = [];
  failRange: boolean = false;
  failStart: boolean = false;

  setExpectedFrameRateRange(range: ExpectedFrameRateRange): void {
    this.calls.push('range:' + range.expected);
    if (this.failRange) throw new Error('range rejected');
  }

  start(): void {
    this.calls.push('start');
    if (this.failStart) throw new Error('start rejected');
  }

  stop(): void { this.calls.push('stop'); }
}

interface PendingTimeout {
  deadline: number;
  callback: () => void;
}

class TimedRenderFrameManager extends RenderFrameManager {
  private now: number = 0;
  private nextId: number = 0;
  private readonly timeouts: Map<number, PendingTimeout> = new Map();

  protected scheduleVoteTimeout(callback: () => void, delayMs: number): number {
    const id = ++this.nextId;
    this.timeouts.set(id, { deadline: this.now + delayMs, callback: callback });
    return id;
  }

  protected cancelVoteTimeout(id: number): void { this.timeouts.delete(id); }

  advance(ms: number): void {
    this.now += ms;
    this.timeouts.forEach((timer: PendingTimeout, id: number) => {
      if (timer.deadline <= this.now) {
        this.timeouts.delete(id);
        timer.callback();
      }
    });
  }
}

export class LtpoTestHost {
  readonly sync: RecordingDisplaySync = new RecordingDisplaySync();
  readonly context: FrameContext = new FrameContext();
  readonly manager: TimedRenderFrameManager;
  private readonly unsubscribes: Array<() => void> = [];

  readonly id: string;

  constructor(id: string) {
    this.id = id;
    this.manager = new TimedRenderFrameManager(this.context as Object as UIContext,
      this.sync as Object as displaySync.DisplaySync);
    this.manager.setControllerId(id);
  }

  get calls(): string[] { return this.sync.calls; }
  get lastCall(): string { return this.calls[this.calls.length - 1]; }

  observe(listener: (status: LtpoVoteStatus) => void, id: string = this.id): () => void {
    const unsubscribe = RenderFrameManager.observeVotes(id, listener);
    this.unsubscribes.push(unsubscribe);
    return unsubscribe;
  }

  dispose(): void {
    this.unsubscribes.forEach((unsubscribe: () => void) => unsubscribe());
    this.manager.onDispose();
  }
}
