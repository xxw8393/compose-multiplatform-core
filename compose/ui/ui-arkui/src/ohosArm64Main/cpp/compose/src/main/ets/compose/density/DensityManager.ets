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
import hilog from '@ohos.hilog';
import common from '@ohos.app.ability.common';
import { Configuration } from '@ohos.app.ability.Configuration';
import { BusinessError } from '@ohos.base';
import { ConfigurationConstant } from '@kit.AbilityKit';
import { uiObserver } from '@kit.ArkUI';

const DOMAIN = 0x8001
const TAG = 'DensityManager'

interface ConfigurationWithWeight {
  fontWeightScale?: number;
  fontSizeScale?: number;
  boldText?: boolean | number;
}

export class DensityManager {
  private messenger: Messenger
  private uiCtx: UIContext
  private densityUpdateCallback: ((info: uiObserver.DensityInfo) => void) | null = null
  private applicationContext: common.ApplicationContext | null = null
  private environmentCallbackId: number = -1
  private disposed: boolean = false

  private lastConfig: ConfigurationWithWeight | null = null

  constructor(messenger: Messenger, uiCtx: UIContext) {
    this.messenger = messenger
    this.uiCtx = uiCtx
    this.messenger.onReceive("compose.ui:Density.getDensity", () => this.getDensity())
    this.messenger.onReceive("compose.ui:Density.getFontScale", () => this.getFontScale())
    this.messenger.onReceive("compose.ui:Density.getFontWeightScale", () => this.getFontWeightScale())
    this.messenger.onReceive("compose.ui:Density.getBoldTextEnabled", () => this.getBoldTextEnabled())
    this.messenger.onReceive("compose.ui:Density.getColorMode", () => this.getColorMode())
    this.messenger.onReceive("compose.ui:Density.onConfigurationUpdate", (configStr: string) => {
      // 收到通知后清空缓存，下次读取时会从 context 重新获取最新值
      this.lastConfig = null
      return ""
    })

    const that = this
    this.densityUpdateCallback = (_info: uiObserver.DensityInfo) => {
      hilog.info(DOMAIN, TAG, 'densityUpdate: display density changed');
      that.lastConfig = null
      that.messenger.send("compose.ui:Density.onConfigurationUpdate", "")
    }
    try {
      uiObserver.on('densityUpdate', this.uiCtx, this.densityUpdateCallback)
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'densityUpdate observer register error');
    }

