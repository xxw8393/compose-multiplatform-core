/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

import { window } from '@kit.ArkUI';
import { ComponentLifecycle, ComponentLifecycleObserver } from '../lifecycle/ComponentLifecycle';
import { Messenger } from '../messenger/Messenger';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "WindowStageManager"

/** Result of refresh-rate probe (ArkTS: explicit type, no inline object type literals). */
class RefreshRateProbeResult {
  rate: number | null = null
  source: string = 'unavailable'

  constructor(rate: number | null, source: string) {
    this.rate = rate
    this.source = source
  }
}

/** Optional fields on window properties across API variants (typed read, no dynamic call). */
interface WindowPropertiesRefreshFields {
  displayRefreshRate?: number
  refreshRate?: number
  preferredRefreshRate?: number
  preferredFrameRate?: number
}

export class WindowStageManager implements ComponentLifecycleObserver {
  private static readonly MSG_GET_PREFERRED_ORIENTATION = "compose.ui:WindowStage.getPreferredOrientation"
  private static readonly MSG_SET_PREFERRED_ORIENTATION = "compose.ui:WindowStage.setPreferredOrientation"
  private static readonly MSG_GET_WINDOW_ID = "compose.ui:WindowStage.getWindowId"
  private windowStage: window.WindowStage
  private messenger: Messenger
  private componentLifecycle: ComponentLifecycle
  private mainWindow: window.Window | null = null
  /** Cached main window id for page-level DPI CAPI; filled when main window is ready. */
  private cachedWindowId: number | null = null
  private windowStageEventCallback: Callback<window.WindowStageEventType> = (event) => {
    const eventString = this.eventToString(event)
    this.messenger.send("compose.ui:WindowStage.onWindowStageEvent", eventString)
  }
  private windowSizeChangeCallback: Callback<window.Size> = (size: window.Size) => {
    this.updateRefreshRate()
  }

  /**
   * rotationChange callback (API 19+). Sends orientation 0-3 to Kotlin for 4-way orientation.
   * RotationChangeInfo.orientation: 0=竖屏, 1=反向横屏, 2=反向竖屏, 3=横屏.
   * When type is WINDOW_WILL_ROTATE we must return RotationChangeResult; on rotation end we return void.
   */
  private rotationChangeCallback: (info: window.RotationChangeInfo) => window.RotationChangeResult | void = (info: window.RotationChangeInfo) => {
    const orientation = info.orientation
    if (typeof orientation === 'number' && orientation >= 0 && orientation <= 3) {
      this.messenger.send("compose.ui:WindowStage.onRotationChanged", String(orientation))
    }
    if (info.type === window.RotationChangeType.WINDOW_WILL_ROTATE) {
      return {
        rectType: window.RectType.RELATIVE_TO_SCREEN,
        windowRect: { left: 0, top: 0, width: 0, height: 0 }
      }
    }
    return
  }

  constructor(windowStage: window.WindowStage, messenger: Messenger, componentLifecycle: ComponentLifecycle) {
    this.windowStage = windowStage
    this.messenger = messenger
    this.componentLifecycle = componentLifecycle
    this.componentLifecycle.addObserver(this);
    this.registerPreferredOrientationHandlers();
  }

  aboutToAppear(): void {
    this.windowStage.on("windowStageEvent", this.windowStageEventCallback)
    
    // Get main window and register window size change listeners
    this.windowStage.getMainWindow().then((_window: window.Window) => {
      this.mainWindow = _window
      this.cacheWindowIdFrom(_window)

      // Register window size change listener
      try {
        _window.on("windowSizeChange", this.windowSizeChangeCallback)
      } catch (err) {
        ComposeLogger.e(TAG, `WindowStageManager: Failed to register windowSizeChange listener - ${err}`)
      }

      // Register rotation change listener (API 19+). Fallback: if not supported (e.g. 801), skip and Kotlin uses CAPI/container size.
      try {
        _window.on("rotationChange", this.rotationChangeCallback)
        ComposeLogger.d(TAG, "WindowStageManager: rotationChange listener registered")
      } catch (err) {
        ComposeLogger.w(TAG, `WindowStageManager: rotationChange not available (API 19+), using fallback - ${err}`)
      }

      // Send initial refresh-rate snapshot.
      this.updateRefreshRate()
    }).catch((err: Error) => {
      ComposeLogger.e(TAG, `WindowStageManager: Failed to get main window in aboutToAppear - ${err.message}`)
    })
  }

