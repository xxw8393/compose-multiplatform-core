/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { Configuration } from '@ohos.app.ability.Configuration';
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { ArkUIRootView } from './ArkUIRootView';
import { RotateScreenManager } from './RotateScreenManager';
import { TextToolbarParams } from './texttoolbar/TextToolbar';
import { common } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import observer from '@ohos.arkui.observer';
import { KeyboardManager } from './keyboard/KeyboardManager';
import { PhysicalKeyboardManager } from './keyboard/PhysicalKeyboardManager';
import { ComponentLifecycleImpl } from './lifecycle/ComponentLifecycle';
import { initLocaleAndStringProviders } from './locale/LocaleProvider';
import { ControllerManager } from './ControllerManager';
import { ComposeMessengerServices } from './ComposeMessengerServices';
import ComposeLogger from './logger/ComposeLogger';
import 'libskikobridge.so';   // init skikobridge napi (merged into compose cpp)

/**
 * Selects who owns [ArkUIViewController] page visibility transitions.
 *
 * [RouterPageAuto] is suitable when one ArkUI Router page owns one Compose host.
 * [HostManaged] is required for nested navigation containers that host multiple
 * Compose controllers inside the same Router page.
 */
export enum ComposeLifecycleMode {
  RouterPageAuto = 0,
  HostManaged = 1,
}

/** Matches ApplicationContext EnvironmentCallback; declared locally for ArkTS strict typing. */
interface ComposeEnvironmentCallback {
  onConfigurationUpdated(config: Configuration): void;
  onMemoryLevel(level: number): void;
}

class ComposeEnvironmentCallbackImpl implements ComposeEnvironmentCallback {
  private readonly host: ComposeComponentHost;

  constructor(host: ComposeComponentHost) {
    this.host = host;
  }

  onConfigurationUpdated(_config: Configuration): void {
    // Full density/font path lives in DensityManager; required for EnvironmentCallback shape.
  }

  onMemoryLevel(level: number): void {
    this.host.dispatchEnvironmentMemoryLevel(level);
  }
}

/**
 * Component host for OHRenderCompose and SkiaRenderCompose.
 *
 * Owns the ArkUI node slots (back/fore/touchable root views), the component
 * lifecycle, screen-change listener, keyboard manager, and the messenger
 * services bundle (via ComposeMessengerServices).
 *
 * ArkTS @Component structs cannot share state/logic through inheritance.
 * This class uses the Composition pattern to consolidate the initialization,
 * lifecycle, and infrastructure plumbing present in both render-mode components.
 *
 * @State / @Prop / @Require decorated properties must remain in each @Component
 * struct — only non-decorated fields and methods live here.
 */
export class ComposeComponentHost {
  touchableRootView: ArkUIRootView = new ArkUIRootView();
  foreRootView: ArkUIRootView = new ArkUIRootView();
  backRootView: ArkUIRootView = new ArkUIRootView();
  readonly lifecycle: ComponentLifecycleImpl = new ComponentLifecycleImpl();
  readonly msgService: ComposeMessengerServices = new ComposeMessengerServices();
  keyboardManager: KeyboardManager | null = null;
  physicalKeyboardManager: PhysicalKeyboardManager | null = null;
  private readonly screenChangeManager = new RotateScreenManager();
  private refreshId: number | undefined = undefined;
  private controller: InternalArkUIViewController | null = null;
  private uiCtx: UIContext | null = null;
  private abilityContext: common.UIAbilityContext | null = null;
  private ownerPageId: string | undefined = undefined;
  private lifecycleMode: ComposeLifecycleMode = ComposeLifecycleMode.RouterPageAuto;
  private routerPageObserverRegistered: boolean = false;
  private environmentCallback: ComposeEnvironmentCallback | null = null;
  private environmentCallbackId: number = -1;
  private lastCoordinatePayload: string | null = null;
  /** Best-effort: updated from [windowStage] events (same source as [WindowStageManager]). */
  private appInForegroundByWindowStage: boolean = true;
  private windowStageForegroundRelease: (() => void) | null = null;

  private readonly pageStateListener: (info: observer.RouterPageInfo) => void = (info) => {
    const ownerPageId = this.ownerPageId;
    const matched = ownerPageId !== undefined && ownerPageId.length > 0 && ownerPageId === info.pageId;
    if (!matched || !this.controller) {
      return;
    }
    if (info.state === observer.RouterPageState.ON_PAGE_SHOW) {
      this.controller.onPageShow();
    } else if (info.state === observer.RouterPageState.ON_PAGE_HIDE) {
      this.controller.onPageHide();
    }
  }

