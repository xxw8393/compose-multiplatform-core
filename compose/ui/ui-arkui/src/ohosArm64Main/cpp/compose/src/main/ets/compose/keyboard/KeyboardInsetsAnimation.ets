/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { window } from '@kit.ArkUI';
import { Messenger } from '../messenger/Messenger';
import ComposeLogger from '../logger/ComposeLogger';

const MESSAGE = 'compose.ui:WindowInsets.imeAnimation';

interface KeyboardAnimationParameters {
  showing: boolean;
  animated: boolean;
  curve: number;
  duration: number;
  params: number[];
}

/** Sends system animation parameters once; Compose drives subsequent frames. */
export class KeyboardInsetsAnimation {
  private disposed: boolean = false;
  private readonly messenger: Messenger;

  constructor(messenger: Messenger) {
    this.messenger = messenger;
  }

  onKeyboardWillChange(info: window.KeyboardInfo, showing: boolean): void {
    if (this.disposed) {
      return;
    }
    const parameters = this.animationParameters(info, showing);
    if (parameters === undefined) {
      return;
    }
    try {
      this.messenger.send(MESSAGE, JSON.stringify(parameters));
    } catch (error) {
      ComposeLogger.w('KeyboardInsetsAnimation', `System animation unavailable: ${error}`);
    }
  }

  private animationParameters(info: window.KeyboardInfo, showing: boolean): KeyboardAnimationParameters | undefined {
    const result: KeyboardAnimationParameters = {
      showing: showing,
      animated: info.animated !== false,
      curve: window.WindowAnimationCurve.LINEAR,
      duration: 0,
      params: [],
    };
    if (!result.animated) {
      return result;
    }
    const config = info.config;
    if (config === undefined) {
      return undefined;
    }
    const duration = config.duration;
    const params = config.param;
    switch (config.curve) {
      case window.WindowAnimationCurve.LINEAR:
        if (!this.validDuration(duration)) {
          return undefined;
        }
        result.duration = duration!;
        break;
      case window.WindowAnimationCurve.CUBIC_BEZIER:
        if (!this.validDuration(duration) || !this.validParams(params) ||
          params![0] < 0 || params![0] > 1 || params![2] < 0 || params![2] > 1) {
          return undefined;
        }
        result.duration = duration!;
        result.params = params!;
        break;
      case window.WindowAnimationCurve.INTERPOLATION_SPRING:
        if (!this.validParams(params) || params![1] <= 0 || params![2] <= 0 || params![3] <= 0) {
          return undefined;
        }
        // Spring duration is determined by its physical parameters.
        result.params = params!;
        break;
      default:
        return undefined;
    }
    result.curve = config.curve;
    return result;
  }

  private validDuration(value: number | undefined): boolean {
    return value !== undefined && Number.isFinite(value) && value >= 0 && value <= 3000;
  }

  private validParams(params: number[] | undefined): boolean {
    return params !== undefined && params.length === 4 && params.every((value: number) => Number.isFinite(value));
  }

  dispose(): void {
    this.disposed = true;
  }
}
