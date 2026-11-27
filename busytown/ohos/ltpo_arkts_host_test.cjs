// Copyright (c) 2026 Huawei Device Co., Ltd.
// SPDX-License-Identifier: Apache-2.0
// 执行真实投票管理器；仅模拟系统接口、日志和时钟。正式 ArkTS 编译另由 HAP 构建验证。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert/strict');
const path = require('path');
const sdk = process.env.OHOS_SDK_HOME || '/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony';
const ts = require(path.join(sdk, 'ets/build-tools/ets-loader/node_modules/typescript'));
const root = path.resolve(__dirname, '../..');
const source = fs.readFileSync(root + '/compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets', 'utf8');
const js = ts.transpileModule(source, {
    compilerOptions: {
        target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS
    }, reportDiagnostics: true
});
assert.equal(js.diagnostics.length, 0);
let passed = 0;
function fixture() {
    let now = 0, nextId = 1;
    const timers = new Map(), calls = [], frames = [];
    const sync = {
        setExpectedFrameRateRange: range => calls.push(['range', range.expected]), start: () => calls.push(['start']), stop: () => calls.push(['stop'])
    };
    const sandbox = {
        exports: {}, require: id => {
            if (id === '@kit.ArkUI')
                return {
                    FrameCallback: class {
                    }
                };
            if (id === '@kit.PerformanceAnalysisKit')
                return {
                    hilog: {
                        info() {
                        }, error() {
                        }
                    }, hiTraceMeter: {
                        startTrace() {
                        }, finishTrace() {
                        }
                    }
                };
            if (id === './LtpoDiagnosticsConfig')
                return {
                    LTPO_DIAGNOSTICS_ENABLED: false
                };
            throw new Error('Unexpected runtime import: ' + id);
        }, setTimeout: (cb, delay) => {
            const id = nextId++;
            timers.set(id, {
                at: now + delay, cb
            });
            return id;
        }, clearTimeout: id => timers.delete(id)
    };
    vm.runInNewContext(js.outputText, sandbox);
    const manager = new sandbox.exports.RenderFrameManager({
        postFrameCallback: callback => frames.push(callback)
    }, sync);
    manager.setControllerId('host-a');
    return {
        manager, calls, frames, sync, managerType: sandbox.exports.RenderFrameManager,
        observe(listener, id = 'host-a') { return sandbox.exports.RenderFrameManager.observeVotes(id, listener); },
        advance(ms) {
            now += ms;
            for (const [id, t] of [...timers]) {
                if (t.at <= now) {
                    timers.delete(id);
                    t.cb();
                }
            }
        }
    };
}
function test(name, body) {
    body();
    passed++;
    console.log('PASS ' + name);
}
test('creation and frame requests without votes do not start DisplaySync', () => {
    const f = fixture();
    f.manager.postFrameCallback();
    f.manager.enableFrameCallback(1);
    assert.deepEqual(f.calls, []);
    assert.equal(f.frames.length, 1);
});
test('idle frame callbacks remain unvoted after four seconds', () => {
    const f = fixture();
    f.manager.enableFrameCallback(1);
    f.advance(4000);
    f.manager.postFrameCallback();
    f.manager.disableFrameCallback(1);
    assert.deepEqual(f.calls, []);
    assert.equal(f.frames.length, 1);
});
test('withdrawn touch stays withdrawn while subsequent frames are requested', () => {
    const f = fixture();
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(false);
    f.advance(100);
    f.manager.postFrameCallback();
    f.advance(2900);
    f.manager.postFrameCallback();
    f.advance(1000);
    assert.deepEqual(f.calls, [['range', 120], ['start'], ['stop']]);
    assert.equal(f.frames.length, 2);
});
test('disabling frame subscription preserves the active animation vote', () => {
    const f = fixture();
    f.manager.voteAnimateFrameRate(90);
    f.manager.enableFrameCallback(1);
    f.manager.disableFrameCallback(1);
    assert.deepEqual(f.calls, [['range', 90], ['start']]);
    f.advance(160);
    assert.deepEqual(f.calls.at(-1), ['stop']);
});
test('touch vote is deduplicated and withdrawal stops sync', () => {
    const f = fixture();
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(false);
    assert.deepEqual(f.calls, [['range', 120], ['start'], ['stop']]);
});
test('same 120 can restart after withdrawal', () => {
    const f = fixture();
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(false);
    f.manager.voteTouchFrameRate(true);
    assert.deepEqual(f.calls, [['range', 120], ['start'], ['stop'], ['range', 120], ['start']]);
});
test('business 60 overrides automatic 120 and release restores live touch', () => {
    const f = fixture();
    f.manager.voteTouchFrameRate(true);
    f.manager.voteBusinessFrameRate(60);
    f.manager.voteTouchFrameRate(true);
    f.manager.voteBusinessFrameRate(0);
    assert.deepEqual(f.calls, [['range', 120], ['start'], ['range', 60], ['start'], ['range', 120], ['start']]);
});
test('touch expiry does not release business vote', () => {
    const f = fixture();
    f.manager.voteBusinessFrameRate(60);
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(false);
    f.advance(1000);
    assert.deepEqual(f.calls, [['range', 60], ['start']]);
    f.manager.voteBusinessFrameRate(0);
    assert.deepEqual(f.calls.at(-1), ['stop']);
});
test('touch release preserves animation until its original TTL', () => {
    const f = fixture();
    f.manager.voteAnimateFrameRate(90);
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(false);
    assert.deepEqual(f.calls.at(-2), ['range', 90]);
    f.advance(160);
    assert.deepEqual(f.calls.at(-1), ['stop']);
});
test('translate TTL still expires', () => {
    const f = fixture();
    f.manager.voteTranslateVelocity(100, 1);
    assert.deepEqual(f.calls[0], ['range', 72]);
    f.advance(159);
    assert.equal(f.calls.length, 2);
    f.advance(1);
    assert.deepEqual(f.calls.at(-1), ['stop']);
});
test('touch withdrawal restores the maximum live motion vote', () => {
    const f = fixture();
    f.manager.voteTranslateVelocity(100, 1);
    f.manager.voteAnimateFrameRate(90);
    f.manager.voteTouchFrameRate(true);
    f.advance(100);
    f.manager.voteTouchFrameRate(false);
    f.manager.voteAnimateFrameRate(0);
    assert.deepEqual(f.calls.filter(c => c[0] === 'range'), [
        ['range', 72], ['range', 90], ['range', 120], ['range', 90], ['range', 72]
    ]);
    assert.equal(f.calls.filter(c => c[0] === 'stop').length, 0);
    f.advance(60);
    assert.deepEqual(f.calls.at(-1), ['stop']);
});
test('hiding withdraws once without automatic fallback flash', () => {
    const f = fixture();
    f.manager.voteAnimateFrameRate(90);
    f.manager.voteBusinessFrameRate(60);
    f.manager.setHostActive(false);
    const count = f.calls.length;
    f.manager.voteBusinessFrameRate(0);
    f.manager.voteTouchFrameRate(false);
    f.manager.voteAnimateFrameRate(120);
    f.manager.voteTranslateVelocity(100, 1);
    f.advance(500);
    assert.equal(f.calls.length, count);
    assert.deepEqual(f.calls.at(-1), ['stop']);
    f.manager.setHostActive(true);
    assert.equal(f.calls.length, count);
});
test('business snapshot can be replayed while gate closed', () => {
    const f = fixture();
    f.manager.setHostActive(false);
    f.manager.voteBusinessFrameRate(60);
    f.manager.voteTouchFrameRate(true);
    assert.equal(f.calls.length, 0);
    f.manager.setHostActive(true);
    assert.deepEqual(f.calls, [['range', 60], ['start']]);
});
test('frame callbacks continue after no-vote stop', () => {
    const f = fixture();
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(false);
    f.manager.postFrameCallback();
    assert.equal(f.frames.length, 1);
    assert.deepEqual(f.calls.at(-1), ['stop']);
});
test('disabling frame subscription does not cancel business vote', () => {
    const f = fixture();
    f.manager.voteBusinessFrameRate(60);
    f.manager.enableFrameCallback(1);
    f.manager.disableFrameCallback(1);
    assert.deepEqual(f.calls, [['range', 60], ['start']]);
});
test('dispose is idempotent and ignores subsequent work', () => {
    const f = fixture();
    f.manager.voteAnimateFrameRate(90);
    f.manager.onDispose();
    f.manager.onDispose();
    f.manager.voteBusinessFrameRate(120);
    f.manager.voteTouchFrameRate(true);
    f.manager.postFrameCallback();
    f.advance(200);
    assert.deepEqual(f.calls, [['range', 90], ['start'], ['stop']]);
    assert.equal(f.frames.length, 0);
});
test('invalid native boundary votes are ignored', () => {
    const f = fixture();
    for (const value of [NaN, Infinity, -1, 23, 121])
        f.manager.voteBusinessFrameRate(value);
    f.manager.voteAnimateFrameRate(NaN);
    f.manager.voteTranslateVelocity(Infinity, 1);
    assert.deepEqual(f.calls, []);
});
test('instances withdraw independently', () => {
    const a = fixture(), b = fixture();
    a.manager.voteTouchFrameRate(true);
    b.manager.voteBusinessFrameRate(60);
    a.manager.voteTouchFrameRate(false);
    assert.deepEqual(b.calls, [['range', 60], ['start']]);
});
test('status subscription replays current state without starting or renewing votes', () => {
    const f = fixture(), states = [];
    f.observe(s => states.push(s));
    assert.equal(states.at(-1).state, 'idle');
    f.manager.postFrameCallback();
    f.manager.postFrameCallback();
    assert.equal(states.length, 1);
    assert.deepEqual(f.calls, []);
});
test('status retains last 120 and counts successful withdrawal once', () => {
    const f = fixture(), states = [];
    f.observe(s => states.push(s));
    f.manager.voteTouchFrameRate(true);
    assert.equal(states.at(-1).currentFrameRate, 120);
    assert.equal(states.at(-1).source, 'touch');
    f.manager.voteTouchFrameRate(false);
    f.manager.voteTouchFrameRate(false);
    assert.equal(states.at(-1).state, 'withdrawn');
    assert.equal(states.at(-1).currentFrameRate, 0);
    assert.equal(states.at(-1).lastFrameRate, 120);
    assert.equal(states.at(-1).withdrawalCount, 1);
    const replay = [];
    f.observe(s => replay.push(s));
    assert.equal(replay[0].withdrawalCount, 1);
});
test('business status stays at 60 when automatic touch expires', () => {
    const f = fixture(), states = [];
    f.observe(s => states.push(s));
    f.manager.voteBusinessFrameRate(60);
    f.manager.voteTouchFrameRate(true);
    f.manager.voteTouchFrameRate(false);
    assert.equal(states.at(-1).currentFrameRate, 60);
    assert.equal(states.at(-1).source, 'business');
    assert.equal(states.at(-1).withdrawalCount, 0);
});
test('same FPS source change is observed without resubmitting the vote', () => {
    const f = fixture(), states = [];
    f.observe(s => states.push(s));
    f.manager.voteTouchFrameRate(true);
    f.manager.voteBusinessFrameRate(120);
    assert.equal(states.at(-1).source, 'business');
    f.manager.voteBusinessFrameRate(0);
    assert.equal(states.at(-1).source, 'touch');
    assert.equal(f.calls.filter(c => c[0] === 'range').length, 1);
});
test('observer failures and unsubscribe cannot interfere with voting', () => {
    const f = fixture(), states = [];
    f.observe(() => { throw new Error('broken panel'); });
    const stop = f.observe(s => states.push(s));
    f.manager.voteBusinessFrameRate(60);
    assert.equal(states.at(-1).currentFrameRate, 60);
    const size = states.length;
    stop(); stop();
    f.manager.voteBusinessFrameRate(0);
    assert.equal(states.length, size);
    assert.equal(f.calls.at(-1)[0], 'stop');
});
test('failed submission is never displayed as a successful 120 vote', () => {
    const f = fixture(), states = [];
    f.observe(s => states.push(s));
    f.sync.start = () => { throw new Error('platform rejected start'); };
    f.manager.voteTouchFrameRate(true);
    assert.equal(states.at(-1).state, 'error');
    assert.equal(states.at(-1).currentFrameRate, 0);
    assert.equal(states.at(-1).lastFrameRate, 0);
    f.manager.voteTouchFrameRate(false);
    assert.equal(states.at(-1).state, 'idle');
});
test('replacement and separate instance status remain isolated on disposal', () => {
    const f = fixture(), states = [], other = [];
    f.observe(s => states.push(s));
    f.observe(s => other.push(s), 'host-b');
    const replacement = new f.managerType({ postFrameCallback() {} }, f.sync);
    replacement.setControllerId('host-a');
    replacement.voteBusinessFrameRate(90);
    f.manager.onDispose();
    replacement.voteBusinessFrameRate(60);
    assert.equal(states.at(-1).currentFrameRate, 60);
    assert.equal(other.at(-1).state, 'waiting');
    replacement.onDispose();
    assert.equal(states.at(-1).state, 'disposed');
    const replay = [];
    f.observe(s => replay.push(s));
    assert.equal(replay[0].state, 'waiting');
});
console.log(`OK ${passed} tests; real RenderFrameManager source with mocked platform boundary`);
