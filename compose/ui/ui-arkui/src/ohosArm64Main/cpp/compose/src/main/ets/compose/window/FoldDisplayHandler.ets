/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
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

  constructor(messenger: Messenger) {
    this.messenger = messenger
    this.registerMessageHandlers()

    this.foldStatusCallback = () => {
      this.messenger.send("compose.ui:Display.onFoldStatusChange", this.getFoldStatus().toString())
    }
    display.on('foldStatusChange', this.foldStatusCallback)
  }

  /**
   * Unregister display event listeners to prevent resource leak
   */
  destroy(): void {
    if (this.foldStatusCallback !== null) {
      display.off('foldStatusChange', this.foldStatusCallback)
      this.foldStatusCallback = null
    }
    ComposeLogger.d(TAG, "destroy: foldStatusChange listener removed")
  }

  private registerMessageHandlers(): void {
    this.messenger.onReceive("compose.ui:Display.getFoldStatus", () => {
      return String(this.getFoldStatus())
    })

    this.messenger.onReceive("compose.ui:Display.getCurrentFoldCreaseRegion", () => {
      return this.getCurrentFoldCreaseRegion()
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

  /**
   * Get current fold crease region
   * Returns fold crease information in format: displayId|rect1Left,rect1Top,rect1Width,rect1Height|rect2Left,rect2Top,rect2Width,rect2Height|...
   * For dual-fold axis devices, multiple crease rectangles may be returned
   * Note: The values are in px (pixels), need to convert to dp on Kotlin side via toDp()
   */
  private getCurrentFoldCreaseRegion(): string {
    try {
      const creaseRegion: display.FoldCreaseRegion = display.getCurrentFoldCreaseRegion()
      if (!creaseRegion || !creaseRegion.creaseRects || creaseRegion.creaseRects.length === 0) {
        ComposeLogger.d(TAG, "getCurrentFoldCreaseRegion: no crease region available")
        return "null"
      }
      let creaseData = `${creaseRegion.displayId}`
      for (let i = 0; i < creaseRegion.creaseRects.length; i++) {
        const rect = creaseRegion.creaseRects[i]
        creaseData += `|${rect.left},${rect.top},${rect.width},${rect.height}`
      }

      ComposeLogger.d(TAG, `getCurrentFoldCreaseRegion: ${creaseData}`)
      return creaseData
    } catch (err) {
      ComposeLogger.e(TAG, `getCurrentFoldCreaseRegion failed: ${err}`)
      return "null"
    }
  }
}