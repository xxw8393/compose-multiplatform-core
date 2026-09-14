/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

/**
 * camera bridge for CMP:
 * - [installCameraEnsureStub]: thin MethodChannel-like shell on the page messenger
 *   (one Map.set; no CameraProxy). Called from ComposeMessengerServices.init.
 * - ensureCameraProxy: heavy init inside the ensureBridge handler
 *   (also registers CameraPreview Interop builder).
 * - [releaseCameraProxy]: full teardown (display listener + proxy).
 */

import { common } from '@kit.AbilityKit'
import { Messenger } from '../messenger/Messenger'
import { CameraProxy } from './CameraProxy'
import {
  CameraPreviewSurfaceOwner,
  registerCameraInteropBuilder,
  setCameraProxy,
  setCameraProxyReleasedHook
} from './CameraInteropBuilder'

/** Kotlin CameraManager.ensureBridge() / initialize() sends this. */
export const CAMERA_ENSURE_BRIDGE = 'compose.camera:ensureBridge'

let boundMessenger: Messenger | null = null
let cameraProxy: CameraProxy | null = null
let interopBuilderRegistered: boolean = false
let ensureStubInstalledFor: Messenger | null = null

/**
 * Nominal adapter: ArkTS rejects passing CameraProxy where CameraPreviewSurfaceOwner is
 * expected (arkts-no-structural-typing). Keep Interop free of CameraProxy imports.
 */
class CameraProxySurfaceOwnerAdapter implements CameraPreviewSurfaceOwner {
  private proxy: CameraProxy

  constructor(proxy: CameraProxy) {
    this.proxy = proxy
  }

  clearPreviewSurfaceId(componentId: string): void {
    this.proxy.clearPreviewSurfaceId(componentId)
  }

  setPreviewSurfaceId(componentId: string, surfaceId: string): void {
    this.proxy.setPreviewSurfaceId(componentId, surfaceId)
  }
}

function resolveAbilityContext(): common.UIAbilityContext {
  return getContext() as common.UIAbilityContext
}

function ensureInteropBuilderRegistered(): void {
  if (!interopBuilderRegistered) {
    registerCameraInteropBuilder()
    interopBuilderRegistered = true
  }
}

/**
 * Thin shell: register ensureBridge only. Does not construct CameraProxy.
 * Interop builder is registered later in [ensureCameraProxy] (after initialize / ensureBridge).
 */
export function installCameraEnsureStub(messenger: Messenger): void {
  if (ensureStubInstalledFor !== messenger) {
    messenger.onReceive(CAMERA_ENSURE_BRIDGE, (_message: string): string => {
      ensureCameraProxy(messenger)
      return ''
    })
    ensureStubInstalledFor = messenger
  }
}

/**
 * Creates CameraProxy once for [messenger]. Idempotent.
 * Only reached from [installCameraEnsureStub]'s ensureBridge handler
 * (ComposeMessengerServices already installed the stub).
 */
function ensureCameraProxy(messenger: Messenger): CameraProxy {
  if (cameraProxy !== null && boundMessenger === messenger) {
    return cameraProxy
  }
  if (cameraProxy !== null && boundMessenger !== messenger) {
    releaseCameraProxy()
  }
  ensureInteropBuilderRegistered()
  const abilityCtx = resolveAbilityContext()
  const proxy = new CameraProxy(messenger)
  proxy.initUIContext(abilityCtx)
  setCameraProxy(new CameraProxySurfaceOwnerAdapter(proxy))
  boundMessenger = messenger
  cameraProxy = proxy
  return proxy
}

export function releaseCameraProxy(): void {
  const proxy = cameraProxy
  setCameraProxy(null)
  cameraProxy = null
  boundMessenger = null
  if (proxy !== null) {
    proxy.destroy()
  }
}

setCameraProxyReleasedHook(() => {
  cameraProxy = null
  boundMessenger = null
})
