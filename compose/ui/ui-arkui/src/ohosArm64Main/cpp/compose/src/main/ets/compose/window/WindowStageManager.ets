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

import { display, window } from '@kit.ArkUI';
import { ComponentLifecycle, ComponentLifecycleObserver } from '../lifecycle/ComponentLifecycle';
import { Messenger } from '../messenger/Messenger';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "WindowStageManager"
const WINDOW_READY_RETRY_INITIAL_MS = 250
const WINDOW_READY_RETRY_MAX_MS = 2000

const WINDOW_CHROME_REFRESH_INTERVAL_MS = 100

/** Schedules window readiness retries and coalesced geometry updates. */
export interface WindowReadyRetryScheduler {
  schedule(callback: () => void, delayMs: number): number
  cancel(timerId: number): void
}

class DefaultWindowReadyRetryScheduler implements WindowReadyRetryScheduler {
  schedule(callback: () => void, delayMs: number): number {
    return setTimeout(callback, delayMs)
  }

  cancel(timerId: number): void {
    clearTimeout(timerId)
  }
}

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
  private static readonly MSG_GET_WINDOW_RECT = "compose.ui:WindowStage.getWindowRect"
  private windowStage: window.WindowStage
  private messenger: Messenger
  private componentLifecycle: ComponentLifecycle
  private mainWindow: window.Window | null = null
  /** Cached main window id for page-level DPI CAPI; filled when main window is ready. */
  private cachedWindowId: number | null = null
  private participating: boolean = true
  private appeared: boolean = false
  private windowReady: boolean = false
  private windowRequestPending: boolean = false
  private attachingWindow: boolean = false
  private windowReadyRetryId: number | undefined = undefined
  private windowReadyRetryDelayMs: number = WINDOW_READY_RETRY_INITIAL_MS
  private windowChromeRefreshId: number | undefined = undefined
  private lastWindowWidth: number | null = null
  private lastWindowHeight: number | null = null
  private disposed: boolean = false
  /** Last rotation sent by the display-change fallback; -1 = nothing sent yet. */
  private lastFallbackRotation: number = -1
  private windowRectChangeRegistered: boolean = false
  /** Avoid duplicate Kotlin updates when size, rotation, and rect callbacks report one change. */
  private lastPublishedWindowRect: string | null = null
  private readonly windowRectChangeCallback: Callback<window.RectChangeOptions> = (_change) => {
    this.publishWindowRect()
  }
  private readonly retryScheduler: WindowReadyRetryScheduler
  private windowStageEventCallback: Callback<window.WindowStageEventType> = (event) => {
    const eventString = this.eventToString(event)
    if (!this.disposed) {
      this.messenger.send("compose.ui:WindowStage.onWindowStageEvent", eventString)
    }
  }
  private windowSizeChangeCallback: Callback<window.Size> = (size: window.Size) => {
    this.reportWindowSize(size.width, size.height)
    this.updateRefreshRate()
    this.publishWindowRect()
    if (Number.isFinite(size.width) && Number.isFinite(size.height) && size.width > 0 && size.height > 0 &&
      (size.width !== this.lastWindowWidth || size.height !== this.lastWindowHeight)) {
      this.lastWindowWidth = size.width
      this.lastWindowHeight = size.height
      this.scheduleWindowChromeRefresh()
    }
  }

  private scheduleWindowChromeRefresh(): void {
    if (this.disposed || !this.windowReady || this.windowChromeRefreshId !== undefined) { return }
    this.windowChromeRefreshId = this.retryScheduler.schedule(() => {
      this.windowChromeRefreshId = undefined
      if (!this.disposed && this.windowReady) {
        this.messenger.send('compose.ui:WindowChrome.refresh', '')
      }
    }, WINDOW_CHROME_REFRESH_INTERVAL_MS)
  }

  private reportWindowSize(width: number, height: number): void {
    if (!this.disposed && width > 0 && height > 0) {
      this.messenger.send('compose.ui:WindowSize.update', `${width},${height}`)
    }
  }

  /**
   * rotationChange callback (API 19+). Sends orientation 0-3 to Kotlin for 4-way orientation.
   * RotationChangeInfo.orientation: 0=vertical screen, 1=reverse horizontal screen,
   * 2=reverse vertical screen, 3=horizontal screen.
   * When type is WINDOW_WILL_ROTATE we must return RotationChangeResult; on rotation end we return void.
   */
  private rotationChangeCallback: (info: window.RotationChangeInfo) => window.RotationChangeResult | void = (info: window.RotationChangeInfo) => {
    const orientation = info.orientation
    if (!this.disposed && typeof orientation === 'number' && orientation >= 0 && orientation <= 3) {
      this.messenger.send("compose.ui:WindowStage.onRotationChanged", String(orientation))
      this.publishWindowRect()
      if (info.type === window.RotationChangeType.WINDOW_DID_ROTATE) {
        this.scheduleWindowChromeRefresh()
      }
    }
    if (info.type === window.RotationChangeType.WINDOW_WILL_ROTATE) {
      return {
        rectType: window.RectType.RELATIVE_TO_SCREEN,
        windowRect: { left: 0, top: 0, width: 0, height: 0 }
      }
    }
    return
  }

  /**
   * Fallback rotation source for API < 19 (no rotationChange event): on display change,
   * re-read display.orientation and send it in the same DISPLAY_MANAGER 0-3 encoding.
   * Needed for floating windows whose size stays frozen across rotation — without this,
   * Kotlin only refreshes orientation on rotationChange (API 19+) or surface size change.
   * Deduplicated: display change also fires for non-rotation updates (refresh rate, DPI),
   * and Kotlin runs the full rotation pipeline per message — only send when rotation actually changed.
   */
  private displayRotationFallbackCallback: Callback<number> = (_data: number) => {
    if (this.disposed) {
      return
    }
    try {
      // display.orientation returns the Orientation enum (PORTRAIT=0/LANDSCAPE=1/PORTRAIT_INVERTED=2/
      // LANDSCAPE_INVERTED=3), matching the DISPLAY_MANAGER encoding Kotlin expects (same practice
      // as FoldDisplayHandler.getDisplayOrientation). Do NOT use display.rotation: it is the physical
      // rotation angle relative to natural orientation, which mismatches on landscape-natural devices.
      const orientation = display.getDefaultDisplaySync().orientation
      if (orientation >= 0 && orientation <= 3 && orientation !== this.lastFallbackRotation) {
        this.lastFallbackRotation = orientation
        ComposeLogger.d(TAG, `WindowStageManager: display rotation fallback send orientation=${orientation}`)
        this.messenger.send('compose.ui:WindowStage.onRotationChanged', String(orientation))
        this.scheduleWindowChromeRefresh()
      }
    } catch (err) {
      ComposeLogger.w(TAG, `WindowStageManager: display rotation fallback read failed - ${err}`)
    }
  }

  constructor(windowStage: window.WindowStage, messenger: Messenger, componentLifecycle: ComponentLifecycle,
    retryScheduler: WindowReadyRetryScheduler = new DefaultWindowReadyRetryScheduler()) {
    this.windowStage = windowStage
    this.messenger = messenger
    this.componentLifecycle = componentLifecycle
    this.retryScheduler = retryScheduler
    this.registerPreferredOrientationHandlers();
    this.componentLifecycle.addObserver(this);
  }

  setRotationParticipant(participating: boolean): void {
    if (this.disposed) {
      return
    }
    const changed = this.participating !== participating
    this.participating = participating
    if (!this.windowReady) {
      this.ensureWindowReady()
    } else if (changed) {
      this.sendRotationRegistration()
    }
  }

  private sendRotationRegistration(): void {
    if (!this.disposed && this.windowReady && this.cachedWindowId !== null) {
      this.messenger.send('compose.ui:WindowStage.rotationRegistration',
        `${this.cachedWindowId},${this.participating ? 1 : 0}`)
    }
  }

  aboutToAppear(): void {
    if (this.disposed) {
      return
    }
    if (!this.appeared) {
      // The window stage may already be destroyed when the page is rebuilt right after
      // returning to foreground; windowStage.on then throws 1300002 synchronously (jscrash
      // 2026-12-03). Degrade like the other listener registrations instead of crashing.
      try {
        this.windowStage.on("windowStageEvent", this.windowStageEventCallback)
        this.appeared = true
      } catch (err) {
        ComposeLogger.e(TAG, `WindowStageManager: Failed to register windowStageEvent listener - ${err}`)
      }
    }
    this.ensureWindowReady()
  }

  /** One readiness request at a time; a failed request does not retire the live Host. */
  private ensureWindowReady(): void {
    if (this.disposed || !this.appeared || this.windowReady || this.windowRequestPending || this.attachingWindow) {
      return
    }
    this.cancelWindowReadyRetry()
    this.windowRequestPending = true
    try {
      this.windowStage.getMainWindow().then((_window: window.Window) => {
        this.windowRequestPending = false
        this.completeWindowAttachment(_window)
        this.scheduleWindowReadyRetry()
      }).catch((err: Error) => {
        this.windowRequestPending = false
        if (!this.disposed) {
          ComposeLogger.e(TAG, `WindowStageManager: Failed to get main window - ${err.message}`)
          this.scheduleWindowReadyRetry()
        }
      })
    } catch (err) {
      this.windowRequestPending = false
      ComposeLogger.e(TAG, `WindowStageManager: Failed to request main window - ${err}`)
      this.scheduleWindowReadyRetry()
    }
  }

  /** Async acquisition and later successful synchronous queries share this completion path. */
  private completeWindowAttachment(mainWindow: window.Window): void {
    if (this.disposed || !this.appeared || this.windowReady || this.attachingWindow) {
      return
    }
    this.attachingWindow = true
    try {
      this.mainWindow = mainWindow
      this.cacheWindowIdFrom(mainWindow)
      if (this.disposed || this.cachedWindowId === null) {
        return
      }

      // Register window size change listener
      try {
        mainWindow.on("windowSizeChange", this.windowSizeChangeCallback)
      } catch (err) {
        ComposeLogger.e(TAG, `WindowStageManager: Failed to register windowSizeChange listener - ${err}`)
      }
      if (this.disposed) {
        return
      }

      // Register rotation change listener (API 19+). Fallback for API < 19: display change
      // re-reads display.orientation and feeds the same onRotationChanged message (see
      // displayRotationFallbackCallback) — required for floating windows with frozen size.
      try {
        mainWindow.on("rotationChange", this.rotationChangeCallback)
        ComposeLogger.d(TAG, 'WindowStageManager: rotationChange listener registered')
      } catch (err) {
        ComposeLogger.w(TAG, `WindowStageManager: rotationChange not available (API 19+), using fallback - ${err}`)
        try {
          display.on('change', this.displayRotationFallbackCallback)
          ComposeLogger.d(TAG, 'WindowStageManager: display change rotation fallback registered')
        } catch (fallbackErr) {
          ComposeLogger.w(TAG, `WindowStageManager: display change rotation fallback not available - ${fallbackErr}`)
        }
      }
      if (this.disposed) {
        return
      }

      // Register window rect change listener for fold crease display geometry mapping.
      try {
        mainWindow.on('windowRectChange', this.windowRectChangeCallback)
        this.windowRectChangeRegistered = true
      } catch (err) {
        ComposeLogger.w(TAG, `WindowStageManager: windowRectChange unavailable - ${err}`)
      }
      if (this.disposed) {
        return
      }

      // Publish readiness only after the window and request handlers are available.
      this.windowReady = true
      this.cancelWindowReadyRetry()
      this.windowReadyRetryDelayMs = WINDOW_READY_RETRY_INITIAL_MS
      this.publishWindowRect()
      this.sendRotationRegistration()
      // Resume can precede the first successful window attachment.
      this.updateRefreshRate()
      if (!this.disposed) {
        this.messenger.send('compose.ui:WindowInsets.refreshAll', '')
      }
    } finally {
      this.attachingWindow = false
    }
  }

  /** Retry only while this Host is alive and unready; stop immediately on readiness or retirement. */
  private scheduleWindowReadyRetry(): void {
    if (this.disposed || !this.appeared || this.windowReady || this.windowRequestPending ||
      this.attachingWindow || this.windowReadyRetryId !== undefined) {
      return
    }
    this.windowReadyRetryId = this.retryScheduler.schedule(() => {
      this.windowReadyRetryId = undefined
      this.ensureWindowReady()
    }, this.windowReadyRetryDelayMs)
    this.windowReadyRetryDelayMs = Math.min(this.windowReadyRetryDelayMs * 2, WINDOW_READY_RETRY_MAX_MS)
  }

  private cancelWindowReadyRetry(): void {
    if (this.windowReadyRetryId !== undefined) {
      this.retryScheduler.cancel(this.windowReadyRetryId)
      this.windowReadyRetryId = undefined
    }
  }

  aboutToDisappear(): void {
    if (this.disposed) {
      return
    }
    // Retire routing before any cleanup callback can issue another global request.
    this.disposed = true
    this.windowReady = false
    this.cancelWindowReadyRetry()
    if (this.windowChromeRefreshId !== undefined) {
      this.retryScheduler.cancel(this.windowChromeRefreshId)
      this.windowChromeRefreshId = undefined
    }
    if (this.cachedWindowId !== null) {
      this.messenger.send("compose.ui:WindowStage.rotationRegistration", `${this.cachedWindowId},-1`)
    }
    if (this.appeared) {
      try {
        this.windowStage.off("windowStageEvent", this.windowStageEventCallback)
      } catch (err) {
        ComposeLogger.e(TAG, `WindowStageManager: Failed to unregister windowStageEvent listener - ${err}`)
      }
    }
    this.appeared = false

    try {
      display.off('change', this.displayRotationFallbackCallback)
    } catch (err) {
      // Not registered when rotationChange (API 19+) is available; ignore.
    }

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

      if (this.windowRectChangeRegistered) {
        try {
          this.mainWindow.off('windowRectChange', this.windowRectChangeCallback)
        } catch (err) {
          ComposeLogger.w(TAG, `WindowStageManager: failed to remove windowRectChange listener - ${err}`)
        }
        this.windowRectChangeRegistered = false
      }

      this.mainWindow = null
    }
    this.cachedWindowId = null
    this.lastPublishedWindowRect = null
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
    this.messenger.onReceive(WindowStageManager.MSG_GET_WINDOW_RECT, () => {
      return this.getWindowRectValue();
    })
  }

  /**
   * Publishes the current window rect so the Kotlin side can map fold creases
   * from display coordinates into the Compose host. Deduplicated: size, rotation,
   * and rect callbacks may all report the same geometry change.
   */
  private publishWindowRect(): void {
    if (!this.disposed && this.windowReady) {
      const snapshot = this.getWindowRectValue()
      if (snapshot !== this.lastPublishedWindowRect) {
        this.lastPublishedWindowRect = snapshot
        this.messenger.send('compose.ui:WindowStage.onWindowRectChange', snapshot)
      }
    }
  }

  /** Returns "left,top,width,height,displayId,displayWidth,displayHeight" or '' when unavailable. */
  private getWindowRectValue(): string {
    if (this.disposed) {
      return ''
    }
    try {
      const properties = this.getMainWindowSyncSafe()?.getWindowProperties()
      const rect = properties?.windowRect
      if (!properties || !rect) { return '' }
      const displayId = properties.displayId ?? display.getDefaultDisplaySync().id
      const activeDisplay = display.getDisplayByIdSync(displayId)
      return activeDisplay.id === displayId ?
        `${rect.left},${rect.top},${rect.width},${rect.height},${displayId},${activeDisplay.width},${activeDisplay.height}` : ''
    } catch (err) {
      ComposeLogger.w(TAG, `WindowStageManager: getWindowRect unavailable - ${err}`)
      return ''
    }
  }

  /** Main window id used as the CAPI parameter of page-level DPI notification. */
  private getWindowIdValue(): string {
    if (this.disposed) {
      return ''
    }
    try {
      if (this.cachedWindowId != null && this.windowReady) {
        return String(this.cachedWindowId)
      }
      const mainWindow = this.getMainWindowSyncSafe()
      if (mainWindow) {
        if (this.cachedWindowId === null) {
          this.cacheWindowIdFrom(mainWindow)
        }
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
    if (this.disposed) {
      return
    }
    try {
      const properties = windowObj.getWindowProperties()
      this.reportWindowSize(properties.windowRect.width, properties.windowRect.height)
      if (this.disposed) {
        return
      }
      const id = properties.id
      if (Number.isInteger(id) && id >= 0) {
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
    if (this.disposed) {
      return null
    }
    try {
      const mainWindow = this.mainWindow ?? this.windowStage.getMainWindowSync()
      this.mainWindow = mainWindow
      // During initial async acquisition keep the original attachment ordering. After a failure,
      // a successful sync lookup can complete readiness without waiting for the retry timer.
      if (!this.windowRequestPending) {
        this.completeWindowAttachment(mainWindow)
        this.scheduleWindowReadyRetry()
      }
      if (this.disposed) {
        return null
      }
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
    if (this.disposed) {
      return
    }
    if (!this.windowReady) {
      this.ensureWindowReady()
      return
    }
    try {
      const windowPromise = this.mainWindow
        ? Promise.resolve(this.mainWindow)
        : this.windowStage.getMainWindow()
      windowPromise.then((_window: window.Window) => {
        if (this.disposed) {
          return
        }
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
