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

import { common } from '@kit.AbilityKit'
import { window } from '@kit.ArkUI'
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so'
import { KeyboardStatusThrottle } from '../KeyboardStatusThrottle'
import ComposeLogger from '../logger/ComposeLogger'

const TAG = 'KeyboardManager'

export class KeyboardManager {
  private context: common.UIAbilityContext
  private controller: InternalArkUIViewController
  private disposed: boolean = false
  private registrationGeneration: number = 0
  private registeredWindow: window.Window | null = null
  // height>0 drives show inset; height=0 drives inset-only reset (Kotlin guards on listenedToken).
  // Always forward height — physical keyboard does not suppress soft-keyboard inset.
  // keyboardHeightChange is geometry only. Semantic close comes from inputMethod.sendKeyboardStatus.
  private keyboardStatusThrottle = new KeyboardStatusThrottle((keyboardHeight) => {
    if (!this.disposed) {
      this.controller.onKeyboardShow(keyboardHeight)
    }
  }, () => {
    if (!this.disposed) {
      this.controller.onKeyboardHide()
    }
  });
  private keyboardHeightChangeCallback: Callback<number> = (height) => {
    if (this.disposed) {
      return
    }
    if (height > 0) {
      this.keyboardStatusThrottle.onKeyboardShow(height)
    } else if (height === 0) {
      this.keyboardStatusThrottle.onKeyboardHide()
    }
  }

  constructor(
    context: common.UIAbilityContext,
    controller: InternalArkUIViewController,
  ) {
    this.context = context
    this.controller = controller
  }

  aboutToAppear() {
    if (this.disposed) {
      return
    }
    const generation = ++this.registrationGeneration
    try {
      const ws = this.context?.windowStage
      if (ws == null) {
        ComposeLogger.w(TAG, 'windowStage unavailable, skip keyboardHeightChange register')
        return
      }
      ws.getMainWindow().then((mainWindow: window.Window) => {
        if (this.disposed || generation !== this.registrationGeneration) {
          return
        }
        try {
          mainWindow.on("keyboardHeightChange", this.keyboardHeightChangeCallback)
          this.registeredWindow = mainWindow
        } catch (e) {
          ComposeLogger.w(TAG, `Failed to register keyboardHeightChange: ${e}`)
        }
      }).catch((e: Error) => {
        if (!this.disposed) {
          ComposeLogger.w(TAG, `Failed to get main window: ${e}`)
        }
      })
    } catch (e) {
      ComposeLogger.w(TAG, `aboutToAppear failed: ${e}`)
    }
  }

  aboutToDisappear() {
    this.dispose()
  }

  dispose(): void {
    if (this.disposed) {
      return
    }
    this.disposed = true
    ++this.registrationGeneration
    this.keyboardStatusThrottle.dispose()
    const mainWindow = this.registeredWindow
    this.registeredWindow = null
    if (mainWindow !== null) {
      try {
        mainWindow.off("keyboardHeightChange", this.keyboardHeightChangeCallback)
      } catch (e) {
        ComposeLogger.w(TAG, `Failed to unregister keyboardHeightChange: ${e}`)
      }
    }
  }
}
