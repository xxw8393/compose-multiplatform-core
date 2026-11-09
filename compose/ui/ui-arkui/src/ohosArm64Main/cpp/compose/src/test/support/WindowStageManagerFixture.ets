/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { window } from '@kit.ArkUI';
import { WindowStageManager } from '../../main/ets/compose/window/WindowStageManager';
import { Messenger } from '../../main/ets/compose/messenger/Messenger';
import { ComponentLifecycle, ComponentLifecycleObserver, ComponentLifecycleState } from '../../main/ets/compose/lifecycle/ComponentLifecycle';
import { ManualRetryScheduler } from './RotationTestSupport';

type WindowListener = Callback<window.Size> | ((info: window.RotationChangeInfo) => window.RotationChangeResult | void);

export interface FixtureOptions {
  getWindow?: (attempt: number, win: window.Window) => Promise<window.Window>;
  properties?: (attempt: number) => window.WindowProperties;
  unsupportedRotation?: boolean;
  onMessage?: (topic: string, value: string) => void;
}

export function properties(id: number = 31): window.WindowProperties {
  // Only these fields are consumed by the manager. The double never calls native Window APIs.
  return new WindowPropertiesDouble(id) as Object as window.WindowProperties;
}

class WindowPropertiesDouble {
  readonly id: number;
  readonly displayRefreshRate: number = 120;
  readonly windowRect: window.Rect = { left: 0, top: 0, width: 1080, height: 1920 };
  constructor(id: number) { this.id = id; }
}

class LifecycleDouble implements ComponentLifecycle {
  currentState: ComponentLifecycleState = ComponentLifecycleState.INITIALIZED;
  addObserver(_observer: ComponentLifecycleObserver): void {}
  removeObserver(_observer: ComponentLifecycleObserver): void {}
}

class WindowDouble {
  readonly requests: number[] = [];
  readonly listeners: Map<string, Set<WindowListener>> = new Map();
  readonly installs: Map<string, number> = new Map();
  private propertyCalls: number = 0;
  private readonly options: FixtureOptions;

  constructor(options: FixtureOptions) {
    this.options = options;
  }

  getWindowProperties(): window.WindowProperties {
    this.propertyCalls++;
    return this.options.properties?.(this.propertyCalls) ?? properties();
  }

  getPreferredOrientation(): window.Orientation {
    return this.requests.length > 0 ? this.requests[this.requests.length - 1] : 1;
  }

  setPreferredOrientation(value: window.Orientation): Promise<void> {
    this.requests.push(value);
    return Promise.resolve();
  }

  on(event: string, callback: WindowListener): void {
    this.installs.set(event, (this.installs.get(event) ?? 0) + 1);
    if (this.options.unsupportedRotation && event === 'rotationChange') {
      throw new Error('unsupported');
    }
    if (!this.listeners.has(event)) {
      this.listeners.set(event, new Set<WindowListener>());
    }
    this.listeners.get(event)?.add(callback);
  }

  off(event: string, callback: WindowListener): void {
    this.listeners.get(event)?.delete(callback);
  }
}

class StageDouble {
  readonly listeners: Set<Callback<window.WindowStageEventType>> = new Set();
  asyncCalls: number = 0;
  readonly win: window.Window;
  private readonly options: FixtureOptions;

  constructor(win: window.Window, options: FixtureOptions) {
    this.win = win;
    this.options = options;
  }

  on(_event: string, callback: Callback<window.WindowStageEventType>): void {
    this.listeners.add(callback);
  }

  off(_event: string, callback: Callback<window.WindowStageEventType>): void {
    this.listeners.delete(callback);
  }

  getMainWindow(): Promise<window.Window> {
    this.asyncCalls++;
    return this.options.getWindow?.(this.asyncCalls, this.win) ?? Promise.resolve(this.win);
  }

  getMainWindowSync(): window.Window {
    return this.win;
  }
}

class Message {
  readonly topic: string;
  readonly value: string;
  constructor(topic: string, value: string) {
    this.topic = topic;
    this.value = value;
  }
}

class MessengerDouble implements Messenger {
  readonly messages: Message[] = [];
  readonly handlers: Map<string, (message: string) => string> = new Map();
  private readonly options: FixtureOptions;

  constructor(options: FixtureOptions) {
    this.options = options;
  }

  send(topic: string, value: string): string | null {
    this.messages.push(new Message(topic, value));
    this.options.onMessage?.(topic, value);
    return null;
  }

  onReceive(topic: string, callback: (message: string) => string): void {
    this.handlers.set(topic, callback);
  }
}

export class WindowStageManagerFixture {
  readonly manager: WindowStageManager;
  readonly clock: ManualRetryScheduler = new ManualRetryScheduler();
  readonly windowDouble: WindowDouble;
  readonly win: window.Window;
  private readonly stage: StageDouble;
  private readonly messenger: MessengerDouble;

  constructor(options: FixtureOptions = {}) {
    this.windowDouble = new WindowDouble(options);
    this.win = this.windowDouble as Object as window.Window;
    this.stage = new StageDouble(this.win, options);
    this.messenger = new MessengerDouble(options);
    this.manager = new WindowStageManager(this.stage as Object as window.WindowStage,
      this.messenger, new LifecycleDouble(), this.clock);
  }

  get timers(): Map<number, () => void> { return this.clock.timers; }
  get delays(): number[] { return this.clock.delays; }
  get requests(): number[] { return this.windowDouble.requests; }
  get installs(): Map<string, number> { return this.windowDouble.installs; }
  get stageListeners(): Set<Callback<window.WindowStageEventType>> { return this.stage.listeners; }
  get asyncCalls(): number { return this.stage.asyncCalls; }

  registration(): string[] {
    return this.messenger.messages.filter((message) => message.topic.endsWith('.rotationRegistration'))
      .map((message) => message.value);
  }

  messages(topic: string): string[] {
    return this.messenger.messages.filter((message) => message.topic === topic)
      .map((message) => message.value);
  }

  resize(size: window.Size): void {
    this.windowDouble.listeners.get('windowSizeChange')?.forEach(listener => {
      (listener as Callback<window.Size>)(size);
    });
  }

  rotate(orientation: number, type: window.RotationChangeType): void {
    const info = { orientation: orientation, type: type } as window.RotationChangeInfo;
    this.windowDouble.listeners.get('rotationChange')?.forEach(listener => {
      (listener as (event: window.RotationChangeInfo) => window.RotationChangeResult | void)(info);
    });
  }

  id(): string { return this.invoke('getWindowId'); }
  preferred(): string { return this.invoke('getPreferredOrientation'); }
  request(value: number): void { this.invoke('setPreferredOrientation', String(value)); }

  private invoke(method: string, value: string = ''): string {
    const handler = this.messenger.handlers.get('compose.ui:WindowStage.' + method);
    if (handler === undefined) { throw new Error('Missing orientation handler: ' + method); }
    return handler(value);
  }

  event(value: window.WindowStageEventType): void {
    Array.from(this.stage.listeners).forEach((callback) => callback(value));
  }

  async retry(): Promise<void> { await this.clock.retry(); }
}
