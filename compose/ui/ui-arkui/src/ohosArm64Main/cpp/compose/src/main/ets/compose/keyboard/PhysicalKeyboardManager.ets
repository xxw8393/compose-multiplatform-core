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
/** Any inputDevice add/remove (mouse, keyboard, …); Kotlin may end a stale IME session. */
const MSG_INPUT_DEVICE_CHANGED = 'compose.ui:InputDevice.changed';
/** '1'/'0' mouse presence transitions; '1' re-opens the Kotlin mouse-event gate. */
const MSG_MOUSE_PRESENCE = 'compose.ui:Mouse.presence';

/** KeyCode.KEYCODE_A — letter keys a mouse side-button device typically does not report. */
const KEYCODE_A: number = 2017;
/** KeyCode.KEYCODE_Q */
const KEYCODE_Q: number = 2033;
/** KeyCode.KEYCODE_SPACE */
const KEYCODE_SPACE: number = 2050;

/** Probe keys for a real alphabetic keyboard (max 5 per supportKeys API). */
const ALPHABETIC_PROBE_KEYS: number[] = [KEYCODE_A, KEYCODE_Q, KEYCODE_SPACE];

interface PhysicalKeyboardDeviceChange {
  type: string;
  deviceId: number;
}

interface DeviceSnapshot {
  id: number;
  info: inputDevice.InputDeviceData;
}

/**
 * Detects external (alphabetic) physical keyboards via inputDevice API and
 * notifies Kotlin for IME focus policy / unfocused idle IME cleanup.
 *
 * Rejects gaming-mouse HID companions (e.g. "…Mouse Keyboard") that report
 * ALPHABETIC_KEYBOARD + supportKeys falsely.
 */
export class PhysicalKeyboardManager {
  private messenger: Messenger;
  private connected: boolean = false;
  /** Last reported mouse presence; only transition changes are sent to Kotlin. */
  private mouseConnected: boolean = false;
  /** Set by [scanDevices]: whether any device with a 'mouse' source was seen this scan. */
  private scanSawMouse: boolean = false;
  /**
   * Ids of real pointer mice from the latest scan. Removal is decided from change events
   * (the list may lag); [suppressScanMouse] keeps a lagging scan from undoing that decision.
   */
  private mouseIds: Set<number> = new Set();
  /**
   * True after a 'remove' event emptied [mouseIds], until the next 'add'. While set, scans
   * cannot report the mouse back (the list may still contain the removed device as a ghost).
   */
  private suppressScanMouse: boolean = false;
  private disposed: boolean = false;
  private listening: boolean = false;
  private generation: number = 0;
  private changeListener = (data: PhysicalKeyboardDeviceChange): void => {
    this.onDeviceChange(data);
  };

  constructor(messenger: Messenger) {
    this.messenger = messenger;
  }

