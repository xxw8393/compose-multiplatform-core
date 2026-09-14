/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

/**
 * RendererBackendState.ets — process-global renderer backend id cache.
 *
 * The runtime renderer backend (0 = skia, 1 = fusion-renderer) is per-process. It is discovered
 * from a controller via `getRenderBackendId()` on the first Compose engine attach (see
 * [Compose.ets] `aboutToAppear`) and cached here, so backend-neutral ETS gates can become
 * backend-aware without threading a controller through every call site.
 *
 * The C→A nested-scroll gate ([fusionRenderer/ArkUIView.ets] `isFusionNestedScrollEnabledByApi`)
 * consults this: under skia (backendId === 0) the fusion driver is a NoOp, so the inner ArkTS
 * scrollable must keep its native scroll interaction instead of being disabled and frozen.
 */

// 0 = skia, 1 = fusion-renderer, -1 = not yet known (before the first Compose engine attaches).
let gRendererBackendId: number = -1

/** Build-time renderer backend id for fusion-renderer, returned by `ArkUIViewController.getRenderBackendId()`. */
export const FUSION_BACKEND_ID: number = 1

export function cacheRendererBackendId(id: number): void {
  gRendererBackendId = id
}

export function getRendererBackendId(): number {
  return gRendererBackendId
}
