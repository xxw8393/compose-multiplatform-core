/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { describe, expect, it } from '@ohos/hypium';
import { Matrix4 } from '@kit.ArkUI';
import { NodeStatusModify } from '../main/ets/compose/ComposeNode';

class RecordingContext {
  readonly durations: number[] = [];

  animateTo(options: AnimateParam, apply: () => void): void {
    this.durations.push(options.duration ?? -1);
    apply();
  }
}

class TranslationNode {
  transform: Matrix4 = matrixAt(0);
  translationUIContext?: UIContext;
  translationEndTime?: number;
  opacity: number = 1;
}

function matrixAt(x: number): Matrix4 {
  return [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, 0, 0, 1];
}

// Mirror the named properties that Fusion writes through NAPI.
function batch(modify: NodeStatusModify, node: TranslationNode, op: number, numbers: number[]): void {
  Reflect.set(modify, 'opArray', new Int32Array([op, 13]));
  Reflect.set(modify, 'nodeArray', [node, node]);
  Reflect.set(modify, 'numberArray', new Float32Array(numbers.concat([0.25])));
}

export default function nativeTranslationTest() {
  describe('NativeTranslation', () => {
    it('uses the current batch host and consumes duration before the matrix', 0, () => {
      const modify = new NodeStatusModify();
      expect(Reflect.has(modify, 'animationHost')).assertTrue();
      const host = new TranslationNode();
      const context = new RecordingContext();
      host.translationUIContext = context as Object as UIContext;
      const node = new TranslationNode();
      Reflect.set(modify, 'animationHost', host);
      batch(modify, node, 18, [1, 2].concat(matrixAt(-80)));
      modify.doModify();
      expect(context.durations).assertDeepEquals([65538]);
      expect(node.translationEndTime !== undefined).assertTrue();
      expect(node.transform[12]).assertEqual(-80);
      expect(node.opacity).assertEqual(0.25);

      batch(modify, node, 18, [0, 500].concat(matrixAt(40)));
      modify.doModify();
      expect(context.durations).assertDeepEquals([65538]);
      expect(node.transform[12]).assertEqual(40);
      expect(node.translationEndTime).assertUndefined();
    });

    it('interrupts a live translation once even at the same target', 0, () => {
      const modify = new NodeStatusModify();
      const host = new TranslationNode();
      const context = new RecordingContext();
      host.translationUIContext = context as Object as UIContext;
      const node = new TranslationNode();
      node.transform = matrixAt(120);
      node.translationEndTime = Number.MAX_SAFE_INTEGER;
      Reflect.set(modify, 'animationHost', host);
      batch(modify, node, 6, matrixAt(120));
      modify.doModify();
      expect(context.durations).assertDeepEquals([0, 0]);
      expect(node.translationEndTime).assertUndefined();
      expect(node.transform[12]).assertEqual(120);
      expect(node.opacity).assertEqual(0.25);

      Reflect.set(modify, 'animationHost', host);
      batch(modify, node, 6, matrixAt(64));
      modify.doModify();
      expect(context.durations).assertDeepEquals([0, 0]);
      expect(node.transform[12]).assertEqual(64);
    });

    it('applies a normal transform directly after expiry', 0, () => {
      const modify = new NodeStatusModify();
      const host = new TranslationNode();
      const context = new RecordingContext();
      host.translationUIContext = context as Object as UIContext;
      const node = new TranslationNode();
      node.translationEndTime = 0;
      Reflect.set(modify, 'animationHost', host);
      batch(modify, node, 6, matrixAt(72));
      modify.doModify();
      expect(context.durations.length).assertEqual(0);
      expect(node.translationEndTime).assertUndefined();
      expect(node.transform[12]).assertEqual(72);
    });

    it('accepts the legacy operation, context argument and zero-duration stop', 0, () => {
      const modify = new NodeStatusModify();
      const context = new RecordingContext();
      const node = new TranslationNode();
      Reflect.set(modify, 'animatedTransformOp', 19);
      batch(modify, node, 19, [0, 8000].concat(matrixAt(-80)));
      modify.doModify(context as Object as UIContext);
      batch(modify, node, 19, [0, 0].concat(matrixAt(120)));
      modify.doModify(context as Object as UIContext);
      expect(context.durations).assertDeepEquals([8000, 0, 0]);
      expect(node.transform[12]).assertEqual(120);
      expect(node.opacity).assertEqual(0.25);
      expect(node.translationEndTime).assertUndefined();
    });
  });
}
