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
import { display, uiObserver } from '@kit.ArkUI';

const DOMAIN = 0x8001
const TAG = 'DensityManager'
// Sync with Kotlin: RootColumnOverflowReporter.MinScaleFactor,
// RowColumnMeasurePolicy.MinRootColumnOverflowScale, DensityManager.kt.MinDensityScale.
const MIN_DPI_SCALE = 0.85
const MAX_DPI_SCALE = 1.0

interface ConfigurationWithWeight {
  fontWeightScale?: number;
  fontSizeScale?: number;
}

export class DensityManager {
  private messenger: Messenger
  private uiCtx: UIContext
  private densityUpdateCallback: ((info: uiObserver.DensityInfo) => void) | null = null
  private displayChangeCallback: (() => void) | null = null
  private applicationContext: common.ApplicationContext | null = null
  private environmentCallbackId: number = -1
  private disposed: boolean = false
  /** Optional ArkTS-side listener (e.g. Fusion RenderNode refresh); backends register via host. */
  private onDensityNotified: (() => void) | null = null

  private lastConfig: ConfigurationWithWeight | null = null
  /**
   * Fallback when [UIAbilityContext.config] omits `fontWeightScale` (~50–100ms lag after task switch).
   * Do **not** prefer this over live ability config — sticky snapshot caused mixed glyph weights in Compose.
   */
  private latestFontWeightScale: number | null = null
  /** Last density ratio (vp2px(1)) that triggered a Kotlin sync; skips LTPO refresh-rate-only display.change. */
  private lastNotifiedDensity: number = -1
  private dpiScale: number = MAX_DPI_SCALE

  constructor(messenger: Messenger, uiCtx: UIContext, onDensityNotified?: () => void) {
    this.messenger = messenger
    this.uiCtx = uiCtx
    this.onDensityNotified = onDensityNotified ?? null
    this.messenger.onReceive("compose.ui:Density.getDensity", () => this.getDensity())
    this.messenger.onReceive("compose.ui:Density.getFontScale", () => this.getFontScale())
    this.messenger.onReceive("compose.ui:Density.getFontWeightScale", () => this.getFontWeightScale())
    this.messenger.onReceive("compose.ui:Density.getColorMode", () => this.getColorMode())
    this.messenger.onReceive("compose.ui:Density.updateDpiScale", (scale: string) => this.updateDpiScale(scale))
    this.messenger.onReceive("compose.ui:Density.onConfigurationUpdate", (configStr: string) => {
      // Empty cache after receiving notification, retrieve latest value from context next time read
      this.lastConfig = null
      return ""
    })

    const that = this
    this.densityUpdateCallback = (_info: uiObserver.DensityInfo) => {
      that.notifyDensityChanged('densityUpdate')
    }
    try {
      uiObserver.on('densityUpdate', this.uiCtx, this.densityUpdateCallback)
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'densityUpdate observer register error');
    }

