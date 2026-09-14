/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import hilog from '@ohos.hilog';
import { registerComposeInteropBuilder } from '../ArkUIView'

interface CameraPreviewParams {
  componentId?: string
  cameraId?: string
  previewMirror?: boolean
}

/** Surface ownership API used by Interop; avoids importing CameraProxy (cycle with destroy notify). */
export interface CameraPreviewSurfaceOwner {
  clearPreviewSurfaceId(componentId: string): void
  setPreviewSurfaceId(componentId: string, surfaceId: string): void
}

let registeredCameraProxy: CameraPreviewSurfaceOwner | null = null
const previewControllers = new Map<string, XComponentController>()

/** Clears CameraBridge singleton after CameraProxy.handleRelease / destroy. */
let onProxyReleased: (() => void) | null = null

export function setCameraProxy(proxy: CameraPreviewSurfaceOwner | null): void {
  registeredCameraProxy = proxy
}

export function setCameraProxyReleasedHook(hook: (() => void) | null): void {
  onProxyReleased = hook
}

/** Invoked from CameraProxy after full teardown so Bridge does not keep a stale instance. */
export function notifyCameraProxyReleased(): void {
  registeredCameraProxy = null
  onProxyReleased?.()
}

export function registerCameraInteropBuilder(): void {
  registerComposeInteropBuilder('CameraPreview', cameraPreviewBuilder)
}

function parseComponentId(params: object): string {
  const payload = params as CameraPreviewParams
  if (typeof payload.componentId === 'string' && payload.componentId.length > 0) {
    return payload.componentId
  }
  return 'camera_preview_default'
}

function parsePreviewMirror(params: object): boolean {
  const payload = params as CameraPreviewParams
  return payload.previewMirror === true
}

function getOrCreateController(componentId: string): XComponentController {
  let controller = previewControllers.get(componentId)
  if (controller === undefined) {
    controller = new XComponentController()
    previewControllers.set(componentId, controller)
  }
  return controller
}

function releasePreviewSurface(componentId: string): void {
  previewControllers.delete(componentId)
  // Only clear when this component still owns the active surface (avoids wiping a newer page).
  registeredCameraProxy?.clearPreviewSurfaceId(componentId)
}

function notifySurfaceReady(componentId: string, controller: XComponentController): void {
  try {
    const surfaceId = controller.getXComponentSurfaceId()
    if (!surfaceId) {
      hilog.error(0x0000, 'cameraPreviewBuilder', `surfaceId empty for componentId=${componentId}`)
      return
    }
    registeredCameraProxy?.setPreviewSurfaceId(componentId, surfaceId)
  } catch (e) {
    hilog.error(0x0000, 'cameraPreviewBuilder', `camera surface has not yet been initialized: ${e}`)
  }
}

@Builder
function cameraPreviewBuilder(params: object) {
  CameraPreviewSurface({ params: params })
}

@Component
struct CameraPreviewSurface {
  @Require params: object = new Object()
  @State private componentId: string = 'camera_preview_default'
  @State private previewMirror: boolean = false
  private controller: XComponentController = new XComponentController()

  aboutToAppear(): void {
    this.componentId = parseComponentId(this.params)
    this.controller = getOrCreateController(this.componentId)
    this.previewMirror = parsePreviewMirror(this.params)
  }

  aboutToDisappear(): void {
    releasePreviewSurface(this.componentId)
  }

  build() {
    XComponent({
      id: this.componentId,
      type: XComponentType.SURFACE,
      controller: this.controller,
    })
      .width('100%')
      .height('100%')
      .backgroundColor(Color.Black)
      .scale({ x: this.previewMirror ? -1 : 1, y: 1 })
      .onLoad(() => {
        notifySurfaceReady(this.componentId, this.controller)
      })
      .onDestroy(() => {
        releasePreviewSurface(this.componentId)
      })
  }
}