  isConnected(): boolean {
    return this.connected;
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
        this.updateMousePresence();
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

  private async onDeviceChange(data: PhysicalKeyboardDeviceChange): Promise<void> {
    // A newer device event invalidates every older in-flight scan. This prevents a slow snapshot
    // taken before hotplug from overwriting the latest connected state.
    const generation = ++this.generation;
    if (data.type === 'remove') {
      // The device list may briefly lag behind the change event, so removal is decided from
      // the event itself: once every known pointer-mouse interface got a 'remove', report the
      // mouse gone immediately instead of waiting for a (possibly stale) scan.
      const wasMouse: boolean = this.mouseIds.delete(data.deviceId);
      if (wasMouse && this.mouseIds.size === 0) {
        this.suppressScanMouse = true;
        this.updateMousePresence();
      }
    } else {
      this.suppressScanMouse = false;
    }
    try {
      const connected: boolean = await this.scanDevices();
      if (this.disposed || generation !== this.generation) {
        return;
      }
      this.updateConnected(connected);
      this.updateMousePresence();
      // Notify even when alphabetic-keyboard presence is unchanged (e.g. gaming mouse HID).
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

    // Same vendor+product as a mouse interface → keyboard HID is usually a companion.
    const mouseVendorProducts: Set<string> = new Set();
    const mouseIds: Set<number> = new Set();
    for (let i = 0; i < snapshots.length; ++i) {
      const info: inputDevice.InputDeviceData = snapshots[i].info;
      const sources: string[] = info.sources ?? [];
      if (sources.indexOf('mouse') < 0) {
        continue;
      }
      if (this.isRealPointerMouse(info, sources)) {
        mouseIds.add(snapshots[i].id);
      }
      const vendor: number = info.vendor ?? 0;
      const product: number = info.product ?? 0;
      if (vendor > 0 && product > 0) {
        mouseVendorProducts.add(`${vendor}:${product}`);
      }
    }
    this.scanSawMouse = mouseIds.size > 0;
    if (!this.suppressScanMouse) {
      this.mouseIds = mouseIds;
    }

    for (let i = 0; i < snapshots.length; ++i) {
      const snap: DeviceSnapshot = snapshots[i];
      try {
        if (await this.isRealAlphabeticKeyboard(snap.id, snap.info, mouseVendorProducts)) {
          return true;
        }
      } catch (e) {
        ComposeLogger.w(TAG, `Skip device id=${snap.id}: ${e}`);
      }
    }
    return false;
  }

  /**
   * True only for a device that actually moves the visible cursor. Built-in modules also
   * report a 'mouse' source (touchscreen pointer capability, fingerprint gesture emulation,
   * virtual devices); they never disappear, so counting them would keep mouse presence true
   * forever after an external mouse is unplugged.
   */
  private isRealPointerMouse(info: inputDevice.InputDeviceData, sources: string[]): boolean {
    if (sources.indexOf('touch') >= 0) {
      return false;
    }
    const name: string = info.name ?? '';
    if (name.toLowerCase().indexOf('fingerprint') >= 0) {
      return false;
    }
    // isVirtual is @since API 23; Reflect + runtime gate for API 17 HAR compile.
    if (deviceInfo.sdkApiVersion >= 23 && Reflect.get(info as Object, 'isVirtual') === true) {
      return false;
    }
    return true;
  }

  /**
   * True only for a device that can type letters (full keyboard), not a mouse
   * HID companion that reports ALPHABETIC_KEYBOARD / fake supportKeys.
   */
  private async isRealAlphabeticKeyboard(
    deviceId: number,
    info: inputDevice.InputDeviceData,
    mouseVendorProducts: Set<string>,
  ): Promise<boolean> {
    const sources: string[] = info.sources ?? [];
    const name: string = info.name ?? '';
    const vendor: number = info.vendor ?? 0;
    const product: number = info.product ?? 0;

    // isVirtual is @since API 23; Reflect + runtime gate for API 17 HAR compile.
    if (deviceInfo.sdkApiVersion >= 23 &&
      Reflect.get(info as Object, 'isVirtual') === true) {
      return false;
    }

    if (sources.indexOf('keyboard') < 0) {
      return false;
    }

    // Gaming mice expose a separate "…Mouse Keyboard" interface with only keyboard
    // source; name still contains "Mouse". Real keyboards (e.g. K106) do not.
    if (name.toLowerCase().indexOf('mouse') >= 0) {
      return false;
    }

    if (vendor > 0 && product > 0 && mouseVendorProducts.has(`${vendor}:${product}`)) {
      return false;
    }

    const type: number = await inputDevice.getKeyboardType(deviceId);
    const alphabetic: number = inputDevice.KeyboardType.ALPHABETIC_KEYBOARD;
    if (type !== alphabetic) {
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

  /** Reports mouse presence transitions so Kotlin can gate mouse events after removal. */
  private updateMousePresence(): void {
    const present: boolean = this.scanSawMouse && !this.suppressScanMouse;
    if (this.disposed || present === this.mouseConnected) {
      return;
    }
    this.mouseConnected = present;
    ComposeLogger.i(TAG, `Mouse connected=${this.mouseConnected}`);
    this.messenger.send(MSG_MOUSE_PRESENCE, this.mouseConnected ? '1' : '0');
  }
}
