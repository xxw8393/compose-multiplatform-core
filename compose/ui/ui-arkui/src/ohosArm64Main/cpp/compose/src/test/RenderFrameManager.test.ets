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

import { afterEach, describe, expect, it } from '@ohos/hypium';
import { LtpoVoteStatus } from '../main/ets/compose/RenderFrameManager';
import { LtpoTestHost } from './support/LtpoTestHost';

export default function renderFrameManagerTest() {
  describe('RenderFrameManager', () => {
    const hosts: LtpoTestHost[] = [];
    const createHost = (id: string = 'ltpo-' + hosts.length): LtpoTestHost => {
      const host = new LtpoTestHost(id);
      hosts.push(host);
      return host;
    };
    afterEach(() => {
      hosts.forEach((host: LtpoTestHost) => host.dispose());
      hosts.length = 0;
    });

    it('creation and frame requests without votes do not start DisplaySync', 0, () => {
      const host = createHost();
      host.manager.postFrameCallback();
      host.manager.enableFrameCallback(1);
      expect(host.calls).assertDeepEquals([]);
      expect(host.context.frameCount).assertEqual(1);
    });

    it('idle frame callbacks remain unvoted after four seconds', 0, () => {
      const host = createHost();
      host.manager.enableFrameCallback(1);
      host.manager.advance(4000);
      host.manager.postFrameCallback();
      host.manager.disableFrameCallback(1);
      expect(host.calls).assertDeepEquals([]);
      expect(host.context.frameCount).assertEqual(1);
    });

    it('withdrawn touch stays withdrawn while subsequent frames are requested', 0, () => {
      const host = createHost();
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(false);
      host.manager.advance(100);
      host.manager.postFrameCallback();
      host.manager.advance(2900);
      host.manager.postFrameCallback();
      host.manager.advance(1000);
      expect(host.calls).assertDeepEquals(['range:120', 'start', 'stop']);
      expect(host.context.frameCount).assertEqual(2);
    });

    it('disabling frame subscription preserves the active animation vote', 0, () => {
      const host = createHost();
      host.manager.voteAnimateFrameRate(90);
      host.manager.enableFrameCallback(1);
      host.manager.disableFrameCallback(1);
      expect(host.calls).assertDeepEquals(['range:90', 'start']);
      host.manager.advance(160);
      expect(host.lastCall).assertEqual('stop');
    });

    it('touch vote is deduplicated and withdrawal stops sync', 0, () => {
      const host = createHost();
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(false);
      expect(host.calls).assertDeepEquals(['range:120', 'start', 'stop']);
    });

    it('same 120 can restart after withdrawal', 0, () => {
      const host = createHost();
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(false);
      host.manager.voteTouchFrameRate(true);
      expect(host.calls).assertDeepEquals(['range:120', 'start', 'stop', 'range:120', 'start']);
    });

    it('business 60 overrides automatic 120 and release restores live touch', 0, () => {
      const host = createHost();
      host.manager.voteTouchFrameRate(true);
      host.manager.voteBusinessFrameRate(60);
      host.manager.voteTouchFrameRate(true);
      host.manager.voteBusinessFrameRate(0);
      expect(host.calls).assertDeepEquals(['range:120', 'start', 'range:60', 'start', 'range:120', 'start']);
    });

    it('touch expiry does not release business vote', 0, () => {
      const host = createHost();
      host.manager.voteBusinessFrameRate(60);
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(false);
      host.manager.advance(1000);
      expect(host.calls).assertDeepEquals(['range:60', 'start']);
      host.manager.voteBusinessFrameRate(0);
      expect(host.lastCall).assertEqual('stop');
    });

    it('touch release preserves animation until its original TTL', 0, () => {
      const host = createHost();
      host.manager.voteAnimateFrameRate(90);
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(false);
      expect(host.calls[host.calls.length - 2]).assertEqual('range:90');
      host.manager.advance(160);
      expect(host.lastCall).assertEqual('stop');
    });

    it('translate TTL still expires', 0, () => {
      const host = createHost();
      host.manager.voteTranslateVelocity(100, 1);
      expect(host.calls[0]).assertEqual('range:72');
      host.manager.advance(159);
      expect(host.calls.length).assertEqual(2);
      host.manager.advance(1);
      expect(host.lastCall).assertEqual('stop');
    });

    it('touch withdrawal restores the maximum live motion vote', 0, () => {
      const host = createHost();
      host.manager.voteTranslateVelocity(100, 1);
      host.manager.voteAnimateFrameRate(90);
      host.manager.voteTouchFrameRate(true);
      host.manager.advance(100);
      host.manager.voteTouchFrameRate(false);
      host.manager.voteAnimateFrameRate(0);
      expect(host.calls.filter(c => c.startsWith('range:'))).assertDeepEquals([
          'range:72', 'range:90', 'range:120', 'range:90', 'range:72'
      ]);
      expect(host.calls.filter(c => c === 'stop').length).assertEqual(0);
      host.manager.advance(60);
      expect(host.lastCall).assertEqual('stop');
    });

    it('hiding withdraws once without automatic fallback flash', 0, () => {
      const host = createHost();
      host.manager.voteAnimateFrameRate(90);
      host.manager.voteBusinessFrameRate(60);
      host.manager.setHostActive(false);
      const count = host.calls.length;
      host.manager.voteBusinessFrameRate(0);
      host.manager.voteTouchFrameRate(false);
      host.manager.voteAnimateFrameRate(120);
      host.manager.voteTranslateVelocity(100, 1);
      host.manager.advance(500);
      expect(host.calls.length).assertEqual(count);
      expect(host.lastCall).assertEqual('stop');
      host.manager.setHostActive(true);
      expect(host.calls.length).assertEqual(count);
    });

    it('business snapshot can be replayed while gate closed', 0, () => {
      const host = createHost();
      host.manager.setHostActive(false);
      host.manager.voteBusinessFrameRate(60);
      host.manager.voteTouchFrameRate(true);
      expect(host.calls.length).assertEqual(0);
      host.manager.setHostActive(true);
      expect(host.calls).assertDeepEquals(['range:60', 'start']);
    });

    it('frame callbacks continue after no-vote stop', 0, () => {
      const host = createHost();
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(false);
      host.manager.postFrameCallback();
      expect(host.context.frameCount).assertEqual(1);
      expect(host.lastCall).assertEqual('stop');
    });

    it('disabling frame subscription does not cancel business vote', 0, () => {
      const host = createHost();
      host.manager.voteBusinessFrameRate(60);
      host.manager.enableFrameCallback(1);
      host.manager.disableFrameCallback(1);
      expect(host.calls).assertDeepEquals(['range:60', 'start']);
    });

    it('dispose is idempotent and ignores subsequent work', 0, () => {
      const host = createHost();
      host.manager.voteAnimateFrameRate(90);
      host.manager.onDispose();
      host.manager.onDispose();
      host.manager.voteBusinessFrameRate(120);
      host.manager.voteTouchFrameRate(true);
      host.manager.postFrameCallback();
      host.manager.advance(200);
      expect(host.calls).assertDeepEquals(['range:90', 'start', 'stop']);
      expect(host.context.frameCount).assertEqual(0);
    });

    it('invalid native boundary votes are ignored', 0, () => {
      const host = createHost();
      for (const value of [NaN, Infinity, -1, 23, 121]) {
        host.manager.voteBusinessFrameRate(value);
      }
      host.manager.voteAnimateFrameRate(NaN);
      host.manager.voteTranslateVelocity(Infinity, 1);
      expect(host.calls).assertDeepEquals([]);
    });

    it('instances withdraw independently', 0, () => {
      const a = createHost();
      const b = createHost();
      a.manager.voteTouchFrameRate(true);
      b.manager.voteBusinessFrameRate(60);
      a.manager.voteTouchFrameRate(false);
      expect(b.calls).assertDeepEquals(['range:60', 'start']);
    });

    it('status subscription replays current state without starting or renewing votes', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      expect(states[states.length - 1].state).assertEqual('idle');
      host.manager.postFrameCallback();
      host.manager.postFrameCallback();
      expect(states.length).assertEqual(1);
      expect(host.calls).assertDeepEquals([]);
    });

    it('status retains last 120 and counts successful withdrawal once', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.manager.voteTouchFrameRate(true);
      expect(states[states.length - 1].currentFrameRate).assertEqual(120);
      expect(states[states.length - 1].source).assertEqual('touch');
      host.manager.voteTouchFrameRate(false);
      host.manager.voteTouchFrameRate(false);
      expect(states[states.length - 1].state).assertEqual('withdrawn');
      expect(states[states.length - 1].currentFrameRate).assertEqual(0);
      expect(states[states.length - 1].lastFrameRate).assertEqual(120);
      expect(states[states.length - 1].withdrawalCount).assertEqual(1);
      const replay: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { replay.push(s); });
      expect(replay[0].withdrawalCount).assertEqual(1);
    });

    it('business status stays at 60 when automatic touch expires', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.manager.voteBusinessFrameRate(60);
      host.manager.voteTouchFrameRate(true);
      host.manager.voteTouchFrameRate(false);
      expect(states[states.length - 1].currentFrameRate).assertEqual(60);
      expect(states[states.length - 1].source).assertEqual('business');
      expect(states[states.length - 1].withdrawalCount).assertEqual(0);
    });

    it('same FPS source change is observed without resubmitting the vote', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.manager.voteTouchFrameRate(true);
      host.manager.voteBusinessFrameRate(120);
      expect(states[states.length - 1].source).assertEqual('business');
      host.manager.voteBusinessFrameRate(0);
      expect(states[states.length - 1].source).assertEqual('touch');
      expect(host.calls.filter(c => c.startsWith('range:')).length).assertEqual(1);
    });

    it('observer failures and unsubscribe cannot interfere with voting', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe(() => { throw new Error('broken panel'); });
      const stop = host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.manager.voteBusinessFrameRate(60);
      expect(states[states.length - 1].currentFrameRate).assertEqual(60);
      const size = states.length;
      stop();
      stop();
      host.manager.voteBusinessFrameRate(0);
      expect(states.length).assertEqual(size);
      expect(host.lastCall).assertEqual('stop');
    });

    it('failed submission is never displayed as a successful 120 vote', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.sync.failStart = true;
      host.manager.voteTouchFrameRate(true);
      expect(states[states.length - 1].state).assertEqual('error');
      expect(states[states.length - 1].currentFrameRate).assertEqual(0);
      expect(states[states.length - 1].lastFrameRate).assertEqual(0);
      host.manager.voteTouchFrameRate(false);
      expect(states[states.length - 1].state).assertEqual('idle');
    });

    it('replacement and separate instance status remain isolated on disposal', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      const other: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.observe((s: LtpoVoteStatus) => { other.push(s); }, 'host-b');
      const replacement = createHost(host.id).manager;
      replacement.voteBusinessFrameRate(90);
      host.manager.onDispose();
      replacement.voteBusinessFrameRate(60);
      expect(states[states.length - 1].currentFrameRate).assertEqual(60);
      expect(other[other.length - 1].state).assertEqual('waiting');
      replacement.onDispose();
      expect(states[states.length - 1].state).assertEqual('disposed');
      const replay: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { replay.push(s); });
      expect(replay[0].state).assertEqual('waiting');
    });
    it('restoring the previous rate retries after the platform rejects a range', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.manager.voteBusinessFrameRate(60);
      host.sync.failRange = true;
      host.manager.voteBusinessFrameRate(120);
      expect(states[states.length - 1].state).assertEqual('error');
      host.sync.failRange = false;
      host.manager.voteBusinessFrameRate(60);
      expect(host.calls).assertDeepEquals(['range:60', 'start', 'range:120', 'range:60', 'start']);
      expect(states[states.length - 1].currentFrameRate).assertEqual(60);
      expect(states[states.length - 1].state).assertEqual('voting');
    });

    it('a partially applied range stays in error until resubmission succeeds', 0, () => {
      const host = createHost();
      const states: LtpoVoteStatus[] = [];
      host.observe((s: LtpoVoteStatus) => { states.push(s); });
      host.manager.voteBusinessFrameRate(60);
      host.sync.failStart = true;
      host.manager.voteBusinessFrameRate(120);
      host.manager.voteBusinessFrameRate(60);
      expect(states[states.length - 1].state).assertEqual('error');
      host.sync.failStart = false;
      host.manager.voteBusinessFrameRate(60);
      expect(host.calls).assertDeepEquals(['range:60', 'start', 'range:120', 'start',
        'range:60', 'start', 'range:60', 'start']);
      expect(states[states.length - 1].state).assertEqual('voting');
      expect(states[states.length - 1].currentFrameRate).assertEqual(60);
    });
  });
}