  aboutToDisappear(): void {
    this.windowStage.off("windowStageEvent", this.windowStageEventCallback)
    
    // Unregister main window event listeners
    if (this.mainWindow) {
      try {
        this.mainWindow.off("windowSizeChange", this.windowSizeChangeCallback)
      } catch (err) {
        ComposeLogger.e(TAG, `WindowStageManager: Failed to unregister windowSizeChange listener - ${err}`)
      }

      try {
        this.mainWindow.off("rotationChange", this.rotationChangeCallback)
      } catch (err) {
        ComposeLogger.e(TAG, `WindowStageManager: Failed to unregister rotationChange listener - ${err}`)
      }
      
      this.mainWindow = null
      this.cachedWindowId = null
    }
  }

  private registerPreferredOrientationHandlers(): void {
    this.messenger.onReceive(WindowStageManager.MSG_GET_PREFERRED_ORIENTATION, () => {
      return this.getPreferredOrientationValue();
    })
    this.messenger.onReceive(WindowStageManager.MSG_SET_PREFERRED_ORIENTATION, (message: string) => {
      this.setPreferredOrientationValue(message);
      return '';
    })
    this.messenger.onReceive(WindowStageManager.MSG_GET_WINDOW_ID, () => {
      return this.getWindowIdValue();
    })
  }

  /** Main window id used as the CAPI parameter of page-level DPI notification. */
  private getWindowIdValue(): string {
    try {
      if (this.cachedWindowId != null) {
        return String(this.cachedWindowId)
      }
      const mainWindow = this.getMainWindowSyncSafe()
      if (mainWindow) {
        this.cacheWindowIdFrom(mainWindow)
        if (this.cachedWindowId != null) {
          return String(this.cachedWindowId)
        }
      }
      ComposeLogger.w(TAG, 'WindowStageManager: getWindowIdValue - main window not ready yet')
      return ''
    } catch (err) {
      ComposeLogger.e(TAG, `WindowStageManager: Failed to get window id - ${err}`)
      return ''
    }
  }

  private cacheWindowIdFrom(windowObj: window.Window): void {
    try {
      const id = windowObj.getWindowProperties().id
      if (typeof id === 'number' && Number.isFinite(id)) {
        this.cachedWindowId = id
        ComposeLogger.d(TAG, `WindowStageManager: cached windowId=${id}`)
        // Push to Kotlin so PageDpiNotifier does not depend on a pull round-trip timing.
        this.messenger.send('compose.ui:WindowStage.onWindowId', String(id))
      } else {
        ComposeLogger.w(TAG, `WindowStageManager: invalid window id=${id}`)
      }
    } catch (err) {
      ComposeLogger.e(TAG, `WindowStageManager: Failed to cache window id - ${err}`)
    }
  }

  private getMainWindowSyncSafe(): window.Window | null {
    try {
      if (this.mainWindow) {
        return this.mainWindow
      }
      const mainWindow = this.windowStage.getMainWindowSync()
      this.mainWindow = mainWindow
      return mainWindow
    } catch (err) {
      ComposeLogger.e(TAG, `WindowStageManager: Failed to get main window sync - ${err}`)
      return null
    }
  }

