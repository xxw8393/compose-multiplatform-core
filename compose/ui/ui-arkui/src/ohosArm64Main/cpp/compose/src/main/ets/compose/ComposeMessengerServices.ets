/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { Configuration } from '@ohos.app.ability.Configuration';
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { MessengerImpl } from './messenger/Messenger';
import { TextToolbar, TextToolbarParams } from './texttoolbar/TextToolbar';
import { ClipboardProxy } from './clipboard/ClipboardProxy';
import { HapticFeedbackProxy } from './hapticfeedback/HapticFeedbackProxy';
import { common } from '@kit.AbilityKit';
import { BackHandler } from './backhandler/BackHandler';
import { DensityManager } from './density/DensityManager';
import { ComponentLifecycleImpl } from './lifecycle/ComponentLifecycle';
import { WindowStageManager } from './window/WindowStageManager';
import { DragAndDropProxy } from './draganddrop/DragAndDropProxy';
import { AppIconProxy } from './appicon/AppIconProxy';
import { DeviceInfoProxy } from './device/DeviceInfoProxy';
import { AccessibilityStateManager, syncAccessibilityEnabledToKotlin } from './accessibility/AccessibilityStateManager';
import { SystemShareProxy } from './share/SystemShareProxy';
import { installCameraEnsureStub } from './camera/CameraBridge';
import ComposeLogger from './logger/ComposeLogger';

const TAG = 'ComposeMessengerServices';

/**
 * Messenger-based proxy services for OHRenderCompose and SkiaRenderCompose.
 *
 * Encapsulates the messenger bus and all feature proxies that depend on it:
 * text toolbar, clipboard, haptic feedback, back handler, density, window state,
 * drag-and-drop, and accessibility state sync (shared across render backends).
 *
 * Owned by ComposeComponentHost; never instantiated directly by @Component structs.
 */
export class ComposeMessengerServices {
  readonly messenger: MessengerImpl = new MessengerImpl();
  textToolbar: TextToolbar | null = null;
  clipboardProxy: ClipboardProxy | null = null;
  hapticFeedbackProxy: HapticFeedbackProxy | null = null;
  backHandler: BackHandler | null = null;
  densityManager: DensityManager | null = null;
  windowStateManager: WindowStageManager | null = null;
  /** Shared by FusionRenderer and SkiaRender — not tied to either render backend. */
  accessibilityStateManager: AccessibilityStateManager | null = null;
  dragAndDropProxy: DragAndDropProxy | null = null;
  appIconProxy: AppIconProxy | null = null;
  deviceInfoProxy: DeviceInfoProxy | null = null;
  systemShareProxy: SystemShareProxy | null = null;
  private densitySyncCallbacks: Array<() => void> = [];

  /**
   * Register a backend-owned callback for display density changes (ArkTS side).
   * Fusion registers RenderNode refresh here; Skia typically does not register.
   * Driven by DensityManager / onConfigurationUpdate — not by a Kotlin messenger round-trip.
   */
  registerDensitySyncCallback(callback: () => void): void {
    this.densitySyncCallbacks.push(callback);
  }

  unregisterDensitySyncCallback(callback: () => void): void {
    this.densitySyncCallbacks = this.densitySyncCallbacks.filter((cb) => cb !== callback);
  }

  private notifyDensitySyncCallbacks(): void {
    for (const callback of this.densitySyncCallbacks) {
      try {
        callback();
      } catch (e) {
        ComposeLogger.w(TAG, `density sync callback failed: ${e}`);
      }
    }
  }

