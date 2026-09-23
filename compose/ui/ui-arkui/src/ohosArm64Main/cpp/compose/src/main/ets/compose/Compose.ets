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

/**
 * Compose.ets - Render Mode Dispatcher
 *
 * This file is a thin dispatcher that delegates to the mode-specific implementations:
 * - FusionRenderer mode (backendId === 1): ../fusionRenderer/Compose.ets
 * - SkiaRender mode (backendId === 0): ../skiarender/Compose.ets
 *
 * Mode-specific logic should NEVER be added here. Instead, modify the corresponding
 * mode-specific file to avoid merge conflicts during parallel development.
 */

import { ArkUIViewController, InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { FusionRendererCompose } from '../fusionRenderer/Compose';
import { SkiaRenderCompose as SkiaRendererCompose } from '../skiarender/Compose';
import { RenderFrameManager } from './ComposeNode';
import { cacheRendererBackendId } from './RendererBackendState';
import { NodeContent } from '@kit.ArkUI';
import { NestedScrollInterop } from './NestedScrollInterop';
import {
  resolveComposeComponentId,
} from './OhosComposeControllerIdContracts';
import { ComposeLifecycleMode } from './ComposeComponentHost';

@Component
export struct Compose {
  // Runtime renderer backend id: 0 = skia (skia-renderer), 1 = fusion-renderer (unified render).
  @State private backendId: number = 1
  public componentId: string = ''
  @Require public controller: ArkUIViewController | undefined = undefined
  public composeUUID: string = ''
  // SkiaRenderer-specific: XComponent native library name
  public libraryName: string | undefined = undefined
  public onBackPressed: (() => boolean) | undefined
  /** Whether this Host may receive process-global direction requests; independent of rendering. */
  @Prop public rotationParticipant: boolean = true
  // Opt-in cross-axis nested-scroll gate: inner scroll axis 'horizontal'|'vertical'; undefined = gate off (no behavior change)
  public nestedScrollInnerAxis: string | undefined = undefined
  public nestedScroll: NestedScrollInterop | undefined = undefined
  public lifecycleMode: ComposeLifecycleMode = ComposeLifecycleMode.RouterPageAuto
  // FusionRenderer-specific: optional overrides (auto-created by framework if not provided)
  @Prop private bgColor: string | undefined = undefined

  aboutToAppear(): void {
    if (this.controller !== undefined) {
      const ctrl = this.controller as InternalArkUIViewController;
      this.componentId = resolveComposeComponentId(this.componentId, ctrl.getId());
      this.backendId = ctrl.getRenderBackendId()
      // Cache the process-global backend id so backend-neutral ETS gates (e.g. the C→A
      // nested-scroll gate) can become backend-aware without a controller. See RendererBackendState.
      cacheRendererBackendId(this.backendId)
    }
  }

  build() {
    if (this.backendId === 1) {
      FusionRendererCompose({
        componentId: this.componentId,
        controller: this.controller,
        composeUUID: this.composeUUID,
        onBackPressed: this.onBackPressed,
        nestedScroll: this.nestedScroll,
        lifecycleMode: this.lifecycleMode,
        bgColor: this.bgColor,
        rotationParticipant: this.rotationParticipant,
        nestedScrollInnerAxis: this.nestedScrollInnerAxis,
      })
    } else {
      SkiaRendererCompose({
        componentId: this.componentId,
        controller: this.controller,
        libraryName: this.libraryName,
        onBackPressed: this.onBackPressed,
        lifecycleMode: this.lifecycleMode,
        bgColor: this.bgColor,
        rotationParticipant: this.rotationParticipant,
      })
    }
  }
}
