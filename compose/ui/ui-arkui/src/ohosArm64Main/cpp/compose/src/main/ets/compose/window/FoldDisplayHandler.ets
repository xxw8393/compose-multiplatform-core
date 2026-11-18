/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { display } from '@kit.ArkUI';
import { Messenger } from '../messenger/Messenger';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "FoldDisplayHandler"

/**
 * FoldDisplayHandler - Handles display fold/crease related messages
 *
 * This class is responsible for:
 * - Handling fold status and crease region queries from Kotlin side
 * - Listening for fold status changes and pushing updates reactively
 */
export class FoldDisplayHandler {
  private messenger: Messenger
  private foldStatusCallback: (() => void) | null = null
  private foldDisplayModeCallback: Callback<display.FoldDisplayMode> | null = null
  private foldDisplayModeTimeoutId: number | undefined = undefined

  constructor(messenger: Messenger) {
    this.messenger = messenger
    this.registerMessageHandlers()

    this.foldStatusCallback = () => {
      this.messenger.send("compose.ui:Display.onFoldStatusChange", this.getFoldStatus().toString())
    }
    display.on('foldStatusChange', this.foldStatusCallback)

    this.foldDisplayModeCallback = (mode: display.FoldDisplayMode) => {
      // Wait for display orientation to settle after the fold display mode changes.
      // The simulator can report the old orientation immediately from this callback.
      if (this.foldDisplayModeTimeoutId !== undefined) {
        clearTimeout(this.foldDisplayModeTimeoutId)
      }
      this.foldDisplayModeTimeoutId = setTimeout(() => {
        this.foldDisplayModeTimeoutId = undefined
        this.messenger.send("compose.ui:WindowStage.onFoldDisplayModeChange", String(mode))
        this.messenger.send("compose.ui:Display.onFoldDisplayModeChange", String(mode))
      }, 80)
    }
    try {
      display.on('foldDisplayModeChange', this.foldDisplayModeCallback)
    } catch (err) {
      ComposeLogger.w(TAG, `foldDisplayModeChange listener unavailable: ${err}`)
    }
  }

  /**
   * Unregister display event listeners to prevent resource leak
   */
  destroy(): void {
    if (this.foldStatusCallback !== null) {
      display.off('foldStatusChange', this.foldStatusCallback)
      this.foldStatusCallback = null
    }
    if (this.foldDisplayModeTimeoutId !== undefined) {
      clearTimeout(this.foldDisplayModeTimeoutId)
      this.foldDisplayModeTimeoutId = undefined
    }
    if (this.foldDisplayModeCallback !== null) {
      try {
        display.off('foldDisplayModeChange', this.foldDisplayModeCallback)
      } catch (err) {
        ComposeLogger.w(TAG, `failed to remove foldDisplayModeChange listener: ${err}`)
      }
      this.foldDisplayModeCallback = null
    }
    ComposeLogger.d(TAG, "destroy: fold display listeners removed")
  }

  private registerMessageHandlers(): void {
    this.messenger.onReceive("compose.ui:Display.getFoldStatus", () => {
      return String(this.getFoldStatus())
    })

    this.messenger.onReceive("compose.ui:Display.getCurrentFoldCreaseRegion", () => {
      return this.getCurrentFoldCreaseRegion()
    })

    this.messenger.onReceive('compose.ui:Display.isFoldable', () => {
      return String(this.isFoldable())
    })

    this.messenger.onReceive("compose.ui:Display.getDisplayOrientation", () => {
      return String(this.getDisplayOrientation())
    })
  }