  /**
   * Wire the messenger bus and create all proxy services.
   */
  init(
    ctrl: InternalArkUIViewController,
    uiCtx: UIContext,
    abilityCtx: common.UIAbilityContext,
    lifecycle: ComponentLifecycleImpl,
    onBackPressed: (() => boolean) | undefined,
    onTextToolbarUpdate: (params: TextToolbarParams) => void,
    onTextToolbarReset: () => void
  ): void {
    this.dispose();
    ctrl.initMessenger(this.messenger);
    this.messenger.controller = ctrl;
    // Kotlin onPageShow asks ArkTS to re-read the accessibility extension list.
    // See BasicArkUIViewController.onPageShow.
    this.messenger.onReceive('compose.ui:Accessibility.requestSync', (_msg: string) => {
      syncAccessibilityEnabledToKotlin(this.messenger, 'kotlinPageShow');
      this.accessibilityStateManager?.notifyOwnerRefresh();
      return '';
    });
    this.messenger.onReceive('compose.ui:Accessibility.notifyPageChanged', (msg: string) => {
      const trimmed = (msg ?? '').trim();
      ComposeLogger.i(TAG, `Messenger received notifyPageChanged: msg=${msg}`);
      // AccessibilityStateManager.parsePageNotifyPayload reads the full payload.
      // Both "103" and "103;rf=1000000103" are valid.
      this.accessibilityStateManager?.dispatchPageUpdateEvent(trimmed.length > 0 ? trimmed : undefined);
      return '';
    });
    this.textToolbar = new TextToolbar(this.messenger, onTextToolbarUpdate, onTextToolbarReset);
    this.clipboardProxy = new ClipboardProxy(this.messenger);
    this.hapticFeedbackProxy = new HapticFeedbackProxy(this.messenger);
    this.backHandler = new BackHandler(this.messenger, () => onBackPressed?.() ?? false);
    this.densityManager = new DensityManager(this.messenger, uiCtx, () => {
      // Fusion (and any other backend) registers via registerDensitySyncCallback; Skia typically does not.
      this.notifyDensitySyncCallbacks();
    });
    this.windowStateManager = new WindowStageManager(abilityCtx.windowStage, this.messenger, lifecycle);
    this.accessibilityStateManager = new AccessibilityStateManager(this.messenger, lifecycle, abilityCtx.abilityInfo.bundleName);
    this.dragAndDropProxy = new DragAndDropProxy(this.messenger, uiCtx);
    this.appIconProxy = new AppIconProxy(this.messenger, abilityCtx);
    this.deviceInfoProxy = new DeviceInfoProxy(this.messenger);
    this.systemShareProxy = new SystemShareProxy(this.messenger);
    this.systemShareProxy.initContext(abilityCtx);
    // Thin camera shell: ensureBridge channel only; CameraProxy created on initialize().
    installCameraEnsureStub(this.messenger);
  }

  /**
   * Wire drag-and-drop builder callbacks into DragAndDropProxy.
   * Must be called after init().
   *
   * Callers should pass lambdas that invoke @Builder methods on their @Component struct (not module-level
   * @Builder): createDragAction CustomBuilder runs outside normal build(); Image and similar widgets need
   * component decoration context or runtime fails (e.g. observeComponentCreation2 undefined).
   */
  setupDragBuilders(
    mirrorBuilder: (width: number, height: number) => void,
    previewBuilder: (width: number, height: number, base64Data: string) => void
  ): void {
    this.dragAndDropProxy!.setDragMirrorBuilder(mirrorBuilder);
    this.dragAndDropProxy!.setDragPreviewBuilder(previewBuilder);
  }

  /**
   * Clear drag-and-drop builder callbacks.
   * Call from @Component.aboutToDisappear() to release builder references.
   */
  clearDragBuilders(): void {
    this.dragAndDropProxy?.setDragMirrorBuilder(null);
    this.dragAndDropProxy?.setDragPreviewBuilder(null);
  }

  /**
   * Configuration update: propagate density changes and notify the Kotlin layer.
   */
  onConfigurationUpdate(config: Configuration, ctrl: InternalArkUIViewController): void {
    ComposeLogger.i(TAG, `Compose: onConfigurationUpdate triggered`);
    this.densityManager?.updateConfig(config);
    ctrl.requestSyncRefresh();
    const density = vp2px(1);
    // Notify Kotlin; ArkTS backend density sync is driven by DensityManager / registered callbacks.
    this.messenger.send('compose.ui:Density.onConfigurationUpdate', density.toString());
    this.notifyDensitySyncCallbacks();
  }

  /**
   * Release resources on destruction.
   */
  onDestroy(): void {
    this.dispose();
  }

  /** Release system listeners, callback handlers, and proxy references owned by this host. */
  dispose(): void {
    this.clearDragBuilders();
    this.densityManager?.dispose();
    this.densityManager = null;
    this.densitySyncCallbacks = [];
    this.textToolbar = null;
    this.clipboardProxy = null;
    this.hapticFeedbackProxy = null;
    this.backHandler = null;
    this.windowStateManager = null;
    // Both init() failure and destroy flow through dispose: ensure aboutToDisappear runs before dropping reference to release hub listener.
    this.accessibilityStateManager?.aboutToDisappear();
    this.accessibilityStateManager = null;
    this.dragAndDropProxy = null;
    this.appIconProxy = null;
    this.deviceInfoProxy = null;
    this.systemShareProxy = null;
    this.messenger.dispose();
  }
}
