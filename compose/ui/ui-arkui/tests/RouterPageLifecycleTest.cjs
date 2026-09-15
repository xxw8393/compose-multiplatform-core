/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
// Run with Node.js and TYPESCRIPT_PATH pointing to a TypeScript package.
// Transpiles the real Host; platform services are test doubles, not ArkUI runtime.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require(process.env.TYPESCRIPT_PATH || 'typescript');
const source = process.argv[2] || path.resolve(__dirname, '../src/ohosArm64Main/cpp/compose/src/main/ets/compose/ComposeComponentHost.ets');
const code = fs.readFileSync(source, 'utf8').replace(/^import .+;.*$/gm, '');
const SHOW = 2, HIDE = 3;
function fixture(query, options = {}) {
  const events = [], listeners = new Set();
  let retiredListener;
  const empty = () => {};
  class Lifecycle { prepareForAppear() {} aboutToDisappear() {} }
  class Services {
    messenger = {};
    init() {}
    dispose() {}
  }
  const exports = {};
  const observer = { RouterPageState: { ON_PAGE_SHOW: SHOW, ON_PAGE_HIDE: HIDE } };
  const platform = { exports, observer, router: { getState: () => ({ path: 'pages/', name: 'Room' }) },
    ArkUIRootView: class {}, ComponentLifecycleImpl: Lifecycle, ComposeMessengerServices: Services,
    RotateScreenManager: class {}, ControllerManager: { setInstance: empty },
    initLocaleAndStringProviders: () => ({}),
    ComposeLogger: { i: empty, w: empty }, window: { WindowStageEventType: {} } };
  const result = ts.transpileModule(code, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020 } });
  vm.runInNewContext(result.outputText, platform, { filename: source });
  const host = new exports.ComposeComponentHost();
  const controller = { onPageShow: () => events.push('show'), onPageHide: () => events.push('hide'),
    init: empty, registerLocaleAndStringProvider: empty, initContext: empty, initUIContext: empty, aboutToAppear: empty };
  const ui = { getUIObserver: () => ({
    on: (_, cb) => { listeners.add(cb); retiredListener = cb; },
    off: (_, cb) => { if (options.reentrantOff) cb(page('a', HIDE)); listeners.delete(cb); }
  }) };
  const ability = { getApplicationContext: () => ({ on: () => 1, off: empty }) };
  const appear = (resolver = query) => host.onAppear('host', controller, ui, ability, undefined, exports.ComposeLifecycleMode.RouterPageAuto, undefined, empty, empty, false, resolver);
  appear();
  return { host, events, appear, emit: p => [...listeners].forEach(cb => cb(p)), late: p => retiredListener(p), listeners };
}
const page = (id, state = SHOW, route = 'pages/Room.js') => ({ pageId: id, state, path: route });
const cases = [
  ['recorded directory/full-path mismatch does not drop owner hide', () => {
    const f = fixture(() => page('a')); f.events.length = 0;
    f.emit(page('a', HIDE)); assert.deepEqual(f.events, ['hide']);
  }],
  ['same route instances remain independent', () => {
    const a = fixture(() => page('a')), b = fixture(() => page('b'));
    a.events.length = b.events.length = 0;
    a.emit(page('b', HIDE)); b.emit(page('b', HIDE));
    assert.deepEqual(a.events, []); assert.deepEqual(b.events, ['hide']);
  }],
  ['foreign show cannot reactivate a hidden owner', () => {
    const f = fixture(() => page('a', HIDE)); f.events.length = 0;
    f.emit(page('b', SHOW, 'pages/Other.js')); assert.deepEqual(f.events, []);
    f.emit(page('a', SHOW)); assert.deepEqual(f.events, ['show']);
  }],
  ['non-visibility events do not change visibility', () => {
    const f = fixture(() => page('a')); f.events.length = 0;
    f.emit(page('a', 0)); f.emit(page('a', 1)); assert.deepEqual(f.events, []);
  }],
  ['unresolved owner does not adopt the first broadcast event', () => {
    const f = fixture(() => undefined);
    f.emit(page('foreign', HIDE)); f.emit(page('foreign', SHOW)); assert.deepEqual(f.events, []);
  }],
  ['node built later binds its own page and catches up hidden state', () => {
    let owner;
    const f = fixture(() => owner);
    f.emit(page('foreign', SHOW));
    owner = page('a', HIDE); f.host.syncRouterPage(); assert.deepEqual(f.events, ['hide']);
    f.emit(page('a', SHOW)); assert.deepEqual(f.events, ['hide', 'show']);
  }],
  ['empty page ID does not authorize event forwarding', () => {
    const f = fixture(() => page('')); f.emit(page('', HIDE)); assert.deepEqual(f.events, []);
  }],
  ['insert into already hidden owner synchronizes immediately', () => {
    const f = fixture(() => page('a', HIDE)); assert.deepEqual(f.events, ['hide']);
  }],
  ['query exception can recover after node attachment', () => {
    let ready = false;
    const f = fixture(() => { if (!ready) throw new Error('not attached'); return page('a'); });
    assert.deepEqual(f.events, []); ready = true; f.host.syncRouterPage();
    assert.deepEqual(f.events, ['show']);
  }],
  ['snapshot plus duplicate events notify only once per visibility change', () => {
    const f = fixture(() => page('a')); f.host.syncRouterPage(); f.emit(page('a')); f.emit(page('a', HIDE)); f.emit(page('a', HIDE));
    assert.deepEqual(f.events, ['show', 'hide']);
  }],
  ['same page ID survives path spelling differences', () => {
    const f = fixture(() => page('a')); f.events.length = 0;
    f.emit(page('a', HIDE, 'pages/Room')); assert.deepEqual(f.events, ['hide']);
  }],
  ['disposal ignores synchronous off callback and queued callback', () => {
    const f = fixture(() => page('a'), { reentrantOff: true }); f.events.length = 0;
    f.host.onDisappear(); f.late(page('a', HIDE)); f.host.syncRouterPage();
    assert.deepEqual(f.events, []); assert.equal(f.listeners.size, 0);
  }],
  ['next component lifecycle resets owner and initial visibility', () => {
    const f = fixture(() => page('a')); f.host.onDisappear(); f.events.length = 0;
    f.appear(() => page('b', HIDE)); f.emit(page('a', SHOW)); f.emit(page('b', SHOW));
    assert.deepEqual(f.events, ['hide', 'show']);
  }],
  ['late binding during an owner event does not duplicate hide', () => {
    let owner;
    const f = fixture(() => owner); owner = page('a', HIDE); f.emit(page('a', HIDE));
    assert.deepEqual(f.events, ['hide']);
  }],
];
let failures = 0;
for (const [name, test] of cases) {
  try { test(); console.log('PASS', name); }
  catch (error) { failures++; console.error('FAIL', name, String(error)); }
}
console.log('COMPLETE passed=' + (cases.length-failures) + ' failed=' + failures);
process.exitCode = failures ? 1 : 0;