    this.displayChangeCallback = () => {
      that.notifyDensityChanged('display.change')
    }
    try {
      display.on('change', this.displayChangeCallback)
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'display.on(change) register error');
    }

    try {
      const context = getContext(this) as common.UIAbilityContext
      this.applicationContext = context.getApplicationContext()
      this.environmentCallbackId = this.applicationContext.on('environment', {
        onConfigurationUpdated(config: Configuration) {
          hilog.info(DOMAIN, TAG, 'FONT DensityManager receive onConfigurationUpdated from ApplicationContext');
          that.updateConfig(config)
          that.notifyDensityChanged('environment')
        },
        onMemoryLevel(level: number) {}
      })
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'FONT DensityManager subscribe environment error');
    }

    this.seedFontWeightScaleFromContext()
  }

  private seedFontWeightScaleFromContext(): void {
    this.syncFontWeightScaleFromAbilityContext('seed')
  }

  /** Live ability config first; updates [latestFontWeightScale] when the field is present. */
  private syncFontWeightScaleFromAbilityContext(reason: string): void {
    try {
      const context = getContext(this) as common.UIAbilityContext
      const config = context.config as ConfigurationWithWeight
      if (config?.fontWeightScale !== undefined && config.fontWeightScale !== null) {
        this.latestFontWeightScale = config.fontWeightScale
        hilog.debug(
          DOMAIN,
          TAG,
          'FONT syncFontWeightScale reason=%{public}s value=%{public}f',
          reason,
          config.fontWeightScale,
        )
      }
    } catch (_e) {
      // ignore
    }
  }

  private notifyDensityChanged(source: string): void {
    const density = vp2px(1)
    const densityOnlySource = source === 'display.change' || source === 'densityUpdate'
    if (densityOnlySource && this.lastNotifiedDensity === density) {
      hilog.debug(DOMAIN, TAG, 'notifyDensityChanged skipped source=%{public}s vp2px(1)=%{public}f unchanged',
        source, density)
      return
    }
    this.lastConfig = null
    this.syncFontWeightScaleFromAbilityContext('notifyDensityChanged')
    this.lastNotifiedDensity = density
    hilog.info(DOMAIN, TAG, 'notifyDensityChanged source=%{public}s vp2px(1)=%{public}f', source, density)
    // Kotlin updates scene.density / LocalDensity; ArkTS backends may refresh native mapping separately.
    this.messenger.send("compose.ui:Density.onConfigurationUpdate", density.toString())
    try {
      this.onDensityNotified?.()
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'onDensityNotified failed: %{public}s', String(e))
    }
  }

  public onDestroy(): void {
    this.dispose()
  }

  public dispose(): void {
    if (this.disposed) {
      return
    }
    this.disposed = true

    if (this.densityUpdateCallback) {
      try {
        uiObserver.off('densityUpdate', this.uiCtx, this.densityUpdateCallback)
      } catch (e) {
        hilog.error(DOMAIN, TAG, 'densityUpdate observer unregister error');
      }
      this.densityUpdateCallback = null
    }

    if (this.displayChangeCallback) {
      try {
        display.off('change', this.displayChangeCallback)
      } catch (e) {
        hilog.error(DOMAIN, TAG, 'display.off(change) unregister error');
      }
      this.displayChangeCallback = null
    }

    try {
      if (this.applicationContext && this.environmentCallbackId >= 0) {
        this.applicationContext.off('environment', this.environmentCallbackId)
      }
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'FONT DensityManager unsubscribe environment error');
    }
    this.environmentCallbackId = -1
    this.applicationContext = null
    this.lastConfig = null
    this.onDensityNotified = null
  }

  public updateConfig(config: Configuration) {
    const withWeight = config as ConfigurationWithWeight
    this.lastConfig = withWeight
    if (withWeight.fontWeightScale !== undefined && withWeight.fontWeightScale !== null) {
      this.latestFontWeightScale = withWeight.fontWeightScale
    }
  }

  private getDensity(): string {
    const density = vp2px(1) * this.dpiScale
    return density.toString()
  }

  private updateDpiScale(scale: string): string {
    const requestedScale = Number(scale)
    if (Number.isNaN(requestedScale)) {
      hilog.error(DOMAIN, TAG, 'updateDpiScale invalid scale: %{public}s', scale)
      return this.dpiScale.toString()
    }
    this.dpiScale = Math.min(MAX_DPI_SCALE, Math.max(MIN_DPI_SCALE, requestedScale))
    hilog.info(DOMAIN, TAG, 'updateDpiScale result: %{public}s', this.dpiScale.toString())
    return this.dpiScale.toString()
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
      this.syncFontWeightScaleFromAbilityContext('getFontWeightScale')
      let config = this.lastConfig
      if (!config) {
        const context = getContext(this) as common.UIAbilityContext
        config = context.config as ConfigurationWithWeight
      }
      if (config && config.fontWeightScale !== undefined && config.fontWeightScale !== null) {
        weightScale = config.fontWeightScale
        this.latestFontWeightScale = config.fontWeightScale
        source = "context_config"
      } else if (this.latestFontWeightScale !== null) {
        weightScale = this.latestFontWeightScale
        source = "environment_snapshot"
      }
      hilog.info(DOMAIN, TAG, 'FONT getFontWeightScale result: %{public}s, source: %{public}s', weightScale.toString(), source)
    } catch (e) {
      const err = e as BusinessError
      hilog.error(DOMAIN, TAG, 'FONT getFontWeightScale error: %{public}s', err.message || err.name)
    }
    return weightScale.toString()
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
