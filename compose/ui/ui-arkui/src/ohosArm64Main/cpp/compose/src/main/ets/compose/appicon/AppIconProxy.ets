/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { DrawableDescriptor } from '@kit.ArkUI';
import { image } from '@kit.ImageKit';
import { fileIo } from '@kit.CoreFileKit';
import { common } from '@kit.AbilityKit';
import { Messenger } from '../messenger/Messenger';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = 'AppIconProxy';
const MESSAGE_TYPE = 'compose.ui:getAppIconPath';
const ICON_CACHE_FILE_NAME = 'app_icon.rgba';
const COMPOSE_CACHE_DIR_NAME = 'compose';

export class AppIconProxy {
  private messenger: Messenger;
  private context: common.UIAbilityContext;
  private iconCacheWarmUpTask: Promise<void> | null = null;

  constructor(messenger: Messenger, context: common.UIAbilityContext) {
    this.messenger = messenger;
    this.context = context;
    this.registerHandlers();
    this.startWarmUpIconCache();
  }

  private registerHandlers(): void {
    this.messenger.onReceive(MESSAGE_TYPE, () => this.getIconCachePathOrEmpty());
  }

  private get composeCacheDirPath(): string {
    return `${this.context.cacheDir}/${COMPOSE_CACHE_DIR_NAME}`;
  }

  private get iconCachePath(): string {
    return `${this.composeCacheDirPath}/${ICON_CACHE_FILE_NAME}`;
  }

  private hasIconCacheFile(): boolean {
    return fileIo.accessSync(this.iconCachePath);
  }

  private getIconCachePathOrEmpty(): string {
    try {
      if (!this.hasIconCacheFile()) {
        this.startWarmUpIconCache();
        return '';
      }
      return this.iconCachePath;
    } catch (e) {
      const err = e as Error;
      ComposeLogger.e(TAG, `getIconCachePathOrEmpty error: ${err.message}`);
      return '';
    }
  }

  private ensureComposeCacheDir(): void {
    if (!fileIo.accessSync(this.composeCacheDirPath)) {
      fileIo.mkdirSync(this.composeCacheDirPath);
    }
  }

  private startWarmUpIconCache(): void {
    if (this.iconCacheWarmUpTask !== null) {
      return;
    }
    this.iconCacheWarmUpTask = this.warmUpIconCache().finally(() => {
      this.iconCacheWarmUpTask = null;
    });
  }

  private async warmUpIconCache(): Promise<void> {
    try {
      if (this.hasIconCacheFile()) {
        return;
      }
      this.ensureComposeCacheDir();

      const iconId = this.context.applicationInfo.iconId;
      const drawable = this.context.resourceManager.getDrawableDescriptor(iconId) as DrawableDescriptor;
      const pixelMap: image.PixelMap = drawable.getPixelMap();
      const info: image.ImageInfo = await pixelMap.getImageInfo();
      const width: number = info.size.width;
      const height: number = info.size.height;
      const pixelBufSize = width * height * 4;

      const pixelBuffer = new ArrayBuffer(pixelBufSize);
      pixelMap.readPixelsToBufferSync(pixelBuffer);

      const totalSize = 8 + pixelBufSize;
      const fileBuffer = new ArrayBuffer(totalSize);
      const headerView = new DataView(fileBuffer);
      headerView.setInt32(0, width, true);
      headerView.setInt32(4, height, true);
      new Uint8Array(fileBuffer, 8).set(new Uint8Array(pixelBuffer));

      const file = fileIo.openSync(
        this.iconCachePath,
        fileIo.OpenMode.CREATE | fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC
      );
      try {
        const writtenSize: number = fileIo.writeSync(file.fd, fileBuffer);
        if (writtenSize !== totalSize) {
          throw new Error(`write incomplete, expected=${totalSize}, actual=${writtenSize}`);
        }
      } finally {
        fileIo.closeSync(file.fd);
      }
    } catch (e) {
      const err = e as Error;
      ComposeLogger.e(TAG, `warmUpIconCache error: ${err.message}`);
    }
  }
}