  /**
   * Get fold status
   * Returns the fold status of the foldable device
   * For dual-fold axis devices:
   * - FOLD_STATUS_EXPANDED (1): First fold axis fully open, second fold axis folded
   * - FOLD_STATUS_FOLDED (2): Both fold axes folded
   * - FOLD_STATUS_HALF_FOLDED (3): First fold axis half-folded, second fold axis folded
   * - FOLD_STATUS_EXPANDED_WITH_SECOND_EXPANDED (11): Both fold axes fully open
   * - FOLD_STATUS_EXPANDED_WITH_SECOND_HALF_FOLDED (21): First fold axis fully open, second fold axis half-folded
   * - FOLD_STATUS_FOLDED_WITH_SECOND_EXPANDED (12): First fold axis folded, second fold axis fully open
   * - FOLD_STATUS_FOLDED_WITH_SECOND_HALF_FOLDED (22): Both fold axes half-folded
   * - FOLD_STATUS_HALF_FOLDED_WITH_SECOND_EXPANDED (13): First fold axis half-folded, second fold axis fully open
   * - FOLD_STATUS_HALF_FOLDED_WITH_SECOND_HALF_FOLDED (23): Both fold axes half-folded
   */
  /**
   * Whether the device is foldable in the HarmonyOS sense.
   * Returns false for small-fold devices whose outer screen is auxiliary-only.
   */
  private isFoldable(): boolean {
    try {
      const foldable: boolean = display.isFoldable()
      ComposeLogger.d(TAG, `isFoldable: ${foldable}`)
      return foldable
    } catch (err) {
      ComposeLogger.e(TAG, `isFoldable failed: ${err}`)
      return false
    }
  }

  private getFoldStatus(): number {
    try {
      const foldStatus: display.FoldStatus = display.getFoldStatus()
      ComposeLogger.d(TAG, `getFoldStatus: ${foldStatus}`)
      return foldStatus
    } catch (err) {
      ComposeLogger.e(TAG, `getFoldStatus failed: ${err}`)
      return 0
    }
  }

  private getDisplayOrientation(): number {
    try {
      const disp = display.getDefaultDisplaySync()
      const orientation = disp.orientation
      ComposeLogger.d(TAG, `getDisplayOrientation: ${orientation}`)
      return orientation
    } catch (err) {
      ComposeLogger.e(TAG, `getDisplayOrientation failed: ${err}`)
      return 0
    }
  }

  /**
   * Get current fold crease region
   * Returns displayId|rect1Left,rect1Top,rect1Width,rect1Height|...
   * |displaySize=width,height|source=<live|legacy>.
   * Display size is optional and only accompanies live data for the same display.
   * For dual-fold axis devices, multiple crease rectangles may be returned
   * Note: The values are in px (pixels), need to convert to dp on Kotlin side via toDp()
   */
  private getCurrentFoldCreaseRegion(): string {
    try {
      let creaseRegion: display.FoldCreaseRegion | undefined
      let source: string = 'legacy'
      try {
        // API 20+: prefer the current display mode's live crease region.
        creaseRegion = display.getDefaultDisplaySync().getLiveCreaseRegion()
        source = 'live'
      } catch (err) {
        ComposeLogger.d(TAG, `getLiveCreaseRegion unavailable; using legacy region: ${err}`)
        creaseRegion = display.getCurrentFoldCreaseRegion()
      }
      if (!creaseRegion || !creaseRegion.creaseRects || creaseRegion.creaseRects.length === 0) {
        ComposeLogger.d(TAG, "getCurrentFoldCreaseRegion: no crease region available")
        return "null"
      }
      let creaseData = `${creaseRegion.displayId}`
      for (let i = 0; i < creaseRegion.creaseRects.length; i++) {
        const rect = creaseRegion.creaseRects[i]
        creaseData += `|${rect.left},${rect.top},${rect.width},${rect.height}`
      }
      if (source === 'live') {
        try {
          const activeDisplay = display.getDefaultDisplaySync()
          if (activeDisplay.id === creaseRegion.displayId) {
            creaseData += `|displaySize=${activeDisplay.width},${activeDisplay.height}`
          }
        } catch (err) {
          ComposeLogger.d(TAG, `display size unavailable: ${err}`)
        }
      }
      creaseData += `|source=${source}`
      
      ComposeLogger.d(TAG, `getCurrentFoldCreaseRegion: ${creaseData}`)
      return creaseData
    } catch (err) {
      ComposeLogger.e(TAG, `getCurrentFoldCreaseRegion failed: ${err}`)
      return "null"
    }
  }
}