  /**
   * Invoked by [ComposeEnvironmentCallbackImpl] when ApplicationContext reports onMemoryLevel.
   */
  dispatchEnvironmentMemoryLevel(level: number): void {
    const fg = this.appInForegroundByWindowStage ? '1' : '0';
    const payload = `${level},${fg}`;
    ComposeLogger.i(
      'ComposeComponentHost',
      `LowMemory event received level=${level} foreground=${fg}, payload=${payload}`
    );
    this.msgService.messenger.send('compose.ui:LowMemory.notify', payload);
  }

  /**
   * Lifecycle entry point: locale init, controller binding, messenger services, context setup.
   * Call this at the start of @Component.aboutToAppear(), before any mode-specific setup.
   * @param preComposed when true, controller init/initContext/initUIContext/aboutToAppear are
   * skipped (already done by PreCompose); only messenger/lifecycle/observer setup runs.
   */
  onAppear(
    componentId: string,
    ctrl: InternalArkUIViewController,
    uiCtx: UIContext,
    abilityCtx: common.UIAbilityContext,
    ownerPageId: string | undefined,
    lifecycleMode: ComposeLifecycleMode,
    onBackPressed: (() => boolean) | undefined,
    onTextToolbarUpdate: (params: TextToolbarParams) => void,
    onTextToolbarReset: () => void,
    preComposed: boolean = false
  ): void {
    this.lifecycle.prepareForAppear();
    this.controller = ctrl;
    this.uiCtx = uiCtx;
    this.abilityContext = abilityCtx;
    this.lifecycleMode = lifecycleMode;
    this.ownerPageId = lifecycleMode === ComposeLifecycleMode.RouterPageAuto ? ownerPageId : undefined;
    const localeAndStringProvider = initLocaleAndStringProviders(abilityCtx, this.msgService.messenger)
    if (!preComposed) {
      ctrl.init(componentId, this.backRootView, this.foreRootView, this.touchableRootView);
    }
    ctrl.registerLocaleAndStringProvider(localeAndStringProvider);
    ControllerManager.setInstance(ctrl);
    this.msgService.init(ctrl, uiCtx, abilityCtx, this.lifecycle, onBackPressed, onTextToolbarUpdate, onTextToolbarReset);
    if (!preComposed) {
      ctrl.initContext(abilityCtx);
      ctrl.initUIContext(uiCtx);
      ctrl.aboutToAppear();
    }

    this.registerWindowStageForegroundHint(abilityCtx);

    // Application-level low memory; payload `rawLevel,foreground` (1/0). [level] is
    // AbilityConstant.MemoryLevel (typically 0=moderate, 1=low, 2=critical — verify in SDK).
    try {
      const appCtx = abilityCtx.getApplicationContext();
      this.environmentCallback = new ComposeEnvironmentCallbackImpl(this);
      this.environmentCallbackId = appCtx.on('environment', this.environmentCallback);
      ComposeLogger.i('ComposeComponentHost', 'ApplicationContext environment registered (onMemoryLevel → LowMemory.notify)');
    } catch (e) {
      ComposeLogger.w('ComposeComponentHost', `ApplicationContext environment register failed: ${e}`);
    }

    if (lifecycleMode === ComposeLifecycleMode.RouterPageAuto) {
      try {
        uiCtx.getUIObserver().on('routerPageUpdate', this.pageStateListener);
        this.routerPageObserverRegistered = true;
        ComposeLogger.i(
          'ComposeComponentHost',
          `Lifecycle routing mode=RouterPageAuto pageId=${ownerPageId ?? ''}`
        );
      } catch (e) {
        ComposeLogger.w('ComposeComponentHost', `UIObserver not supported or failed: ${e}`);
      }
    } else {
      ComposeLogger.i('ComposeComponentHost', 'Lifecycle routing mode=HostManaged');
    }
  }

  /**
   * Register screen rotation callbacks.
   * @param ctx  The @Component struct instance — used as a stable key for unregistration.
   * @param ctrl The controller for requestSyncRefresh / cancelSyncRefresh.
   */
  registerScreenChange(ctx: object, ctrl: InternalArkUIViewController): void {
    this.screenChangeManager.registerScreenChange(ctx, {
      onScreenChangeStart: (): void => {
        this.refreshId && ctrl.cancelSyncRefresh(this.refreshId);
        this.refreshId = ctrl.requestSyncRefresh();
      },
      onScreenChangeEnd: (): void => {
        this.refreshId && ctrl.cancelSyncRefresh(this.refreshId);
        this.refreshId = undefined;
      },
    });
  }

  /**
   * Create and start keyboard manager + lifecycle. Call after registerScreenChange().
   */
  startKeyboard(abilityCtx: common.UIAbilityContext, ctrl: InternalArkUIViewController): void {
    this.physicalKeyboardManager?.aboutToDisappear();
    this.keyboardManager?.aboutToDisappear();
    this.physicalKeyboardManager = new PhysicalKeyboardManager(this.msgService.messenger);
    this.physicalKeyboardManager.aboutToAppear();
    this.keyboardManager = new KeyboardManager(abilityCtx, ctrl);
    this.keyboardManager.aboutToAppear();
    this.lifecycle.aboutToAppear();
  }

