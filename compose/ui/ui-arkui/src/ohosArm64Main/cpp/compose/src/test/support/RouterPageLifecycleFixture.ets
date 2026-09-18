/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { MockKit } from '@ohos/hypium';
import { common } from '@kit.AbilityKit';
import observer from '@ohos.arkui.observer';
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { ComposeComponentHost, ComposeLifecycleMode } from '../../main/ets/compose/ComposeComponentHost';

export const SHOW: observer.RouterPageState = observer.RouterPageState.ON_PAGE_SHOW;
export const HIDE: observer.RouterPageState = observer.RouterPageState.ON_PAGE_HIDE;
export type PageResolver = () => observer.RouterPageInfo | undefined;
type PageListener = (page: observer.RouterPageInfo) => void;

export interface RouterFixtureOptions {
  reentrantOff?: boolean;
}

class PageDouble {
  readonly pageId: string;
  readonly state: observer.RouterPageState;
  readonly path: string;
  constructor(pageId: string, state: observer.RouterPageState, path: string) {
    this.pageId = pageId;
    this.state = state;
    this.path = path;
  }
}

export function page(id: string, state: observer.RouterPageState = SHOW,
  route: string = 'pages/Room.js'): observer.RouterPageInfo {
  return new PageDouble(id, state, route) as Object as observer.RouterPageInfo;
}

class ControllerDouble {
  readonly events: string[] = [];
  onPageShow(): void { this.events.push('show'); }
  onPageHide(): void { this.events.push('hide'); }
  init(): void {}
  registerLocaleAndStringProvider(): void {}
  initContext(): void {}
  initUIContext(): void {}
  aboutToAppear(): void {}
}

class ObserverDouble {
  readonly listeners: Set<PageListener> = new Set();
  retiredListener: PageListener | undefined = undefined;
  private readonly options: RouterFixtureOptions;

  constructor(options: RouterFixtureOptions) { this.options = options; }

  on(_event: string, callback: PageListener): void {
    this.listeners.add(callback);
    this.retiredListener = callback;
  }

  off(_event: string, callback: PageListener): void {
    if (this.options.reentrantOff) { callback(page('a', HIDE)); }
    this.listeners.delete(callback);
  }
}

class UIContextDouble {
  private readonly observer: ObserverDouble;
  constructor(observer: ObserverDouble) { this.observer = observer; }
  getUIObserver(): ObserverDouble { return this.observer; }
}

class ApplicationContextDouble {
  on(): number { return 1; }
  off(): void {}
}

class AbilityContextDouble {
  private readonly application: ApplicationContextDouble = new ApplicationContextDouble();
  getApplicationContext(): ApplicationContextDouble { return this.application; }
}

/** Execute the real Host, replacing unrelated service startup with scoped Hypium stubs. */
export class RouterPageLifecycleFixture {
  readonly host: ComposeComponentHost = new ComposeComponentHost();
  private readonly controller: ControllerDouble = new ControllerDouble();
  private readonly observer: ObserverDouble;
  private readonly ui: UIContext;
  private readonly ability: common.UIAbilityContext = new AbilityContextDouble() as Object as common.UIAbilityContext;
  private readonly mocks: MockKit = new MockKit();
  private readonly query: PageResolver;

  constructor(query: PageResolver, options: RouterFixtureOptions = {}) {
    this.query = query;
    this.observer = new ObserverDouble(options);
    this.ui = new UIContextDouble(this.observer) as Object as UIContext;
    this.mocks.mockFunc(this.host.msgService, this.host.msgService.init);
    this.mocks.mockFunc(this.host.msgService, this.host.msgService.dispose);
    this.mocks.mockFunc(this.host.lifecycle, this.host.lifecycle.aboutToDisappear);
    this.appear();
  }

  get events(): string[] { return this.controller.events; }
  get listeners(): Set<PageListener> { return this.observer.listeners; }

  appear(resolver: PageResolver = this.query): void {
    this.host.onAppear('host', this.controller as Object as InternalArkUIViewController,
      this.ui, this.ability, undefined, ComposeLifecycleMode.RouterPageAuto,
      undefined, () => {}, () => {}, false, resolver);
  }

  emit(info: observer.RouterPageInfo): void {
    Array.from(this.observer.listeners).forEach((callback) => callback(info));
  }

  late(info: observer.RouterPageInfo): void {
    const callback = this.observer.retiredListener;
    if (callback === undefined) { throw new Error('Host did not register a router listener'); }
    callback(info);
  }

  dispose(): void {
    this.host.onDisappear();
    this.mocks.clearAll();
  }
}
