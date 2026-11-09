/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { describe, it, expect, afterEach } from '@ohos/hypium';
import { window } from '@kit.ArkUI';
import { Deferred, flush } from './support/RotationTestSupport';
import { FixtureOptions, WindowStageManagerFixture, properties } from './support/WindowStageManagerFixture';

export default function windowStageManagerRecoveryTest() {
  describe('WindowStageManagerRecovery', () => {
    const fixtures: WindowStageManagerFixture[] = [];
    const fixture = (options: FixtureOptions = {}): WindowStageManagerFixture => {
      const value = new WindowStageManagerFixture(options);
      fixtures.push(value);
      return value;
    };
    const failFirst = (attempt: number, win: window.Window): Promise<window.Window> =>
      attempt === 1 ? Promise.reject(new Error('not ready')) : Promise.resolve(win);
    afterEach(() => {
      fixtures.forEach((fixture) => fixture.manager.aboutToDisappear());
      fixtures.length = 0;
    });

    it('failed async acquisition recovers automatically without another query or UI event', 0, async () => {
      const h = fixture({ getWindow: failFirst });
      h.manager.aboutToAppear();
      await flush();
      expect(h.registration()).assertDeepEquals([]);
      await h.retry();
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.timers.size).assertEqual(0);
      h.request(2);
      expect(h.requests).assertDeepEquals([2]);
    });

    it('initial synchronous throw also schedules recovery', 0, async () => {
      const h = fixture({
        getWindow: (n, w) => {
          if (n === 1) { throw new Error('not ready'); }
          return Promise.resolve(w);
        }
      });
      h.manager.aboutToAppear();
      await flush();
      await h.retry();
      expect(h.registration()).assertDeepEquals(['31,1']);
    });

    it('initial ID query failure recovers automatically before installing listeners', 0, async () => {
      const h = fixture({
        properties: n => {
          if (n === 1) { throw new Error('properties not ready'); }
          return properties();
        }
      });
      h.manager.aboutToAppear();
      await flush();
      expect(h.installs.size).assertEqual(0);
      expect(h.registration()).assertDeepEquals([]);
      await h.retry();
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.installs.get('rotationChange')).assertEqual(1);
    });

    it('invalid ID never registers and a later valid ID recovers', 0, async () => {
      const h = fixture({ properties: n => properties(n === 1 ? -1 : 31) });
      h.manager.aboutToAppear();
      await flush();
      expect(h.registration()).assertDeepEquals([]);
      await h.retry();
      expect(h.registration()).assertDeepEquals(['31,1']);
    });

    it('successful sync ID query after failure completes registration and cancels retry', 0, async () => {
      const h = fixture({ getWindow: failFirst });
      h.manager.aboutToAppear();
      await flush();
      expect(h.id()).assertEqual('31');
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.timers.size).assertEqual(0);
      expect(h.asyncCalls).assertEqual(1);
    });

    it('successful sync ID query after properties failure completes registration', 0, async () => {
      const h = fixture({
        properties: n => {
          if (n === 1) { throw new Error('properties not ready'); }
          return properties();
        }
      });
      h.manager.aboutToAppear();
      await flush();
      expect(h.id()).assertEqual('31');
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.timers.size).assertEqual(0);
    });

    it('cached ID acquired during initial request does not prevent later sync recovery', 0, async () => {
      const pending = new Deferred<window.Window>();
      const h = fixture({ getWindow: () => pending.promise });
      h.manager.aboutToAppear();
      expect(h.id()).assertEqual('31');
      expect(h.registration()).assertDeepEquals([]);
      pending.reject(new Error('async failure'));
      await flush();
      expect(h.id()).assertEqual('31');
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.timers.size).assertEqual(0);
    });

    it('preferred-orientation sync lookup can also complete readiness after failure', 0, async () => {
      const h = fixture({ getWindow: failFirst });
      h.manager.aboutToAppear();
      await flush();
      expect(h.preferred()).assertEqual('1');
      expect(h.registration()).assertDeepEquals(['31,1']);
    });

    it('repeated appearance shares one request and never duplicates listeners', 0, async () => {
      const second = new Deferred<window.Window>();
      const h = fixture({ getWindow: n => n === 1 ? Promise.reject(new Error('initial')) : second.promise });
      h.manager.aboutToAppear();
      await flush();
      h.manager.aboutToAppear();
      h.manager.aboutToAppear();
      h.event(window.WindowStageEventType.RESUMED);
      expect(h.asyncCalls).assertEqual(2);
      expect(h.timers.size).assertEqual(0);
      second.resolve(h.win);
      await flush();
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.stageListeners.size).assertEqual(1);
    });

    it('foreground event retries without parallel refresh-rate acquisition', 0, async () => {
      const h = fixture({ getWindow: failFirst });
      h.manager.aboutToAppear();
      await flush();
      h.event(window.WindowStageEventType.RESUMED);
      await flush();
      expect(h.asyncCalls).assertEqual(2);
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.timers.size).assertEqual(0);
    });

    it('participation changes during recovery publish only the latest participation', 0, async () => {
      const pending = new Deferred<window.Window>();
      const h = fixture({ getWindow: (n, w) => n === 1 ? Promise.reject(new Error('initial')) : pending.promise });
      h.manager.aboutToAppear();
      await flush();
      h.manager.setRotationParticipant(false);
      h.manager.setRotationParticipant(true);
      h.manager.setRotationParticipant(false);
      expect(h.asyncCalls).assertEqual(2);
      pending.resolve(h.win);
      await flush();
      expect(h.registration()).assertDeepEquals(['31,0']);
    });

    it('pre-appearance sync queries do not register or start retry work', 0, async () => {
      const h = fixture();
      h.manager.setRotationParticipant(false);
      expect(h.id()).assertEqual('31');
      expect(h.registration()).assertDeepEquals([]);
      expect(h.asyncCalls).assertEqual(0);
      expect(h.timers.size).assertEqual(0);
      expect(h.installs.size).assertEqual(0);
      h.manager.aboutToAppear();
      await flush();
      expect(h.registration()).assertDeepEquals(['31,0']);
    });

    it('initial in-flight async attachment is not bypassed by synchronous queries', 0, async () => {
      const pending = new Deferred<window.Window>();
      const h = fixture({ getWindow: () => pending.promise });
      h.manager.aboutToAppear();
      expect(h.id()).assertEqual('31');
      expect(h.preferred()).assertEqual('1');
      expect(h.registration()).assertDeepEquals([]);
      expect(h.installs.size).assertEqual(0);
      pending.resolve(h.win);
      await flush();
      expect(h.registration()).assertDeepEquals(['31,1']);
    });

    it('reentrant initialization during window-ID delivery does not duplicate attachment', 0, async () => {
      let h: WindowStageManagerFixture;
      h = fixture({
        onMessage: topic => {
          if (topic.endsWith('.onWindowId')) { h.manager.aboutToAppear(); }
        }
      });
      h.manager.aboutToAppear();
      await flush();
      expect(h.asyncCalls).assertEqual(1);
      expect(h.installs.get('rotationChange')).assertEqual(1);
      expect(h.registration()).assertDeepEquals(['31,1']);
    });

    it('retirement during window-ID delivery prevents listeners and positive registration', 0, async () => {
      let h: WindowStageManagerFixture;
      h = fixture({
        onMessage: topic => {
          if (topic.endsWith('.onWindowId')) { h.manager.aboutToDisappear(); }
        }
      });
      h.manager.aboutToAppear();
      await flush();
      expect(h.registration()).assertDeepEquals(['31,-1']);
      expect(h.installs.size).assertEqual(0);
      expect(h.timers.size).assertEqual(0);
      expect(h.id()).assertEqual('');
    });

    it('retirement cancels scheduled recovery and ignores an already queued timer callback', 0, async () => {
      const h = fixture({ getWindow: failFirst });
      h.manager.aboutToAppear();
      await flush();
      const late = Array.from(h.timers.values())[0];
      expect(typeof late).assertEqual('function');
      h.manager.aboutToDisappear();
      expect(h.timers.size).assertEqual(0);
      late();
      await flush();
      expect(h.asyncCalls).assertEqual(1);
      expect(h.registration()).assertDeepEquals([]);
      h.manager.aboutToAppear();
      h.manager.setRotationParticipant(true);
      expect(h.asyncCalls).assertEqual(1);
    });

    it('retirement ignores successful completion of an in-flight recovery request', 0, async () => {
      const second = new Deferred<window.Window>();
      const h = fixture({ getWindow: n => n === 1 ? Promise.reject(new Error('initial')) : second.promise });
      h.manager.aboutToAppear();
      await flush();
      await h.retry();
      h.manager.aboutToDisappear();
      second.resolve(h.win);
      await flush();
      expect(h.registration()).assertDeepEquals([]);
      expect(h.installs.size).assertEqual(0);
      expect(h.timers.size).assertEqual(0);
    });

    it('repeated failure uses one timer with capped backoff and cleans up on retirement', 0, async () => {
      const h = fixture({ getWindow: () => Promise.reject(new Error('still unavailable')) });
      h.manager.aboutToAppear();
      await flush();
      for (let i = 0; i < 5; i++) {
        await h.retry();
      }
      expect(h.delays).assertDeepEquals([250, 500, 1000, 2000, 2000, 2000]);
      expect(h.timers.size).assertEqual(1);
      expect(h.asyncCalls).assertEqual(6);
      h.manager.aboutToDisappear();
      expect(h.timers.size).assertEqual(0);
    });

    it('coalesces window resizes into one chrome-only refresh', 0, async () => {
      const h = fixture();
      h.manager.aboutToAppear();
      await flush();
      const fullRefreshes = h.messages('compose.ui:WindowInsets.refreshAll').length;
      expect(fullRefreshes).assertEqual(1);

      h.resize({ width: 0, height: 0 });
      expect(h.timers.size).assertEqual(0);
      h.resize({ width: 200, height: 100 });
      h.resize({ width: 210, height: 100 });
      h.resize({ width: 210, height: 100 });
      expect(h.timers.size).assertEqual(1);
      expect(h.delays[h.delays.length - 1]).assertEqual(100);
      expect(h.messages('compose.ui:WindowSize.update')).assertDeepEquals(['1080,1920', '200,100', '210,100', '210,100']);
      await h.retry();
      expect(h.messages('compose.ui:WindowChrome.refresh').length).assertEqual(1);
      expect(h.messages('compose.ui:WindowInsets.refreshAll').length).assertEqual(fullRefreshes);

      h.resize({ width: 210, height: 100 });
      expect(h.timers.size).assertEqual(0);
      h.resize({ width: 220, height: 100 });
      expect(h.timers.size).assertEqual(1);
      const pending = Array.from(h.timers.values())[0];
      h.manager.aboutToDisappear();
      expect(h.timers.size).assertEqual(0);
      pending();
      expect(h.messages('compose.ui:WindowChrome.refresh').length).assertEqual(1);
    });

    it('refreshes chrome after a same-size rotation settles', 0, async () => {
      const h = fixture();
      h.manager.aboutToAppear();
      await flush();
      h.rotate(2, window.RotationChangeType.WINDOW_WILL_ROTATE);
      expect(h.timers.size).assertEqual(0);
      h.rotate(2, window.RotationChangeType.WINDOW_DID_ROTATE);
      expect(h.timers.size).assertEqual(1);
      await h.retry();
      expect(h.messages('compose.ui:WindowChrome.refresh').length).assertEqual(1);
      expect(h.messages('compose.ui:WindowInsets.refreshAll').length).assertEqual(1);
    });

    it('reentrant request after recovered registration occurs once with listeners installed', 0, async () => {
      let h: WindowStageManagerFixture;
      h = fixture({
        getWindow: failFirst,
        onMessage: (topic, value) => {
          if (topic.endsWith('.rotationRegistration') && value === '31,1') {
            expect(h.installs.get('windowSizeChange')).assertEqual(1);
            expect(h.installs.get('rotationChange')).assertEqual(1);
            h.request(2);
          }
        }
      });
      h.manager.aboutToAppear();
      await flush();
      await h.retry();
      h.manager.aboutToAppear();
      h.id();
      h.event(window.WindowStageEventType.RESUMED);
      await flush();
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.requests).assertDeepEquals([2]);
      expect(h.installs.get('rotationChange')).assertEqual(1);
    });

    it('unsupported rotation listener does not keep retrying a valid registered window', 0, async () => {
      const h = fixture({ getWindow: failFirst, unsupportedRotation: true });
      h.manager.aboutToAppear();
      await flush();
      await h.retry();
      expect(h.registration()).assertDeepEquals(['31,1']);
      expect(h.timers.size).assertEqual(0);
      h.manager.aboutToAppear();
      expect(h.installs.get('rotationChange')).assertEqual(1);
    });
  });
}