  /**
   * Configuration update: delegate to messenger services.
   */
  onConfigurationUpdate(config: Configuration, ctrl: InternalArkUIViewController): void {
    this.msgService.onConfigurationUpdate(config, ctrl);
  }

  /** Reports this Compose host's window/screen offsets in physical pixels. */
  reportCoordinateOffsets(componentId: string): void {
    const uiCtx = this.uiCtx;
    if (uiCtx === null) {
      return;
    }
    try {
      const info = uiCtx.getComponentUtils().getRectangleById(componentId);
      const payload = `${info.windowOffset.x},${info.windowOffset.y},${info.screenOffset.x},${info.screenOffset.y}`;
      if (payload === this.lastCoordinatePayload) {
        return;
      }
      this.lastCoordinatePayload = payload;
      this.msgService.messenger.send('compose.ui:CoordinateOffsets.update', payload);
    } catch (e) {
      ComposeLogger.w(
        'ComposeCoordinates',
        `Coordinate query failed componentId=${componentId}, error=${e}`
      );
    }
  }

  /**
   * Unregister screen change listener. Use the same struct instance passed to registerScreenChange().
   */
  unregisterScreenChange(ctx: object): void {
    this.screenChangeManager.unregisterScreenChange(ctx);
  }

  /**
   * Lifecycle exit point: keyboard manager + lifecycle teardown.
   * Call from @Component.aboutToDisappear() after any mode-specific cleanup.
   */
  onDisappear(): void {
    this.windowStageForegroundRelease?.();
    this.windowStageForegroundRelease = null;

    try {
      const appCtx = this.abilityContext?.getApplicationContext();
      if (appCtx != null && this.environmentCallbackId >= 0) {
        appCtx.off('environment', this.environmentCallbackId);
      }
    } catch (_e) {
      // ignore
    }
    this.environmentCallback = null;
    this.environmentCallbackId = -1;

    if (this.routerPageObserverRegistered) {
      try {
        this.uiCtx?.getUIObserver().off('routerPageUpdate', this.pageStateListener);
      } catch (e) {
        // ignore
      }
    }
    this.routerPageObserverRegistered = false;
    this.ownerPageId = undefined;
    this.lifecycleMode = ComposeLifecycleMode.RouterPageAuto;
    this.keyboardManager?.aboutToDisappear();
    this.keyboardManager = null;
    this.physicalKeyboardManager?.aboutToDisappear();
    this.physicalKeyboardManager = null;
    this.lifecycle.aboutToDisappear();
    if (this.lastCoordinatePayload !== null) {
      this.msgService.messenger.send('compose.ui:CoordinateOffsets.clear', '');
      this.lastCoordinatePayload = null;
    }
    this.msgService.dispose();
    this.refreshId = undefined;
    this.controller = null;
    this.uiCtx = null;
    this.abilityContext = null;
  }

  private registerWindowStageForegroundHint(abilityCtx: common.UIAbilityContext): void {
    try {
      const ws = abilityCtx.windowStage;
      const hostRef = this;
      const cb = (event: window.WindowStageEventType): void => {
        let changed = false;
        switch (event) {
          case window.WindowStageEventType.RESUMED:
          case window.WindowStageEventType.SHOWN:
          case window.WindowStageEventType.ACTIVE:
            if (!hostRef.appInForegroundByWindowStage) {
              hostRef.appInForegroundByWindowStage = true;
              changed = true;
            }
            break;
          case window.WindowStageEventType.PAUSED:
          case window.WindowStageEventType.HIDDEN:
          case window.WindowStageEventType.INACTIVE:
            if (hostRef.appInForegroundByWindowStage) {
              hostRef.appInForegroundByWindowStage = false;
              changed = true;
            }
            break;
          default:
            break;
        }
        if (changed) {
          ComposeLogger.i(
            'ComposeComponentHost',
            `WindowStage foreground hint updated by event=${event}, foreground=${hostRef.appInForegroundByWindowStage}`
          );
        }
      };
      ws.on('windowStageEvent', cb);
      this.windowStageForegroundRelease = (): void => {
        try {
          ws.off('windowStageEvent', cb);
        } catch (_e) {
          // ignore
        }
      };
      ComposeLogger.i('ComposeComponentHost', 'WindowStage foreground hint listener registered');
    } catch (e) {
      ComposeLogger.w('ComposeComponentHost', `WindowStage foreground hint register failed: ${e}`);
    }
  }
}
