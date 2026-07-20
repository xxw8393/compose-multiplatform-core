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

import { Messenger } from '../messenger/Messenger';
import pasteboard from '@ohos.pasteboard';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "ClipboardProxy"

export class ClipboardProxy {
  private messenger: Messenger
  private cachedText: string = ""

  constructor(messenger: Messenger) {
    this.messenger = messenger
    this.messenger.onReceive("compose.ui.Clipboard:setText", (message) => this.setText(message));
    this.messenger.onReceive("compose.ui.Clipboard:getText", (message) => this.getText(message));
    this.messenger.onReceive("compose.ui.Clipboard:hasText", (message) => this.hasText(message));
  }

  private setText(message: string): string {
    // Cache in-process to make copy->paste within the app reliable even if system pasteboard read fails.
    this.cachedText = (typeof message === 'string') ? message : String(message)
    try {
      const data = pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN, this.cachedText)
      pasteboard.getSystemPasteboard().setDataSync(data)
    } catch (e) {
      ComposeLogger.e(TAG, "setText setDataSync failed, fallback to cachedText only. err=" + e)
    }
    return ""
  }

  private getText(message: string): string {
    try {
      const pb = pasteboard.getSystemPasteboard()
      if (!pb.hasDataSync()) {
        return this.cachedText
      }

      const data: pasteboard.PasteData = pb.getDataSync()

      // Prefer the primary plain-text API.
      const primaryText: string = data.getPrimaryText()
      if (primaryText.length > 0) {
        this.cachedText = primaryText
        return primaryText
      }

      // Fallback: try the first record and convert to plain text.
      if (data.getRecordCount() > 0) {
        const record: pasteboard.PasteDataRecord = data.getRecord(0)
        const recordText: string = record.toPlainText()
        if (recordText.length > 0) {
          this.cachedText = recordText
          return recordText
        }
      }

      // ComposeLogger.e(TAG, "getText: primary is empty, fallback to cachedText. dataKeys=" + Object.keys(data ?? {}))
      return this.cachedText
    } catch (e) {
      ComposeLogger.e(TAG, "getText failed: " + e)
      return this.cachedText
    }
  }

  private hasText(message: string): string {
    const text = this.getText("")
    return (typeof text === 'string' && text.length > 0) ? "true" : "false"
  }
}