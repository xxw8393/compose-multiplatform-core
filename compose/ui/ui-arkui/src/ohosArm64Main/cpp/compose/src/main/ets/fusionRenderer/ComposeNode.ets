/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

import { UIContext } from '@kit.ArkUI'
import { displaySync } from '@kit.ArkGraphics2D'
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so'
import { ArkUIView } from '../compose/ArkUIView'
import { RenderFrameManager } from '../compose/ComposeNode'
import { FusionInteropArkUIView, FusionNativeArkUIView } from './ArkUIView'

/**
 * Fusion-renderer extension of [RenderFrameManager] that returns the OHRender-aware
 * ArkUIView variants. Invoked from the Kotlin side via napi: see
 * androidx.compose.ui.window.JsImportFrameManager.buildArkUIView/buildNativeView.
 */
export class FusionRenderFrameManager extends RenderFrameManager {
  private fusionContext: UIContext

  constructor(context: UIContext, sync: displaySync.DisplaySync) {
    super(context, sync)
    this.fusionContext = context
  }

  /**
   * Fusion-only override: after binding the controller, post one frame to kick first-render.
   *
   * Why this lives in the fusion subclass (not the base class):
   * Standalone Compose engines embedded under fusion (e.g. S16 inner engine via
   * `Compose({controller})`) don't have anyone calling `enableFrameCallback` at startup,
   * so `displaySync` stays idle and `onFrame()` never fires — first frame is blank until
   * an unrelated input event happens to drive the pump. Posting one immediate frame here
   * forces the first render.
   *
   * Skia self-rendering does NOT use this code path (`skiarender/Compose.ets` runs its
   * own surface/frame pump independent of `RenderFrameManager`), so the kick would be
   * dead code there. Per docs/nested-scroll-design.md the design isolates fusion-specific behavior
   * under this directory; the base class keeps the renderer-neutral surface.
   */
  override setCallbackController(uiView: InternalArkUIViewController) {
    super.setCallbackController(uiView)
    this.postFrameCallback()
  }

  buildView(name: string, parameter: Object): ArkUIView | null {
    return new FusionInteropArkUIView(this.fusionContext, name, parameter)
  }

  buildNativeView(): FusionNativeArkUIView | null {
    return new FusionNativeArkUIView(this.fusionContext)
  }
}
