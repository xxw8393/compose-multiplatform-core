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

import * as arkuiUtils from 'libcompose_arkui_utils.so'

// ─── Backend-neutral exports ──────────────────────────────────────────────────
export { Compose } from './src/main/ets/compose/Compose'
export { ComposeLifecycleMode } from './src/main/ets/compose/ComposeComponentHost'
export { NestedScrollInterop, NestedScrollResult } from './src/main/ets/compose/NestedScrollInterop'
export { ScrollerNestedScrollInterop, ScrollerNestedScrollOptions } from './src/main/ets/compose/ScrollerNestedScrollInterop'
export { SwiperNestedScrollInterop, SwiperNestedScrollOptions } from './src/main/ets/compose/SwiperNestedScrollInterop'
export { MediaQueryProxy } from './src/main/ets/compose/mediaquery/MediaQueryProxy'

export { LtpoVoteStatus } from './src/main/ets/compose/RenderFrameManager'

export { ComposeNodeController, RenderFrameManager, ComposeChildRenderNode, NodeStatusModify } from './src/main/ets/compose/ComposeNode'

export { PreCompose, DisposePreCompose, getPreComposedEntry } from './src/main/ets/compose/PreCompose'

export { ArkUIViewController } from 'libcompose_arkui_utils.so'
export function notifyApplicationForeground(): boolean {
  return arkuiUtils.notifyApplicationForeground?.() ?? false
}

export function notifyApplicationBackground(): boolean {
  return arkuiUtils.notifyApplicationBackground?.() ?? false
}
// export { LifecycleLimitHandle } from 'libcompose_arkui_utils.so'

export { forwardHostKeyEvent } from './src/main/ets/compose/input/InputFallbackDispatcher'

// ─── Fusion-renderer–only exports ─────────────────────────────────────────────
// Consumers under skia self-rendering must not import these — they have no meaningful
// runtime behavior outside the fusion backend. They are bundled into the HAR
// unconditionally (hvigor does not support file-level conditional packaging), but the
// referenced symbols are functional only under fusion.
export { FusionRendererCompose } from './src/main/ets/fusionRenderer/Compose'

export { ComposeNestedScrollHelper } from './src/main/ets/fusionRenderer/ComposeNestedScrollHelper'

export { OuterListNestedScrollHelper } from './src/main/ets/fusionRenderer/OuterListNestedScrollHelper'

export { NestedScrollFrameResult } from './src/main/ets/fusionRenderer/ArkUIView'

// ─── Skia self-rendering–only exports ─────────────────────────────────────────
export { SkiaRenderCompose } from './src/main/ets/skiarender/Compose'
