/*
 * Copyright 2026 Eazytec Co., Ltd.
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

import inputDevice from '@ohos.multimodalInput.inputDevice';
import { deviceInfo } from '@kit.BasicServicesKit';
import { Messenger } from '../messenger/Messenger';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = 'PhysicalKeyboardManager';
const MSG_PHYSICAL_KEYBOARD_CHANGED = 'compose.ui:PhysicalKeyboard.changed';
const MSG_INPUT_DEVICE_CHANGED = 'compose.ui:InputDevice.changed';
const KEYCODE_A: number = 2017;
const KEYCODE_Q: number = 2033;
const KEYCODE_SPACE: number = 2050;
const ALPHABETIC_PROBE_KEYS: number[] = [KEYCODE_A, KEYCODE_Q, KEYCODE_SPACE];

interface PhysicalKeyboardDeviceChange {
  type: string;
  deviceId: number;
}

interface DeviceSnapshot {
  id: number;
  info: inputDevice.InputDeviceData;
}

export class PhysicalKeyboardManager {
  private messenger: Messenger;
  private connected: boolean = false;
  private disposed: boolean = false;
  private listening: boolean = false;
  private generation: number = 0;
  private changeListener = (data: PhysicalKeyboardDeviceChange): void => {
    this.onDeviceChange(data);
  };

  constructor(messenger: Messenger) {
    this.messenger = messenger;
  }

  aboutToAppear(): void {
    if (this.listening) {
      return;
    }
    this.disposed = false;
    const generation = ++this.generation;
    this.scanDevices().then((connected: boolean) => {
      if (!this.disposed && generation === this.generation) {
        this.updateConnected(connected);
      }
    }).catch((e: Error) => {
      if (!this.disposed) {
        ComposeLogger.w(TAG, `Initial scan failed: ${e}`);
      }
    });
    try {
      inputDevice.on('change', this.changeListener);
      this.listening = true;
    } catch (e) {
      ComposeLogger.w(TAG, `Failed to register inputDevice change listener: ${e}`);
    }
  }

  aboutToDisappear(): void {
    if (this.disposed) {
      return;
    }
    this.disposed = true;
    ++this.generation;
    if (this.listening) {
      try {
        inputDevice.off('change', this.changeListener);
      } catch (e) {
        ComposeLogger.w(TAG, `Failed to unregister inputDevice change listener: ${e}`);
      }
    }
    this.listening = false;
  }

  private async onDeviceChange(_data: PhysicalKeyboardDeviceChange): Promise<void> {
    // A newer device event invalidates every older in-flight scan. This prevents a slow snapshot
    // taken before hotplug from overwriting the latest connected state.
    const generation = ++this.generation;
    try {
      const connected: boolean = await this.scanDevices();
      if (this.disposed || generation !== this.generation) {
        return;
      }
      this.updateConnected(connected);
      this.messenger.send(MSG_INPUT_DEVICE_CHANGED, '1');
    } catch (e) {
      if (!this.disposed) {
        ComposeLogger.w(TAG, `Device change handling failed: ${e}`);
      }
    }
  }

  private async scanDevices(): Promise<boolean> {
    const ids: number[] = await inputDevice.getDeviceList();
    const snapshots: DeviceSnapshot[] = [];
    for (let i = 0; i < ids.length; ++i) {
      const id: number = ids[i];
      try {
        const info: inputDevice.InputDeviceData = await inputDevice.getDeviceInfo(id);
        snapshots.push({ id: id, info: info });
      } catch (e) {
        ComposeLogger.w(TAG, `Skip device id=${id} getDeviceInfo: ${e}`);
      }
    }

    const mouseVendorProducts: Set<string> = new Set();
    for (let i = 0; i < snapshots.length; ++i) {
      const info: inputDevice.InputDeviceData = snapshots[i].info;
      const sources: string[] = info.sources ?? [];
      const vendor: number = info.vendor ?? 0;
      const product: number = info.product ?? 0;
      if (sources.indexOf('mouse') >= 0 && vendor > 0 && product > 0) {
        mouseVendorProducts.add(`${vendor}:${product}`);
      }
    }

    for (let i = 0; i < snapshots.length; ++i) {
      const snapshot: DeviceSnapshot = snapshots[i];
      if (await this.isRealAlphabeticKeyboard(snapshot.id, snapshot.info, mouseVendorProducts)) {
        return true;
      }
    }
    return false;
  }

  private async isRealAlphabeticKeyboard(
    deviceId: number,
    info: inputDevice.InputDeviceData,
    mouseVendorProducts: Set<string>,
  ): Promise<boolean> {
    const sources: string[] = info.sources ?? [];
    const name: string = info.name ?? '';
    const vendor: number = info.vendor ?? 0;
    const product: number = info.product ?? 0;
    if (deviceInfo.sdkApiVersion >= 23 && Reflect.get(info as Object, 'isVirtual') === true) {
      return false;
    }
    if (sources.indexOf('keyboard') < 0 || name.toLowerCase().indexOf('mouse') >= 0) {
      return false;
    }
    if (vendor > 0 && product > 0 && mouseVendorProducts.has(`${vendor}:${product}`)) {
      return false;
    }
    const type: number = await inputDevice.getKeyboardType(deviceId);
    if (type !== inputDevice.KeyboardType.ALPHABETIC_KEYBOARD) {
      return false;
    }
    const supported: boolean[] = await inputDevice.supportKeys(deviceId, ALPHABETIC_PROBE_KEYS);
    if (!supported || supported.length < ALPHABETIC_PROBE_KEYS.length) {
      return false;
    }
    for (let i = 0; i < supported.length; ++i) {
      if (supported[i] !== true) {
        return false;
      }
    }
    return true;
  }

  private updateConnected(connected: boolean): void {
    if (this.disposed || connected === this.connected) {
      return;
    }
    this.connected = connected;
    ComposeLogger.i(TAG, `Physical keyboard connected=${connected}`);
    this.messenger.send(MSG_PHYSICAL_KEYBOARD_CHANGED, connected ? '1' : '0');
  }
}
