/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { systemShare } from '@kit.ShareKit';
import { uniformTypeDescriptor as utd } from '@kit.ArkData';
import { common } from '@kit.AbilityKit';
import { Messenger } from '../messenger/Messenger';
import { buffer } from '@kit.ArkTS';
import hilog from '@ohos.hilog';
import { fileUri } from '@kit.CoreFileKit';

const TAG: string = 'SystemShareProxy';
const DOMAIN: number = 0xA00000;

interface ShareItemData {
  type: string;
  content?: string;
  uri?: string;
  title?: string;
  description?: string;
  label?: string;
  thumbnail?: string;
  thumbnailUri?: string;
  extraData?: Record<string, string>;
}

interface ShareAnchorData {
  x: number;
  y: number;
  width: number;
  height: number;
}

interface ShareConfigData {
  previewMode?: string;
  selectionMode?: string;
  anchor?: ShareAnchorData;
  excludedAbilities?: number[];
}

interface ShareRequest {
  callbackId: string;
  items: ShareItemData[];
  config: ShareConfigData;
}

export class SystemShareProxy {
  private context: common.UIAbilityContext | null = null;
  private messenger: Messenger;

  constructor(messenger: Messenger) {
    this.messenger = messenger;
    messenger.onReceive("compose.share:show", (msg: string): string => {
      this.handleShow(msg);
      return "";
    });
  }

  initContext(ctx: common.UIAbilityContext): void {
    this.context = ctx;
  }

  private handleShow(message: string): void {
    let req: ShareRequest;
    try {
      req = JSON.parse(message) as ShareRequest;
    } catch (parseErr) {
      hilog.error(DOMAIN, TAG, 'handleShow: JSON parse failed: %{public}s', String(parseErr));
      return;
    }

    if (!req.items || req.items.length === 0) {
      hilog.error(DOMAIN, TAG, 'handleShow: empty share items');
      this.messenger.send("compose.share:failed",
        JSON.stringify({
          callbackId: req.callbackId,
          error: 'share items is empty'
        }));
      return;
    }

    if (!this.context) {
      hilog.error(DOMAIN, TAG, 'handleShow: context is null');
      this.messenger.send("compose.share:failed",
        JSON.stringify({
          callbackId: req.callbackId,
          error: 'context is null'
        }));
      return;
    }

    try {
      const firstRecord: systemShare.SharedRecord = this.buildRecord(req.items[0]);
      const sharedData: systemShare.SharedData = new systemShare.SharedData(firstRecord);

      for (let i = 1; i < req.items.length; i++) {
        sharedData.addRecord(this.buildRecord(req.items[i]));
      }

      const options: systemShare.ShareControllerOptions = {
        previewMode: req.config.previewMode === 'detail'
          ? systemShare.SharePreviewMode.DETAIL
          : systemShare.SharePreviewMode.DEFAULT,
        selectionMode: req.config.selectionMode === 'batch'
          ? systemShare.SelectionMode.BATCH
          : systemShare.SelectionMode.SINGLE
      };

      if (req.config.anchor) {
        options.anchor = {
          windowOffset: { x: req.config.anchor.x, y: req.config.anchor.y },
          size: { width: req.config.anchor.width, height: req.config.anchor.height }
        };
      }

      if (req.config.excludedAbilities && req.config.excludedAbilities.length > 0) {
        options.excludedAbilities = req.config.excludedAbilities;
      }

      const controller: systemShare.ShareController = new systemShare.ShareController(sharedData);
      let completed: boolean = false;

      try {
        controller.on('shareCompleted', (result: systemShare.ShareOperationResult) => {
          completed = true;
          hilog.info(
            DOMAIN,
            TAG,
            'share completed, callbackId=%{public}s, targetApp=%{public}s',
            req.callbackId,
            result?.targetAbilityInfo?.name ?? 'null'
          );
          this.messenger.send("compose.share:completed",
            JSON.stringify({
              callbackId: req.callbackId,
              targetApp: result?.targetAbilityInfo?.name ?? null
            }));
        });
      } catch (_e) {
        hilog.warn(DOMAIN, TAG, 'shareCompleted listener not supported');
      }

      controller.on('dismiss', () => {
        if (!completed) {
          hilog.info(DOMAIN, TAG, 'share cancelled, callbackId=%{public}s', req.callbackId);
          this.messenger.send("compose.share:cancelled",
            JSON.stringify({ callbackId: req.callbackId }));
        }
      });

      hilog.info(
        DOMAIN,
        TAG,
        'show share panel, callbackId=%{public}s, itemCount=%{public}d',
        req.callbackId,
        req.items.length
      );

      controller.show(this.context, options)
        .then(() => {
          hilog.info(DOMAIN, TAG, 'show share panel success, callbackId=%{public}s', req.callbackId);
        })
        .catch((err: Error) => {
          hilog.error(DOMAIN, TAG, 'show share panel failed: %{public}s', err.message);
          this.messenger.send("compose.share:failed",
            JSON.stringify({ callbackId: req.callbackId, error: err.message }));
        });
    } catch (e) {
      const err: Error = e as Error;
      hilog.error(DOMAIN, TAG, 'handleShow failed: %{public}s', err.message);
      this.messenger.send("compose.share:failed",
        JSON.stringify({ callbackId: req.callbackId, error: err.message }));
    }
  }

  private buildRecord(item: ShareItemData): systemShare.SharedRecord {
    const r: systemShare.SharedRecord = {
      utd: this.toUtd(item.type, item.uri),
    };

    if (item.content) {
      r.content = item.content;
    }

    if (item.uri) {
      if (item.uri.startsWith('file:///')) {
        const sandboxPath = item.uri.substring('file://'.length);
        r.uri = fileUri.getUriFromPath(sandboxPath);
      } else {
        r.uri = item.uri;
      }
    }

    if (item.title) {
      r.title = item.title;
    }
    if (item.description) {
      r.description = item.description;
    }
    if (item.label) {
      r.label = item.label;
    }

    if (item.thumbnail) {
      r.thumbnail = this.base64ToUint8Array(item.thumbnail);
    } else if (item.thumbnailUri) {
      r.thumbnailUri = item.thumbnailUri;
    }

    if (item.extraData) {
      r.extraData = item.extraData;
    }

    return r;
  }

  private toUtd(type: string, uri?: string): string {
    switch (type) {
      case 'text':
        return utd.UniformDataType.PLAIN_TEXT;
      case 'link':
        return utd.UniformDataType.HYPERLINK;
      case 'html':
        return utd.UniformDataType.HTML;
      case 'image':
        if (uri?.endsWith('.png')) {
          return utd.UniformDataType.PNG;
        }
        if (uri?.endsWith('.jpg') || uri?.endsWith('.jpeg')) {
          return utd.UniformDataType.JPEG;
        }
        return utd.UniformDataType.IMAGE;
      case 'video':
        return utd.UniformDataType.VIDEO;
      case 'audio':
        return utd.UniformDataType.AUDIO;
      default:
        return utd.UniformDataType.FILE;
    }
  }

  private base64ToUint8Array(b64: string): Uint8Array {
    const buf: buffer.Buffer = buffer.from(b64, 'base64');
    const arr: Uint8Array = new Uint8Array(buf.length);
    for (let i = 0; i < buf.length; i++) {
      arr[i] = buf[i];
    }
    return arr;
  }

  destroy(): void {
    this.context = null;
  }
}
