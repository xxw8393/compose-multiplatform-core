/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
// Execute the real ArkTS Manager with Window/Messenger and a manual clock as platform doubles.
// TYPESCRIPT_PATH may point to a TypeScript package. This is not an ArkUI or native runtime test.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require(process.env.TYPESCRIPT_PATH || 'typescript');
const filename = process.argv[2] || path.resolve(__dirname,
  '../src/ohosArm64Main/cpp/compose/src/main/ets/compose/window/WindowStageManager.ets');
const code = ts.transpileModule(fs.readFileSync(filename, 'utf8').replace(/^import .+;.*$/gm, ''), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020 }
}).outputText;
const flush = async () => { for (let i = 0; i < 20; i++) await Promise.resolve(); };
const deferred = () => {
  let resolve;
  const promise = new Promise(r => { resolve = r; });
  return { promise, resolve };
};
function fixture(options = {}) {
  let asyncCalls = 0, propertyCalls = 0, nextTimer = 1;
  const timers = new Map(), delays = [], messages = [], requests = [], handlers = new Map();
  const listeners = new Map(), installs = new Map(), stageListeners = new Set();
  const platform = {
    WindowStageEventType: { SHOWN: 1, HIDDEN: 2, ACTIVE: 3, INACTIVE: 4, RESUMED: 5, PAUSED: 6 },
    RotationChangeType: { WINDOW_WILL_ROTATE: 0, WINDOW_DID_ROTATE: 1 },
    RectType: { RELATIVE_TO_SCREEN: 1 },
  };
  const win = {
    getWindowProperties() {
      propertyCalls++;
      return options.properties ? options.properties(propertyCalls) : { id: 31, displayRefreshRate: 120 };
    },
    getPreferredOrientation: () => requests.at(-1) ?? 1,
    setPreferredOrientation(value) { requests.push(value); return Promise.resolve(); },
    on(event, cb) {
      installs.set(event, (installs.get(event) || 0) + 1);
      if (options.unsupportedRotation && event === 'rotationChange') throw new Error('unsupported');
      if (!listeners.has(event)) listeners.set(event, new Set());
      listeners.get(event).add(cb);
    },
    off(event, cb) { listeners.get(event)?.delete(cb); },
  };
  const stage = {
    on(event, cb) { stageListeners.add(cb); },
    off(event, cb) { stageListeners.delete(cb); },
    getMainWindow() {
      asyncCalls++;
      return options.getWindow ? options.getWindow(asyncCalls, win) : Promise.resolve(win);
    },
    getMainWindowSync: () => win,
  };
  const exports = {};
  vm.runInNewContext(code, {
    exports, window: platform, ComposeLogger: { d() {}, i() {}, w() {}, e() {} },
    setTimeout(cb, delay) { const id = nextTimer++; timers.set(id, cb); delays.push(delay); return id; },
    clearTimeout(id) { timers.delete(id); },
  }, { filename });
  const messenger = {
    send(topic, value) { messages.push([topic, value]); options.onMessage?.(topic, value); },
    onReceive(topic, cb) { handlers.set(topic, cb); },
  };
  const manager = new exports.WindowStageManager(stage, messenger, { addObserver() {} });
  return {
    manager, timers, delays, messages, requests, listeners, installs, stageListeners,
    get asyncCalls() { return asyncCalls; },
    registration: () => messages.filter(([key]) => key.endsWith('.rotationRegistration')).map(([, v]) => v),
    id: () => handlers.get('compose.ui:WindowStage.getWindowId')(),
    preferred: () => handlers.get('compose.ui:WindowStage.getPreferredOrientation')(),
    request: v => handlers.get('compose.ui:WindowStage.setPreferredOrientation')(String(v)),
    event: v => [...stageListeners].forEach(cb => cb(v)),
    async retry() {
      assert.equal(timers.size, 1, 'exactly one recovery timer');
      const [id, cb] = timers.entries().next().value;
      timers.delete(id); cb(); await flush();
    },
  };
}
const failFirst = (n, win) => n === 1 ? Promise.reject(new Error('not ready')) : Promise.resolve(win);
const cases = [
  ['failed async acquisition recovers automatically without another query or UI event', async () => {
    const h = fixture({ getWindow: failFirst }); h.manager.aboutToAppear(); await flush();
    assert.deepEqual(h.registration(), []); await h.retry();
    assert.deepEqual(h.registration(), ['31,1']); assert.equal(h.timers.size, 0);
    h.request(2); assert.deepEqual(h.requests, [2]);
  }],
  ['initial synchronous throw also schedules recovery', async () => {
    const h = fixture({ getWindow: (n, w) => { if (n === 1) throw new Error('not ready'); return Promise.resolve(w); } });
    h.manager.aboutToAppear(); await flush(); await h.retry();
    assert.deepEqual(h.registration(), ['31,1']);
  }],
  ['initial ID query failure recovers automatically before installing listeners', async () => {
    const h = fixture({ properties: n => { if (n === 1) throw new Error('properties not ready'); return { id: 31 }; } });
    h.manager.aboutToAppear(); await flush();
    assert.equal(h.installs.size, 0); assert.deepEqual(h.registration(), []);
    await h.retry(); assert.deepEqual(h.registration(), ['31,1']);
    assert.equal(h.installs.get('rotationChange'), 1);
  }],
  ['invalid ID never registers and a later valid ID recovers', async () => {
    const h = fixture({ properties: n => ({ id: n === 1 ? -1 : 31 }) });
    h.manager.aboutToAppear(); await flush(); assert.deepEqual(h.registration(), []);
    await h.retry(); assert.deepEqual(h.registration(), ['31,1']);
  }],
  ['successful sync ID query after failure completes registration and cancels retry', async () => {
    const h = fixture({ getWindow: failFirst }); h.manager.aboutToAppear(); await flush();
    assert.equal(h.id(), '31'); assert.deepEqual(h.registration(), ['31,1']);
    assert.equal(h.timers.size, 0); assert.equal(h.asyncCalls, 1);
  }],
  ['successful sync ID query after properties failure completes registration', async () => {
    const h = fixture({ properties: n => { if (n === 1) throw new Error('properties not ready'); return { id: 31 }; } });
    h.manager.aboutToAppear(); await flush(); assert.equal(h.id(), '31');
    assert.deepEqual(h.registration(), ['31,1']); assert.equal(h.timers.size, 0);
  }],
  ['cached ID acquired during initial request does not prevent later sync recovery', async () => {
    let reject;
    const pending = new Promise((_, r) => { reject = r; });
    const h = fixture({ getWindow: () => pending }); h.manager.aboutToAppear();
    assert.equal(h.id(), '31'); assert.deepEqual(h.registration(), []);
    reject(new Error('async failure')); await flush();
    assert.equal(h.id(), '31'); assert.deepEqual(h.registration(), ['31,1']);
    assert.equal(h.timers.size, 0);
  }],
  ['preferred-orientation sync lookup can also complete readiness after failure', async () => {
    const h = fixture({ getWindow: failFirst }); h.manager.aboutToAppear(); await flush();
    assert.equal(h.preferred(), '1'); assert.deepEqual(h.registration(), ['31,1']);
  }],
  ['repeated appearance shares one request and never duplicates listeners', async () => {
    const second = deferred();
    const h = fixture({ getWindow: n => n === 1 ? Promise.reject(new Error('initial')) : second.promise });
    h.manager.aboutToAppear(); await flush();
    h.manager.aboutToAppear(); h.manager.aboutToAppear(); h.event(5);
    assert.equal(h.asyncCalls, 2); assert.equal(h.timers.size, 0);
    second.resolve({ getWindowProperties: () => ({ id: 31 }), on() {}, getPreferredOrientation: () => 1 });
    await flush(); assert.deepEqual(h.registration(), ['31,1']); assert.equal(h.stageListeners.size, 1);
  }],
  ['foreground event retries without parallel refresh-rate acquisition', async () => {
    const h = fixture({ getWindow: failFirst }); h.manager.aboutToAppear(); await flush();
    h.event(5); await flush(); assert.equal(h.asyncCalls, 2);
    assert.deepEqual(h.registration(), ['31,1']); assert.equal(h.timers.size, 0);
  }],
  ['participation changes during recovery publish only the latest participation', async () => {
    const pending = deferred();
    const h = fixture({ getWindow: (n, w) => n === 1 ? Promise.reject(new Error('initial')) : pending.promise });
    h.manager.aboutToAppear(); await flush();
    h.manager.setRotationParticipant(false); h.manager.setRotationParticipant(true); h.manager.setRotationParticipant(false);
    assert.equal(h.asyncCalls, 2);
    pending.resolve({ getWindowProperties: () => ({ id: 31 }), on() {} }); await flush();
    assert.deepEqual(h.registration(), ['31,0']);
  }],
  ['pre-appearance sync queries do not register or start retry work', async () => {
    const h = fixture(); h.manager.setRotationParticipant(false);
    assert.equal(h.id(), '31'); assert.deepEqual(h.registration(), []);
    assert.equal(h.asyncCalls, 0); assert.equal(h.timers.size, 0); assert.equal(h.installs.size, 0);
    h.manager.aboutToAppear(); await flush(); assert.deepEqual(h.registration(), ['31,0']);
  }],
  ['initial in-flight async attachment is not bypassed by synchronous queries', async () => {
    const pending = deferred();
    const h = fixture({ getWindow: () => pending.promise }); h.manager.aboutToAppear();
    assert.equal(h.id(), '31'); assert.equal(h.preferred(), '1');
    assert.deepEqual(h.registration(), []); assert.equal(h.installs.size, 0);
    pending.resolve({ getWindowProperties: () => ({ id: 31 }), on() {} }); await flush();
    assert.deepEqual(h.registration(), ['31,1']);
  }],
  ['reentrant initialization during window-ID delivery does not duplicate attachment', async () => {
    let h;
    h = fixture({ onMessage: topic => { if (topic.endsWith('.onWindowId')) h.manager.aboutToAppear(); } });
    h.manager.aboutToAppear(); await flush();
    assert.equal(h.asyncCalls, 1); assert.equal(h.installs.get('rotationChange'), 1);
    assert.deepEqual(h.registration(), ['31,1']);
  }],
  ['retirement during window-ID delivery prevents listeners and positive registration', async () => {
    let h;
    h = fixture({ onMessage: topic => { if (topic.endsWith('.onWindowId')) h.manager.aboutToDisappear(); } });
    h.manager.aboutToAppear(); await flush();
    assert.deepEqual(h.registration(), ['31,-1']); assert.equal(h.installs.size, 0);
    assert.equal(h.timers.size, 0); assert.equal(h.id(), '');
  }],
  ['retirement cancels scheduled recovery and ignores an already queued timer callback', async () => {
    const h = fixture({ getWindow: failFirst }); h.manager.aboutToAppear(); await flush();
    const late = [...h.timers.values()][0]; assert.equal(typeof late, 'function');
    h.manager.aboutToDisappear(); assert.equal(h.timers.size, 0); late(); await flush();
    assert.equal(h.asyncCalls, 1); assert.deepEqual(h.registration(), []);
    h.manager.aboutToAppear(); h.manager.setRotationParticipant(true);
    assert.equal(h.asyncCalls, 1);
  }],
  ['retirement ignores successful completion of an in-flight recovery request', async () => {
    const second = deferred();
    const h = fixture({ getWindow: n => n === 1 ? Promise.reject(new Error('initial')) : second.promise });
    h.manager.aboutToAppear(); await flush(); await h.retry();
    h.manager.aboutToDisappear();
    second.resolve({ getWindowProperties: () => ({ id: 31 }), on() { throw new Error('must not attach'); } });
    await flush(); assert.deepEqual(h.registration(), []); assert.equal(h.timers.size, 0);
  }],
  ['repeated failure uses one timer with capped backoff and cleans up on retirement', async () => {
    const h = fixture({ getWindow: () => Promise.reject(new Error('still unavailable')) });
    h.manager.aboutToAppear(); await flush();
    for (let i = 0; i < 5; i++) await h.retry();
    assert.deepEqual(h.delays, [250, 500, 1000, 2000, 2000, 2000]);
    assert.equal(h.timers.size, 1); assert.equal(h.asyncCalls, 6);
    h.manager.aboutToDisappear(); assert.equal(h.timers.size, 0);
  }],
  ['reentrant request after recovered registration occurs once with listeners installed', async () => {
    let h;
    h = fixture({ getWindow: failFirst, onMessage: (topic, value) => {
      if (topic.endsWith('.rotationRegistration') && value === '31,1') {
        assert.equal(h.installs.get('windowSizeChange'), 1);
        assert.equal(h.installs.get('rotationChange'), 1); h.request(2);
      }
    } });
    h.manager.aboutToAppear(); await flush(); await h.retry(); h.manager.aboutToAppear(); h.id(); h.event(5); await flush();
    assert.deepEqual(h.registration(), ['31,1']); assert.deepEqual(h.requests, [2]);
    assert.equal(h.installs.get('rotationChange'), 1);
  }],
  ['unsupported rotation listener does not keep retrying a valid registered window', async () => {
    const h = fixture({ getWindow: failFirst, unsupportedRotation: true });
    h.manager.aboutToAppear(); await flush(); await h.retry();
    assert.deepEqual(h.registration(), ['31,1']); assert.equal(h.timers.size, 0);
    h.manager.aboutToAppear(); assert.equal(h.installs.get('rotationChange'), 1);
  }],
];
(async () => {
  let failed = 0;
  for (const [name, run] of cases) {
    try { await run(); console.log('PASS', name); }
    catch (error) { failed++; console.error('FAIL', name, String(error)); }
  }
  console.log('COMPLETE passed=' + (cases.length - failed) + ' failed=' + failed);
  process.exitCode = failed ? 1 : 0;
})();