  private getPreferredOrientationValue(): string {
    try {
      const mainWindow = this.getMainWindowSyncSafe()
      if (mainWindow) {
        return String(mainWindow.getPreferredOrientation())
      }
      return ''
    } catch (err) {
      ComposeLogger.e(TAG, `WindowStageManager: Failed to get preferred orientation - ${err}`)
      return ''
    }
  }

  private setPreferredOrientationValue(message: string): void {
    const orientation = Number(message);
    if (Number.isNaN(orientation)) {
      ComposeLogger.w(TAG, `WindowStageManager: Invalid preferred orientation message=${message}`);
      return;
    }
    const mainWindow = this.getMainWindowSyncSafe()
    if (!mainWindow) {
      return
    }
    mainWindow.setPreferredOrientation(orientation as window.Orientation)
      .then(() => {
      })
      .catch((err: Error) => {
        ComposeLogger.e(TAG, `WindowStageManager: Failed to set preferred orientation - ${err.message}`);
      });
  }

  /**
   * Best-effort refresh-rate probe for stage-C metrics alignment.
   * Uses typed [getWindowProperties] field reads only (ArkTS forbids dynamic .call / Record indexing).
   */
  private resolveRefreshRate(windowObj: window.Window): RefreshRateProbeResult {
    try {
      const props = windowObj.getWindowProperties() as WindowPropertiesRefreshFields
      if (props != null) {
        let value: number = Number(props.displayRefreshRate)
        if (Number.isFinite(value) && value > 0) {
          return new RefreshRateProbeResult(value, 'window.getWindowProperties().displayRefreshRate')
        }
        value = Number(props.refreshRate)
        if (Number.isFinite(value) && value > 0) {
          return new RefreshRateProbeResult(value, 'window.getWindowProperties().refreshRate')
        }
        value = Number(props.preferredRefreshRate)
        if (Number.isFinite(value) && value > 0) {
          return new RefreshRateProbeResult(value, 'window.getWindowProperties().preferredRefreshRate')
        }
        value = Number(props.preferredFrameRate)
        if (Number.isFinite(value) && value > 0) {
          return new RefreshRateProbeResult(value, 'window.getWindowProperties().preferredFrameRate')
        }
      }
    } catch (err) {
      ComposeLogger.w(TAG, `WindowStageManager: resolveRefreshRate failed - ${err}`)
    }
    return new RefreshRateProbeResult(null, 'unavailable')
  }

  private updateRefreshRate(): void {
    try {
      const windowPromise = this.mainWindow
        ? Promise.resolve(this.mainWindow)
        : this.windowStage.getMainWindow()
      windowPromise.then((_window: window.Window) => {
        if (!this.mainWindow) {
          this.mainWindow = _window
        }
        const result = this.resolveRefreshRate(_window)
        if (result.rate != null && result.rate > 0) {
          this.messenger.send("compose.ui:WindowStage.onRefreshRateSourceChanged", result.source)
          this.messenger.send("compose.ui:WindowStage.onRefreshRateChanged", String(result.rate))
        }
      }).catch((err: Error) => {
        ComposeLogger.w(TAG, `WindowStageManager: Failed to query refresh rate - ${err.message}`)
      })
    } catch (err) {
      ComposeLogger.w(TAG, `WindowStageManager: updateRefreshRate failed - ${err}`)
    }
  }

  private eventToString(event: window.WindowStageEventType): string {
    switch (event) {
      case window.WindowStageEventType.SHOWN:
        this.updateRefreshRate()
        return "SHOWN";
      case window.WindowStageEventType.ACTIVE:
        return "ACTIVE";
      case window.WindowStageEventType.INACTIVE:
        return "INACTIVE";
      case window.WindowStageEventType.HIDDEN:
        return "HIDDEN";
      case window.WindowStageEventType.RESUMED:
        this.updateRefreshRate()
        return "RESUMED";
      case window.WindowStageEventType.PAUSED:
        return "PAUSED";
    }
    ComposeLogger.w(TAG, `WindowStageManager: Unknown event type=${event}`)
    return "UNKNOWN"
  }
}
