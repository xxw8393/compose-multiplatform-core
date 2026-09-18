/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { describe, it, expect, beforeEach, afterEach } from '@ohos/hypium';
import observer from '@ohos.arkui.observer';
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { ControllerManager } from '../main/ets/compose/ControllerManager';
import { RouterPageLifecycleFixture, RouterFixtureOptions, PageResolver, page, SHOW, HIDE } from './support/RouterPageLifecycleFixture';

export default function routerPageLifecycleTest() {
  describe('RouterPageLifecycle', () => {
    const fixtures: RouterPageLifecycleFixture[] = [];
    let previousController: InternalArkUIViewController;
    beforeEach(() => { previousController = ControllerManager.getInstance(); });
    afterEach(() => {
      fixtures.forEach((fixture) => fixture.dispose());
      fixtures.length = 0;
      ControllerManager.setInstance(previousController);
    });
    const fixture = (query: PageResolver, options: RouterFixtureOptions = {}): RouterPageLifecycleFixture => {
      const value = new RouterPageLifecycleFixture(query, options);
      fixtures.push(value);
      return value;
    };

    it('recorded directory/full-path mismatch does not drop owner hide', 0, () => {
      const f = fixture(() => page('a'));
      f.events.length = 0;
      f.emit(page('a', HIDE));
      expect(f.events).assertDeepEquals(['hide']);
    });

    it('same route instances remain independent', 0, () => {
      const a = fixture(() => page('a'));
      const b = fixture(() => page('b'));
      a.events.length = b.events.length = 0;
      a.emit(page('b', HIDE));
      b.emit(page('b', HIDE));
      expect(a.events).assertDeepEquals([]);
      expect(b.events).assertDeepEquals(['hide']);
    });

    it('foreign show cannot reactivate a hidden owner', 0, () => {
      const f = fixture(() => page('a', HIDE));
      f.events.length = 0;
      f.emit(page('b', SHOW, 'pages/Other.js'));
      expect(f.events).assertDeepEquals([]);
      f.emit(page('a', SHOW));
      expect(f.events).assertDeepEquals(['show']);
    });

    it('non-visibility events do not change visibility', 0, () => {
      const f = fixture(() => page('a'));
      f.events.length = 0;
      f.emit(page('a', observer.RouterPageState.ABOUT_TO_APPEAR));
      f.emit(page('a', observer.RouterPageState.ABOUT_TO_DISAPPEAR));
      expect(f.events).assertDeepEquals([]);
    });

    it('unresolved owner does not adopt the first broadcast event', 0, () => {
      const f = fixture(() => undefined);
      f.emit(page('foreign', HIDE));
      f.emit(page('foreign', SHOW));
      expect(f.events).assertDeepEquals([]);
    });

    it('node built later binds its own page and catches up hidden state', 0, () => {
      let owner: observer.RouterPageInfo | undefined = undefined;
      const f = fixture(() => owner);
      f.emit(page('foreign', SHOW));
      owner = page('a', HIDE);
      f.host.syncRouterPage();
      expect(f.events).assertDeepEquals(['hide']);
      f.emit(page('a', SHOW));
      expect(f.events).assertDeepEquals(['hide', 'show']);
    });

    it('empty page ID does not authorize event forwarding', 0, () => {
      const f = fixture(() => page(''));
      f.emit(page('', HIDE));
      expect(f.events).assertDeepEquals([]);
    });

    it('insert into already hidden owner synchronizes immediately', 0, () => {
      const f = fixture(() => page('a', HIDE));
      expect(f.events).assertDeepEquals(['hide']);
    });

    it('query exception can recover after node attachment', 0, () => {
      let ready = false;
      const f = fixture(() => {
        if (!ready) { throw new Error('not attached'); }
        return page('a');
      });
      expect(f.events).assertDeepEquals([]);
      ready = true;
      f.host.syncRouterPage();
      expect(f.events).assertDeepEquals(['show']);
    });

    it('snapshot plus duplicate events notify only once per visibility change', 0, () => {
      const f = fixture(() => page('a'));
      f.host.syncRouterPage();
      f.emit(page('a'));
      f.emit(page('a', HIDE));
      f.emit(page('a', HIDE));
      expect(f.events).assertDeepEquals(['show', 'hide']);
    });

    it('same page ID survives path spelling differences', 0, () => {
      const f = fixture(() => page('a'));
      f.events.length = 0;
      f.emit(page('a', HIDE, 'pages/Room'));
      expect(f.events).assertDeepEquals(['hide']);
    });

    it('disposal ignores synchronous off callback and queued callback', 0, () => {
      const f = fixture(() => page('a'), { reentrantOff: true });
      f.events.length = 0;
      f.host.onDisappear();
      f.late(page('a', HIDE));
      f.host.syncRouterPage();
      expect(f.events).assertDeepEquals([]);
      expect(f.listeners.size).assertEqual(0);
    });

    it('next component lifecycle resets owner and initial visibility', 0, () => {
      const f = fixture(() => page('a'));
      f.host.onDisappear();
      f.events.length = 0;
      f.appear(() => page('b', HIDE));
      f.emit(page('a', SHOW));
      f.emit(page('b', SHOW));
      expect(f.events).assertDeepEquals(['hide', 'show']);
    });

    it('late binding during an owner event does not duplicate hide', 0, () => {
      let owner: observer.RouterPageInfo | undefined = undefined;
      const f = fixture(() => owner);
      owner = page('a', HIDE);
      f.emit(page('a', HIDE));
      expect(f.events).assertDeepEquals(['hide']);
    });
  });
}