    try {
      const context = getContext(this) as common.UIAbilityContext
      this.applicationContext = context.getApplicationContext()
      this.environmentCallbackId = this.applicationContext.on('environment', {
        onConfigurationUpdated(config: Configuration) {
          hilog.info(DOMAIN, TAG, 'FONT DensityManager receive onConfigurationUpdated from ApplicationContext');
          that.updateConfig(config)
          that.messenger.send("compose.ui:Density.onConfigurationUpdate", "")
        },
        onMemoryLevel(level: number) {}
      })
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'FONT DensityManager subscribe environment error');
    }
  }

  public dispose(): void {
    if (this.disposed) {
      return
    }
    this.disposed = true

    if (this.densityUpdateCallback) {
      try {
        uiObserver.off('densityUpdate', this.uiCtx, this.densityUpdateCallback)
      } catch (_e) {
        hilog.error(DOMAIN, TAG, 'densityUpdate observer unregister error');
      }
      this.densityUpdateCallback = null
    }

    try {
      if (this.applicationContext && this.environmentCallbackId >= 0) {
        this.applicationContext.off('environment', this.environmentCallbackId)
      }
    } catch (_e) {
      hilog.error(DOMAIN, TAG, 'FONT DensityManager unsubscribe environment error');
    }
    this.environmentCallbackId = -1
    this.applicationContext = null
    this.lastConfig = null
  }

  public updateConfig(config: Configuration) {
    this.lastConfig = config as ConfigurationWithWeight
  }

  private getDensity(): string {
    const density = vp2px(1)
    return density.toString()
  }

  private getFontScale(): string {
    let scale: number = 1.0;
    let source: string = "default";
    try {
      let config = this.lastConfig
      if (!config) {
        const context = getContext(this) as common.UIAbilityContext
        config = context.config as ConfigurationWithWeight
      }

      if (config && config.fontSizeScale !== undefined && config.fontSizeScale !== null) {
        scale = config.fontSizeScale
        source = "context_config"
      } else {
        const fp = fp2px(1)
        const vp = vp2px(1)
        if (vp !== 0) {
          scale = fp / vp
          source = "calc"
        }
      }
      hilog.info(DOMAIN, TAG, 'FONT getFontScale result: %{public}s, source: %{public}s', scale.toString(), source)
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'FONT getFontScale error')
    }
    return scale.toString()
  }

  private getFontWeightScale(): string {
    let weightScale: number = 1.0;
    let source: string = "initial";
    try {
      let config = this.lastConfig
      if (!config) {
        const context = getContext(this) as common.UIAbilityContext
        config = context.config as ConfigurationWithWeight
      }

      if (config && config.fontWeightScale !== undefined && config.fontWeightScale !== null) {
        weightScale = config.fontWeightScale
        source = "context_config"
      }
      hilog.info(DOMAIN, TAG, 'FONT getFontWeightScale result: %{public}s, source: %{public}s', weightScale.toString(), source)
    } catch (e) {
      const err = e as BusinessError
      hilog.error(DOMAIN, TAG, 'FONT getFontWeightScale error: %{public}s', err.message || err.name)
    }
    return weightScale.toString()
  }

  private getBoldTextEnabled(): string {
    let boldTextEnabled: boolean = false;
    let source: string = "initial";
    try {
      let config = this.lastConfig
      if (!config) {
        const context = getContext(this) as common.UIAbilityContext
        config = context.config as ConfigurationWithWeight
      }

      if (config) {
        // 1. 尝试直接读取 boldText (如果未来系统 API 支持)
        if (config.boldText !== undefined && config.boldText !== null) {
          boldTextEnabled = (typeof config.boldText === 'number') ? (config.boldText === 1) : !!config.boldText
          source = "context_config_boldText"
        }
        // 2. 兼容性逻辑：在某些鸿蒙版本中，粗体是通过 fontWeightScale 表现的
        // 如果系统没有显式的 boldText 字段，但 fontWeightScale > 1.0，
        // 在 Compose 侧我们需要将其识别为 bold 以触发 interceptFontWeight 中的基准加重 (+200)
        else if (config.fontWeightScale !== undefined && config.fontWeightScale > 1.0) {
          boldTextEnabled = true
          source = "compat_fontWeightScale"
        }

        // 打印所有 key 以便持续观察系统差异
        hilog.info(DOMAIN, TAG, 'FONT getBoldTextEnabled result: %{public}s, source: %{public}s, keys: %{public}s',
          boldTextEnabled.toString(), source, Object.keys(config).join(','))
      }
    } catch (e) {
      const err = e as BusinessError
      hilog.error(DOMAIN, TAG, 'FONT getBoldTextEnabled error: %{public}s', err.message || err.name)
    }
    return boldTextEnabled.toString()
  }

  /**
   * Normalized for Kotlin [DensityManager.getColorMode]:
   * "0" = dark, "1" = light, "-1" = NOT_SET / unresolved (Compose falls back to Skiko).
   * Uses [ConfigurationConstant.ColorMode] instead of raw numbers.
   */
  private getColorMode(): string {
    try {
      const context = getContext(this) as common.UIAbilityContext;
      let config: Configuration | undefined = undefined;
      if (this.lastConfig) {
        config = this.lastConfig as Configuration;
      } else {
        config = context.config as Configuration;
      }
      let colorMode: number | undefined = config?.colorMode;

      if (colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK) {
        return '0';
      }
      if (colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_LIGHT) {
        return '1';
      }
      return '-1';
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'FONT getColorMode error');
      return '-1';
    }
  }
}
