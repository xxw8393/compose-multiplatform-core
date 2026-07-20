/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { Messenger } from '../messenger/Messenger';
import mediaQuery from '@ohos.mediaquery';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "MediaQueryProxy"

// Keyed by condition string; listenerId is returned to Kotlin for identification.
interface MediaQueryListenerWrapper {
  condition: string
  listenerId: string
  listener: mediaQuery.MediaQueryListener
}

/**
 * ETS-side bridge to @ohos.mediaquery. Handles three Messenger messages from Kotlin:
 *   - "compose.mediaquery:matchMediaSync"  payload: condition string
 *   - "compose.mediaquery:on"              payload: {"condition":"...","listenerId":"..."}
 *   - "compose.mediaquery:destroy"         payload: {"condition":"..."}
 *
 * State changes are pushed back to Kotlin via "compose.mediaquery:onChange"
 * with payload {"condition":"...","matches":true/false}.
 *
 * Lifecycle: created in aboutToAppear() after host.startKeyboard(), destroyed
 * implicitly when the Messenger is torn down.
 */
export class MediaQueryProxy {
  private messenger: Messenger
  private listeners: Map<string, MediaQueryListenerWrapper> = new Map()

  constructor(messenger: Messenger) {
    this.messenger = messenger
    this.messenger.onReceive("compose.mediaquery:matchMediaSync", (message) => this.matchMediaSync(message));
    this.messenger.onReceive("compose.mediaquery:on", (message) => this.on(message));
    this.messenger.onReceive("compose.mediaquery:destroy", (message) => this.destroy(message));
  }

  // Returns JSON: {"id":"...","matches":bool,"media":"..."} or {"error":"..."}.
  // Listeners are keyed by condition so the same native listener is reused if
  // Kotlin calls matchMediaSync twice with the same condition string.
  private matchMediaSync(condition: string): string {
    try {
      const listener = mediaQuery.matchMediaSync(condition)
      const listenerId = `listener_${Date.now()}_${Math.random()}`

      this.listeners.set(condition, {
        condition: condition,
        listenerId: listenerId,
        listener: listener
      })

      return JSON.stringify({
        id: listenerId,
        matches: listener.matches,
        media: listener.media
      })
    } catch (e) {
      ComposeLogger.e(TAG, `matchMediaSync failed: ${e}`)
      return JSON.stringify({ error: String(e) })
    }
  }

  // Registers the native "change" callback. Sends "compose.mediaquery:onChange"
  // to Kotlin whenever the condition match state changes.
  private on(message: string): string {
    try {
      const data = JSON.parse(message) as Record<string, string>
      const condition = data.condition as string
      const wrapper = this.listeners.get(condition)

      if (!wrapper) {
        ComposeLogger.e(TAG, `on: listener not found for condition: ${condition}`)
        return ""
      }

      wrapper.listener.on("change", (result: mediaQuery.MediaQueryResult) => {
        const changeMessage = JSON.stringify({
          condition: condition,
          matches: result.matches
        })
        this.messenger.send("compose.mediaquery:onChange", changeMessage)
      })

      return ""
    } catch (e) {
      ComposeLogger.e(TAG, `on failed: ${e}`)
      return ""
    }
  }

  // Removes the native "change" callback and deletes the listener entry.
  private destroy(message: string): string {
    try {
      const data = JSON.parse(message) as Record<string, string>
      const condition = data.condition as string
      const wrapper = this.listeners.get(condition)

      if (wrapper) {
        wrapper.listener.off("change")
        this.listeners.delete(condition)
      }

      return ""
    } catch (e) {
      ComposeLogger.e(TAG, `destroy failed: ${e}`)
      return ""
    }
  }
}
