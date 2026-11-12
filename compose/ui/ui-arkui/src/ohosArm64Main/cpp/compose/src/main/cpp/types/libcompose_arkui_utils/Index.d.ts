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

export declare interface ArkUIViewController {

  onPageShow(): void

  onPageHide(): void

  // /** Restricts the controller to CREATED (2) or STARTED (3) until disposed. */
  // acquireLifecycleLimit(maxState: 2 | 3): LifecycleLimitHandle

  onSurfaceShow(): void

  onSurfaceHide(): void

  onBackPress(): boolean

  setParentScrollBridge(scroller: any): void

  setNestedScrollInterop(interop: object | undefined): void

  /**
   * Sync hook called from outer ArkUI scrollable's `.onScrollFrameBegin`.
   * Inner Compose negotiates how much of this frame's offset it consumes.
   *
   * @param offsetVp  the offset the outer scrollable plans to apply this frame, in vp
   * @param sourceInt 1 = UserInput (drag), 2 = SideEffect (fling); other = UserInput
   * @returns consumed vp (sign-aligned with offsetVp); caller computes
   *          `offsetRemain = offsetVp - consumed`
   */
  consumeOuterScroll(offsetVp: number, sourceInt: number): number
}

// export declare interface LifecycleLimitHandle {
//   dispose(): void
// }

export declare interface InternalArkUIViewController extends ArkUIViewController {
  /** Returns the process-unique id assigned when the Kotlin controller is created. */
  getId(): string

  init(id: string, backRootView: any /*ArkUIRootView*/, foreRootView: any /*ArkUIRootView*/, touchableRootView: any /*ArkUIRootView*/): void

  initContext(context: any /*Context*/): void

  initUIContext(uiContext: any /*UIContext*/): void

  /* 注入 ArkUI 侧的 Messenger, 给 Compose 侧调用 */
  initMessenger(messenger: /*Messenger*/ any): void

  /* 注册 Locale 与字符串处理 provider（ArkTS 不使用 globalThis，由 ETS 传入对象） */
  registerLocaleAndStringProvider(provider: object): void

  /* 向 Kotlin 发送消息 */
  sendMessage(type: string, message: string): string | null

  /* 获取构建期选择的渲染后端，返回 skia 或 fusion-renderer */
  getRenderBackend(): string

  /* 获取构建期选择的渲染后端 id：0=skia，1=fusion-renderer */
  getRenderBackendId(): number

  /* 在 (x, y) 坐标处查找 Compose 无障碍节点 ID（PX） */
  findNodeIdAt(x: number, y: number): number

  aboutToAppear(): void

  aboutToDisappear(): void

  /** Classic pop: release this controller without waiting for the napi finalizer. */
  disposeOnDetach(): void

  onConfigurationUpdate(): void

  dispatchTouchEvent(touchEvent: any /*TouchEvent*/, ignoreInteropView: boolean): boolean;

  /**  [onMouse] payload (see `MouseEventBridge.ets` → Kotlin `dispatchComposeMouseEvent`). */
  dispatchComposeMouseEvent(mouseEvent: object): boolean;

  /**  [onAxisEvent] pinch payload (see `PinchEventBridge.ets` → Kotlin `dispatchComposePinchEvent`). */
  dispatchComposePinchEvent(pinchEvent: object): boolean;

  /**
   * Dispatches a normalized hardware key event to Compose.
   * nativeAction: 0=down, 1=up, others=unknown.
   * modifierKeyStates bitmask follows ArkUI_ModifierKeyName (ctrl=1, shift=2, alt=4).
   */
  dispatchComposeKeyEvent(keyCode: number, nativeAction: number, modifierKeyStates: number): boolean;

  onKeyboardShow(keyboardHeight: number): void

  onKeyboardHide(): void

  requestSyncRefresh(): number

  cancelSyncRefresh(refreshId: number): void

  onSurfaceCreated(width: number, height: number): void

  onSurfaceChanged(width: number, height: number): void

  onSurfaceDestroyed(): void

  setAccessibilityFrameNode(frameNode: Object): boolean

  onFrame(timeStamp: number): void

  onIdle(timeLeft: number): void

  draw(canvas: any): void

  getJsNode(): any

  JsNodeDraw(canvas: any, node: any): void

  /**
   * Initialize JsRenderNode context for FusionRenderer mode.
   * Called automatically by Compose component; app developers should not call this directly.
   * @param nodeConstructor ComposeChildRenderNode class constructor
   * @param statusModifyConstructor NodeStatusModify class constructor
   * @param ratio pixel ratio (vp2px(1.0))
   * @param fixed whether CAPI RenderNode is fixed
   */
  initRenderNodeContext(nodeConstructor: any, statusModifyConstructor: any, ratio: number, fixed: boolean): void

  initFusionRendererNode(enableCApi: boolean, rootContent: any, frameMgr: any, isPreCompose?: boolean): void

  setFusionRendererRootNode(rootFrameNode: any, uiContext: any): void

  initLtpoFrameRateController(frameMgr: any): void
}
