/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { display } from '@kit.ArkUI';
import { Messenger } from '../messenger/Messenger';
import ComposeLogger from '../logger/ComposeLogger';
import { BusinessError } from '@kit.BasicServicesKit';
import { common, PermissionRequestResult, Permissions } from '@kit.AbilityKit';
import camera from '@ohos.multimedia.camera';
import abilityAccessCtrl from '@ohos.abilityAccessCtrl';
import fs from '@ohos.file.fs';
import image from '@ohos.multimedia.image';
import media from '@ohos.multimedia.media';
import photoAccessHelper from '@ohos.file.photoAccessHelper';
import { notifyCameraProxyReleased } from './CameraInteropBuilder'

const TAG = 'CameraProxy';
const CAMERA_PERMISSIONS: Permissions[] = ['ohos.permission.CAMERA']
const CAPTURE_PERMISSIONS: Permissions[] = [
  'ohos.permission.CAMERA',
  'ohos.permission.WRITE_IMAGEVIDEO',
  'ohos.permission.READ_IMAGEVIDEO'
]

interface CameraInitPayload {
  cameraId?: string
}

interface CameraLayoutPayload {
  visible?: boolean
  x?: number | string
  y?: number | string
  width?: number | string
  height?: number | string
}

interface AsyncErrorPayload {
  code?: number
  message?: string
}

interface CameraPhotoPayload {
  main?: image.Image
  release?: () => Promise<void>
}

interface CameraDescriptor {
  id: string
  label: string
  facing: string
  orientation: number
  positionTag?: string
  cameraType?: string
  connectionType?: string
  hostDeviceName?: string
}

interface PhotoAvailableCallback {
  err: AsyncErrorPayload | null
  payload: Object | null
}

interface ImageStreamPlanePayload {
  bytes: string
  rowStride: number
  pixelStride: number
  width: number
  height: number
}

interface ImageStreamFramePayload {
  width: number
  height: number
  format: number
  rotation?: number
  yBytes?: string
  yRowStride?: number
  yPixelStride?: number
  yWidth?: number
  yHeight?: number
  uBytes?: string
  uRowStride?: number
  uPixelStride?: number
  uWidth?: number
  uHeight?: number
  vBytes?: string
  vRowStride?: number
  vPixelStride?: number
  vWidth?: number
  vHeight?: number
  jpegBytes?: string
  jpegRowStride?: number
  jpegPixelStride?: number
  jpegWidth?: number
  jpegHeight?: number
}

interface BusinessErrorLike {
  code?: number
  message?: string
}

interface ControlPayload {
  requestId?: number
  mode?: string
  x?: number
  y?: number
  reset?: boolean
  offset?: number
  zoom?: number
}

interface ControlErrorPayload {
  code: number
  message: string
}

interface ControlResultPayload {
  requestId: number
  success: boolean
  error?: ControlErrorPayload
  value?: number
}

interface PointPayload {
  x: number | null
  y: number | null
  reset: boolean
}

interface ExposureOffsetRangeResultPayload {
  requestId: number
  min: number
  max: number
  step: number
  current: number
}

interface ZoomRangeResultPayload {
  requestId: number
  min: number
  max: number
  current: number
}

interface OrientationPayload {
  captureRotation?: number
  mirror?: boolean
}

interface LockCaptureOrientationPayload {
  orientation?: string | null
}

interface CameraCapabilitiesSnapshot {
  hasFlash: boolean
  flashModes: string[]
  focusModes: string[]
  exposurePointSupported: boolean
  focusPointSupported: boolean
  minZoom: number
  maxZoom: number
  minExposureOffset: number
  maxExposureOffset: number
  exposureOffsetStep: number
}

interface CameraReadyPayload {
  cameraId: string
  capabilities: CameraCapabilitiesSnapshot
}

interface FlashModeCandidate {
  mode: camera.FlashMode
  name: string
}

interface FocusModeCandidate {
  mode: camera.FocusMode
  name: string
}

export class CameraProxy {
  private messenger: Messenger
  private uiAbilityContext: common.UIAbilityContext | null = null

  private cameraManager: camera.CameraManager | null = null
  private cameraInput: camera.CameraInput | null = null
  private photoSession: camera.PhotoSession | null = null
  private videoSession: camera.VideoSession | null = null
  private previewOutput: camera.PreviewOutput | null = null
  private streamOutput: camera.PreviewOutput | null = null
  private photoOutput: camera.PhotoOutput | null = null
  private videoOutput: camera.VideoOutput | null = null
  private imageReceiver: image.ImageReceiver | null = null
  private imageReceiverSurfaceId: string | null = null
  private imageStreamEnabled: boolean = false
  private imageStreamListenerRegistered: boolean = false
  private imageStreamDelivering: boolean = false
  private imageStreamSizeKey: string | null = null
  private imageStreamStartPending: boolean = false
  private avRecorder: media.AVRecorder | null = null
  private videoRecordingFile: fs.File | null = null
  private videoRecordingPath: string | null = null
  private videoSessionActive: boolean = false
  private videoRecordingActive: boolean = false
  private videoRecordingPaused: boolean = false
  /**
   * Guards PhotoSession ↔ VideoSession teardown/rebuild so lifecycle stop/startPreview
   * and syncPreviewState cannot interrupt commitConfig (avoids SESSION_NOT_CONFIG).
   */
  private videoTransitionActive: boolean = false
  /** Latest previewRequested intent deferred while videoTransitionActive. */
  private deferredPreviewRequested: boolean | null = null
  private captureInFlight: boolean = false
  private captureTimeoutId: number = -1
  private startingPreview: boolean = false

  private previewTransition: Promise<void> = Promise.resolve()
  private previewSyncRequested: boolean = false
  private previewSurfaceId: string | null = null
  private previewSurfaceOwnerId: string | null = null
  private previewing: boolean = false
  private previewRequested: boolean = false
  private currentCameraId: string | null = null
  private activePreviewKey: string | null = null

  private captureRotationDeg: number = 0
  private previewMirror: boolean = false
  private captureOrientationLocked: boolean = false

  private currentFlashMode: camera.FlashMode = camera.FlashMode.FLASH_MODE_CLOSE
  private currentExposureMode: camera.ExposureMode = camera.ExposureMode.EXPOSURE_MODE_AUTO
  private currentFocusMode: camera.FocusMode = camera.FocusMode.FOCUS_MODE_AUTO
  private currentExposureBias: number = 0
  private nowZoom: number = 1.0
  private lastFocusPoint: camera.Point | null = null
  private lastMeteringPoint: camera.Point | null = null
  private lastCameraFocusState: camera.FocusState | null = null
  private focusStateListener: ((err: BusinessError, focusState: camera.FocusState) => void) | null = null
  private displayChangeCallback: (() => void) | null = null

  constructor(messenger: Messenger) {
    this.messenger = messenger
    this.registerHandlers()
    this.registerDisplayChangeListener()
  }

  public initUIContext(uiContext: common.UIAbilityContext): void {
    this.uiAbilityContext = uiContext
  }

  public setPreviewSurfaceId(componentId: string, surfaceId: string): void {
    if (!surfaceId) {
      return
    }
    this.previewSurfaceOwnerId = componentId
    this.previewSurfaceId = surfaceId
    // Surface id is set from CameraInteropBuilder onLoad (Interop XComponent).
    // Keep preview desired while recording so syncPreviewState can rebind the new surface.
    if (this.videoSessionActive) {
      this.previewRequested = true
    }
    this.requestPreviewSync()
  }

  /**
   * Clears the preview surface only when [componentId] still owns it.
   * Prevents a disappearing page from wiping the surface of a newly opened preview.
   */
  public clearPreviewSurfaceId(componentId: string): void {
    if (this.previewSurfaceOwnerId !== componentId) {
      ComposeLogger.i(
        TAG,
        `clearPreviewSurfaceId ignored: owner=${this.previewSurfaceOwnerId}, requested=${componentId}`
      )
      return
    }
    if (!this.previewSurfaceId) {
      this.previewSurfaceOwnerId = null
      return
    }
    this.previewSurfaceOwnerId = null
    this.previewSurfaceId = null
    this.requestPreviewSync()
  }

  private registerHandlers(): void {
    this.messenger.onReceive('compose.camera:init', (message) => this.handleInit(message))
    this.messenger.onReceive('compose.camera:updateLayout', (message) => this.handleUpdateLayout(message))
    this.messenger.onReceive('compose.camera:startPreview', () => this.handleStartPreview())
    this.messenger.onReceive('compose.camera:stopPreview', () => this.handleStopPreview())
    this.messenger.onReceive('compose.camera:takePicture', () => this.handleTakePicture())
    this.messenger.onReceive('compose.camera:startVideoRecording', () => this.handleStartVideoRecording())
    this.messenger.onReceive('compose.camera:pauseVideoRecording', () => this.handlePauseVideoRecording())
    this.messenger.onReceive('compose.camera:resumeVideoRecording', () => this.handleResumeVideoRecording())
    this.messenger.onReceive('compose.camera:stopVideoRecording', () => this.handleStopVideoRecording())
    this.messenger.onReceive('compose.camera:startImageStream', () => this.handleStartImageStream())
    this.messenger.onReceive('compose.camera:stopImageStream', () => this.handleStopImageStream())
    this.messenger.onReceive('compose.camera:release', () => this.handleRelease())
    this.messenger.onReceive('compose.camera:requestPermission', () => this.handleRequestPermission())
    this.messenger.onReceive('compose.camera:requestCapturePermission', () => this.handleRequestCapturePermission())
    this.messenger.onReceive('compose.camera:getAvailableCameras', () => this.handleGetAvailableCameras())
    this.messenger.onReceive('compose.camera:setFlashMode', (message) => this.handleSetFlashMode(message))
    this.messenger.onReceive('compose.camera:setExposureMode', (message) => this.handleSetExposureMode(message))
    this.messenger.onReceive('compose.camera:setExposurePoint', (message) => this.handleSetExposurePoint(message))
    this.messenger.onReceive('compose.camera:setExposureOffset', (message) => this.handleSetExposureOffset(message))
    this.messenger.onReceive(
      'compose.camera:getExposureOffsetRange',
      (message) => this.handleGetExposureOffsetRange(message)
    )
    this.messenger.onReceive('compose.camera:setFocusMode', (message) => {
      void this.handleSetFocusModeAsync(message)
      return ''
    })
    this.messenger.onReceive('compose.camera:setFocusPoint', (message) => this.handleSetFocusPoint(message))
    this.messenger.onReceive('compose.camera:setZoomLevel', (message) => this.handleSetZoomLevel(message))
    this.messenger.onReceive('compose.camera:getZoomRange', (message) => this.handleGetZoomRange(message))
    this.messenger.onReceive('compose.camera:updateOrientation', (message) => this.handleUpdateOrientation(message))
    this.messenger.onReceive(
      'compose.camera:lockCaptureOrientation',
      (message) => this.handleLockCaptureOrientation(message)
    )
    ComposeLogger.i(TAG, 'registerHandlers completed with takePicture handler')
  }

  private handleInit(message: string): string {
    const payload = this.safeParseJson(message) as CameraInitPayload | null
    const cameraId = payload?.cameraId
    if (typeof cameraId === 'string' && cameraId.length > 0) {
      this.currentCameraId = cameraId
    }
    return ''
  }

  /**
   * Legacy compose.camera:updateLayout (Compose.ets manual XComponent positioning).
   * Interop preview uses previewRequested + previewSurfaceId instead.
   */
  private handleUpdateLayout(message: string): string {
    const payload = (this.safeParseJson(message) as CameraLayoutPayload | null) ?? {}
    const visible = !!payload.visible
    if (this.videoTransitionActive) {
      this.deferredPreviewRequested = visible
      ComposeLogger.i(TAG, `handleUpdateLayout deferred during video transition visible=${visible}`)
      return ''
    }
    if (!visible) {
      this.previewRequested = false
    }
    this.requestPreviewSync()
    return ''
  }

  private handleStartPreview(): string {
    if (this.videoTransitionActive) {
      this.deferredPreviewRequested = true
      ComposeLogger.i(TAG, 'handleStartPreview deferred during video transition')
      return ''
    }
    this.previewRequested = true
    if (this.videoSessionActive && this.previewing) {
      // Surface may have changed (LazyColumn recreate); let syncPreviewState rebind if needed.
      if ((this.activePreviewKey?.split('|')[1] ?? null) !== this.previewSurfaceId) {
        this.requestPreviewSync()
        return ''
      }
      // Preview already runs on VideoSession; re-emit ready so Compose clears sticky isInitialized=false
      // after lifecycle onPause (Kotlin stopPreview) without tearing down the session.
      this.emitActiveSessionReady()
      return ''
    }
    this.requestPreviewSync()
    return ''
  }

  private handleStopPreview(): string {
    if (this.videoTransitionActive) {
      // Do not tear down mid Photo→Video rebuild (permission dialog / onPause race).
      this.deferredPreviewRequested = false
      ComposeLogger.i(TAG, 'handleStopPreview deferred during video transition')
      return ''
    }
    if (this.videoSessionActive) {
      // Keep VideoSession running; only mark that preview is no longer desired.
      // forceStop happens from stopPreviewInternal when sync eventually runs after recording ends.
      this.previewRequested = false
      ComposeLogger.i(TAG, 'handleStopPreview while video session active: previewRequested=false')
      return ''
    }
    this.previewRequested = false
    this.resetImageStreamState(true)
    this.requestPreviewSync()
    return ''
  }

  private handleUpdateOrientation(message: string): string {
    const payload = this.safeParseJson(message) as OrientationPayload | null
    if (!payload) {
      return ''
    }
    this.previewMirror = !!payload.mirror
    if (payload.captureRotation !== undefined) {
      this.captureRotationDeg = Number(payload.captureRotation)
    }
    return ''
  }

  private handleLockCaptureOrientation(message: string): string {
    const payload = (this.safeParseJson(message) as LockCaptureOrientationPayload | null) ?? {}
    const orientationName = payload.orientation
    this.captureOrientationLocked = typeof orientationName === 'string' && orientationName.length > 0
    if (this.captureOrientationLocked && orientationName) {
      this.captureRotationDeg = this.deviceOrientationNameToDegrees(orientationName)
    }
    if (this.previewing && this.previewOutput) {
      void this.applyPreviewOrientation()
    }
    return ''
  }

  private deviceOrientationNameToDegrees(name: string): number {
    switch (name.toLowerCase()) {
      case 'landscape_left':
        return 90
      case 'portrait_down':
        return 180
      case 'landscape_right':
        return 270
      default:
        return 0
    }
  }

  private handleRelease(): string {
    this.videoTransitionActive = false
    this.deferredPreviewRequested = null
    this.previewRequested = false
    this.resetImageStreamState(true)
    this.resetControlState()
    this.requestPreviewSync()
    this.previewSurfaceOwnerId = null
    this.previewSurfaceId = null
    this.cameraManager = null
    // Full teardown (display listener) + clear CameraBridge singleton via destroy → notify.
    this.destroy()
    return ''
  }

  private handleTakePicture(): string {
    ComposeLogger.i(TAG, 'handleTakePicture received')
    this.takePictureInternal()
    return 'ok'
  }

  private handleStartVideoRecording(): string {
    ComposeLogger.i(TAG, 'handleStartVideoRecording received')
    void this.startVideoRecordingInternal()
    return 'ok'
  }

  private handlePauseVideoRecording(): string {
    ComposeLogger.i(TAG, 'handlePauseVideoRecording received')
    void this.pauseVideoRecordingInternal()
    return 'ok'
  }

  private handleResumeVideoRecording(): string {
    ComposeLogger.i(TAG, 'handleResumeVideoRecording received')
    void this.resumeVideoRecordingInternal()
    return 'ok'
  }

  private handleStopVideoRecording(): string {
    ComposeLogger.i(TAG, 'handleStopVideoRecording received')
    void this.stopVideoRecordingInternal()
    return 'ok'
  }

  private handleStartImageStream(): string {
    ComposeLogger.i(TAG, 'handleStartImageStream received')
    void this.startImageStreamInternal()
    return 'ok'
  }

  private handleStopImageStream(): string {
    ComposeLogger.i(TAG, 'handleStopImageStream received')
    void this.stopImageStreamInternal()
    return 'ok'
  }

  private handleRequestPermission(): string {
    this.requestPermission(CAMERA_PERMISSIONS).then((granted) => {
      this.sendToKotlin('compose.camera:permissionResult', JSON.stringify({ granted }))
    })
    return ''
  }

  private handleRequestCapturePermission(): string {
    this.requestPermission(CAPTURE_PERMISSIONS).then((granted) => {
      this.sendToKotlin('compose.camera:permissionResult', JSON.stringify({ granted }))
    })
    return ''
  }

  private handleGetAvailableCameras(): string {
    try {
      ComposeLogger.i(TAG, 'handleGetAvailableCameras start')
      const cameras = this.getAvailableCamerasInternal()
      ComposeLogger.i(
        TAG,
        `handleGetAvailableCameras result count=${cameras.length}, payload=${JSON.stringify(cameras)}`
      )
      this.sendToKotlin('compose.camera:availableCamerasResult', JSON.stringify({ cameras }))
    } catch (e) {
      ComposeLogger.e(TAG, `handleGetAvailableCameras failed: ${e}`)
      // Always emit RESULT so Kotlin suspend waiters resume even when the camera service is not ready.
      this.sendToKotlin('compose.camera:availableCamerasResult', JSON.stringify({ cameras: [] }))
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: `Get available cameras failed: ${e}`, code: -9 })
      )
    }
    return ''
  }

  private requestPreviewSync(): void {
    if (this.previewSyncRequested) {
      return
    }
    this.previewSyncRequested = true
    this.previewTransition = this.previewTransition
      .catch((e: Object) => {
        ComposeLogger.e(TAG, 'preview transition chain failed: ' + e)
      })
      .then(async () => {
        do {
          this.previewSyncRequested = false
          await this.syncPreviewState()
        } while (this.previewSyncRequested)
      })
      .catch((e: Object) => {
        ComposeLogger.e(TAG, 'preview transition failed: ' + e)
      })
  }

  private shouldPreviewBeActive(): boolean {
    return this.previewRequested && !!this.previewSurfaceId
  }

  private currentDesiredPreviewKey(): string | null {
    if (!this.shouldPreviewBeActive()) {
      return null
    }
    return `${this.currentCameraId ?? '__default__'}|${this.previewSurfaceId ?? ''}` +
      `|stream=${this.imageStreamEnabled ? 1 : 0}`
  }

  private async syncPreviewState(): Promise<void> {
    if (this.videoTransitionActive) {
      return
    }
    if (this.videoSessionActive) {
      // Do not rebuild VideoSession / AVRecorder; only rebind PreviewOutput if Interop surface changed.
      await this.rebindVideoPreviewOutputIfNeeded()
      return
    }
    const desiredKey = this.currentDesiredPreviewKey()
    if (desiredKey === null) {
      await this.stopPreviewInternal()
      return
    }
    if (this.previewing && this.activePreviewKey === desiredKey) {
      return
    }
    await this.stopPreviewInternal()
    if (!this.shouldPreviewBeActive() || this.videoTransitionActive) {
      return
    }
    await this.startPreviewInternal()
  }

  private applyDeferredPreviewRequestAndSync(): void {
    if (this.deferredPreviewRequested !== null) {
      this.previewRequested = this.deferredPreviewRequested
      this.deferredPreviewRequested = null
      ComposeLogger.i(TAG, `applied deferred previewRequested=${this.previewRequested}`)
    }
    if (!this.videoSessionActive && !this.videoTransitionActive) {
      this.requestPreviewSync()
    }
  }

  /** Rebind VideoSession PreviewOutput to the current Interop surface; keeps AVRecorder running. */
  private async rebindVideoPreviewOutputIfNeeded(): Promise<void> {
    if (!this.previewRequested || !this.previewSurfaceId || !this.videoSession) {
      return
    }
    const surfaceId = this.previewSurfaceId
    if ((this.activePreviewKey?.split('|')[1] ?? null) === surfaceId) {
      this.emitActiveSessionReady()
      return
    }

    const cameraManager = this.getCameraManager()
    const cameraDevice = this.resolveCameraDevice(cameraManager)
    const previewProfile = cameraDevice
      ? this.getVideoOutputCapability(cameraManager, cameraDevice)?.previewProfiles?.[0]
      : null
    if (!previewProfile) {
      ComposeLogger.e(TAG, 'rebindVideoPreviewOutputIfNeeded: no preview profile')
      return
    }

    const session = this.videoSession
    const oldPreview = this.previewOutput
    const newPreview = cameraManager.createPreviewOutput(previewProfile, surfaceId)
    try {
      await session.stop()
      session.beginConfig()
      if (oldPreview) {
        session.removeOutput(oldPreview)
      }
      session.addOutput(newPreview)
      await session.commitConfig()
      await session.start()
      try {
        await newPreview.start?.()
      } catch (e) {
        ComposeLogger.w(TAG, 'rebindVideoPreviewOutputIfNeeded preview.start failed: ' + e)
      }
      if (this.videoRecordingActive && !this.videoRecordingPaused) {
        try {
          await this.videoOutput?.start?.()
        } catch (e) {
          ComposeLogger.w(TAG, 'rebindVideoPreviewOutputIfNeeded videoOutput.start failed: ' + e)
        }
      }
      try {
        await oldPreview?.release?.()
      } catch (e) {
        ComposeLogger.w(TAG, 'rebindVideoPreviewOutputIfNeeded oldPreview.release failed: ' + e)
      }
      this.previewOutput = newPreview
      this.previewing = true
      this.activePreviewKey = `${this.currentCameraId ?? '__default__'}|${surfaceId}`
      await this.applyPreviewOrientation()
      this.emitActiveSessionReady()
    } catch (e) {
      ComposeLogger.e(TAG, 'rebindVideoPreviewOutputIfNeeded failed: ' + this.formatError(e))
      try {
        await newPreview.release?.()
      } catch (_e) {
      }
    }
  }

  private emitActiveSessionReady(): void {
    const session = this.getActiveSession()
    const cameraId = this.currentCameraId ?? ''
    const capabilities = this.buildCapabilitiesSnapshot(session)
    const readyPayload: CameraReadyPayload = {
      cameraId: cameraId,
      capabilities: capabilities,
    }
    this.sendToKotlin('compose.camera:ready', readyPayload)
  }

  private async startPreviewInternal(): Promise<void> {
    if (this.startingPreview) {
      ComposeLogger.i(TAG, 'startPreviewInternal ignored: start already in progress')
      return
    }
    if (!this.shouldPreviewBeActive()) {
      ComposeLogger.i(
        TAG,
        `startPreviewInternal ignored: requested=${this.previewRequested}, hasSurfaceId=${!!this.previewSurfaceId}`
      )
      return
    }
    const requestedSurfaceId = this.previewSurfaceId
    const requestedCameraId = this.currentCameraId
    if (!requestedSurfaceId) {
      ComposeLogger.i(TAG, 'startPreviewInternal ignored: missing previewSurfaceId')
      return
    }

    ComposeLogger.i(TAG, `startPreviewInternal begin, surfaceId=${requestedSurfaceId}`)
    this.startingPreview = true
    try {
      const granted = await this.requestPermission(CAMERA_PERMISSIONS)
      if (!granted) {
        this.sendToKotlin('compose.camera:error', JSON.stringify({ message: 'Camera permission denied', code: 401 }))
        return
      }
      if (!this.shouldPreviewBeActive() || this.previewSurfaceId !== requestedSurfaceId) {
        ComposeLogger.i(TAG, 'startPreviewInternal aborted after permission: preview target changed')
        return
      }

      const cameraManager = this.getCameraManager()
      const cameraDevice = this.resolveCameraDevice(cameraManager)
      const cameraId = cameraDevice?.cameraId
      if (!cameraDevice || typeof cameraId !== 'string' || cameraId.length === 0) {
        this.sendToKotlin('compose.camera:error', JSON.stringify({ message: 'No available camera', code: 404 }))
        return
      }

      const capability = this.getOutputCapability(cameraManager, cameraDevice)
      const previewProfile = capability?.previewProfiles?.[0]
      const photoProfile = capability?.photoProfiles?.[0]
      ComposeLogger.i(TAG, `capability previewProfiles=${capability?.previewProfiles?.length ?? 0}`)
      if (!previewProfile) {
        this.sendToKotlin('compose.camera:error', JSON.stringify({ message: 'No preview profile', code: 405 }))
        return
      }

      this.previewOutput = cameraManager.createPreviewOutput(previewProfile, requestedSurfaceId)
      if (this.imageStreamEnabled) {
        // Dual-channel preview requires the same profile for both preview outputs.
        this.streamOutput = await this.createImageStreamOutput(cameraManager, previewProfile)
      }
      if (photoProfile) {
        this.photoOutput = this.createPhotoOutput(cameraManager, photoProfile)
        this.registerPhotoOutputCallbacks(this.photoOutput)
      } else {
        ComposeLogger.w(TAG, 'No photo profile available, capture is disabled')
      }
      this.cameraInput = cameraManager.createCameraInput(cameraDevice)
      await this.cameraInput.open()
      if (
        !this.shouldPreviewBeActive() ||
        this.previewSurfaceId !== requestedSurfaceId ||
        this.currentCameraId !== requestedCameraId
      ) {
        ComposeLogger.i(TAG, 'startPreviewInternal aborted after open: preview target changed')
        return
      }

      this.photoSession = cameraManager.createSession(camera.SceneMode.NORMAL_PHOTO) as camera.PhotoSession
      this.photoSession.beginConfig()
      this.photoSession.addInput(this.cameraInput)
      this.photoSession.addOutput(this.previewOutput)
      if (this.streamOutput) {
        this.photoSession.addOutput(this.streamOutput)
      }
      if (this.photoOutput) {
        this.photoSession.addOutput(this.photoOutput)
      }
      await this.photoSession.commitConfig()
      await this.photoSession.start()
      this.registerFocusStateListener(this.photoSession)
      await this.applySessionControlSettings(this.photoSession)
      await this.applyPreviewOrientation()
      try {
        await this.previewOutput.start?.()
      } catch (e) {
        ComposeLogger.w(TAG, 'previewOutput.start failed: ' + e)
      }
      try {
        await this.streamOutput?.start?.()
      } catch (e) {
        ComposeLogger.w(TAG, 'streamOutput.start failed: ' + e)
      }

      this.currentCameraId = cameraId
      this.previewing = true
      this.activePreviewKey = this.currentDesiredPreviewKey()
      if (this.imageStreamEnabled && this.imageStreamStartPending && this.streamOutput) {
        this.imageStreamStartPending = false
        this.sendToKotlin('compose.camera:imageStreamStarted', JSON.stringify({ enabled: true }))
      }
      ComposeLogger.i(
        TAG,
        `startPreviewInternal success cameraId=${cameraId}, locked currentCameraId=${this.currentCameraId}`
      )
      const capabilities = this.buildCapabilitiesSnapshot(this.photoSession)
      const readyPayload: CameraReadyPayload = {
        cameraId: cameraId,
        capabilities: capabilities,
      }
      this.sendToKotlin('compose.camera:ready', readyPayload)
    } catch (e) {
      const shouldRestorePreview = this.imageStreamEnabled || this.imageStreamStartPending
      if (this.imageStreamStartPending) {
        this.imageStreamStartPending = false
        this.imageStreamEnabled = false
      }
      ComposeLogger.e(TAG, 'startPreview failed: ' + this.formatError(e))
      this.sendToKotlin('compose.camera:error', JSON.stringify({ message: this.formatError(e), code: -1 }))
      if (shouldRestorePreview) {
        ComposeLogger.w(TAG, 'startPreview failed while image stream was requested, restoring normal preview')
        this.imageStreamEnabled = false
        this.imageStreamStartPending = false
        this.requestPreviewSync()
      }
    } finally {
      this.startingPreview = false
    }
  }

  private async stopPreviewInternal(): Promise<void> {
    if (this.videoSessionActive) {
      await this.forceStopVideoSession('Preview stopped while video recording was active.', true)
    }
    if (!this.previewing && !this.startingPreview &&
      !this.photoSession && !this.previewOutput && !this.streamOutput && !this.photoOutput && !this.cameraInput) {
      return
    }
    try {
      await this.streamOutput?.stop?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview streamOutput stop failed: ' + e)
    }
    try {
      await this.previewOutput?.stop?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview previewOutput stop failed: ' + e)
    }
    try {
      await this.photoSession?.stop?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview photoSession stop failed: ' + e)
    }
    this.unregisterFocusStateListener(this.photoSession)
    try {
      await this.photoSession?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview photoSession release failed: ' + e)
    }
    try {
      await this.photoOutput?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview photoOutput release failed: ' + e)
    }
    try {
      await this.streamOutput?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview streamOutput release failed: ' + e)
    }
    try {
      await this.previewOutput?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview previewOutput release failed: ' + e)
    }
    try {
      await this.cameraInput?.close?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'stopPreview cameraInput close failed: ' + e)
    }

    this.photoSession = null
    this.photoOutput = null
    this.streamOutput = null
    this.previewOutput = null
    this.cameraInput = null
    this.previewing = false
    this.startingPreview = false
    this.activePreviewKey = null
    this.captureInFlight = false
    this.clearCaptureTimeout()
    await this.releaseImageReceiver()
    ComposeLogger.i(
      TAG,
      'stopPreviewInternal done: camera released, previewing=false, previewRequested=' + this.previewRequested
    )
  }

  private async takePictureInternal(): Promise<void> {
    ComposeLogger.i(
      TAG,
      `takePictureInternal begin previewing=${this.previewing}, ` +
        `hasSession=${this.photoSession !== null}, hasPhotoOutput=${this.photoOutput !== null}`
    )
    if (!this.previewing || !this.photoSession || !this.photoOutput) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Camera is not ready for capture', code: 406 })
      )
      return
    }
    const granted = await this.requestPermission(CAPTURE_PERMISSIONS)
    if (!granted) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Media library permission denied', code: 403 })
      )
      return
    }
    if (this.captureInFlight) {
      this.sendToKotlin('compose.camera:error', JSON.stringify({ message: 'Capture already in progress', code: 409 }))
      return
    }
    this.captureInFlight = true
    this.clearCaptureTimeout()
    this.captureTimeoutId = setTimeout(() => {
      if (!this.captureInFlight) {
        return
      }
      ComposeLogger.w(TAG, 'takePicture timeout, no photoAvailable callback received')
      this.captureInFlight = false
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Capture timeout: no photo callback received', code: 408 })
      )
    }, 15000) as number
    try {
      await this.applyCaptureOrientation()
      const captureSettings = this.buildPhotoCaptureSetting()
      const capturePromise = this.photoOutput.capture?.(captureSettings)
      await capturePromise
    } catch (e) {
      this.captureInFlight = false
      this.clearCaptureTimeout()
      ComposeLogger.e(TAG, 'takePicture failed: ' + e)
      this.sendToKotlin('compose.camera:error', JSON.stringify({ message: String(e), code: -2 }))
    }
  }

  private async startVideoRecordingInternal(): Promise<void> {
    ComposeLogger.i(
      TAG,
      `startVideoRecordingInternal begin videoActive=${this.videoRecordingActive}, ` +
        `previewing=${this.previewing}, transition=${this.videoTransitionActive}`
    )
    if (this.videoRecordingActive || this.videoSessionActive || this.videoTransitionActive) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Video recording already in progress', code: 4091 })
      )
      return
    }
    if (!this.shouldPreviewBeActive() || !this.previewSurfaceId) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Camera preview is not ready for video recording', code: 4061 })
      )
      return
    }

    // Lock before permission dialog so lifecycle stop/start cannot race commitConfig.
    this.videoTransitionActive = true
    this.deferredPreviewRequested = null
    let photoPreviewTornDown = false
    let restorePhotoPreview = false
    try {
      // Request media permissions first (no-op if already granted by Kotlin startVideoRecording prep).
      const granted = await this.requestPermission(CAPTURE_PERMISSIONS)
      if (!granted) {
        this.sendToKotlin(
          'compose.camera:error',
          JSON.stringify({ message: 'Media library permission denied', code: 4031 })
        )
        return
      }

      // Surface may still be valid even if lifecycle deferred a stop during the dialog.
      if (!this.previewSurfaceId) {
        this.sendToKotlin(
          'compose.camera:error',
          JSON.stringify({ message: 'Camera preview is not ready for video recording', code: 4061 })
        )
        return
      }
      // Discard deferred stop from the permission dialog / onPause; keep recording intent.
      if (this.deferredPreviewRequested === false) {
        ComposeLogger.i(TAG, 'ignoring deferred preview stop from permission/lifecycle during video start')
        this.deferredPreviewRequested = null
      }
      // Ensure preview remains desired for the VideoSession we are about to build.
      this.previewRequested = true

      const requestedSurfaceId = this.previewSurfaceId
      const requestedCameraId = this.currentCameraId

      const cameraManager = this.getCameraManager()
      const cameraDevice = this.resolveCameraDevice(cameraManager)
      const cameraId = cameraDevice?.cameraId
      if (!cameraDevice || typeof cameraId !== 'string' || cameraId.length <= 0) {
        this.sendToKotlin(
          'compose.camera:error',
          JSON.stringify({ message: 'No available camera for video recording', code: 4041 })
        )
        return
      }
      const capability = this.getVideoOutputCapability(cameraManager, cameraDevice)
      const previewProfile = capability?.previewProfiles?.[0]
      const videoProfile = capability?.videoProfiles?.[0]
      if (!previewProfile || !videoProfile) {
        this.sendToKotlin(
          'compose.camera:error',
          JSON.stringify({ message: 'Video profile is unavailable', code: 4051 })
        )
        return
      }

      await this.stopPreviewInternal()
      photoPreviewTornDown = true
      if (!this.previewSurfaceId || this.previewSurfaceId !== requestedSurfaceId) {
        this.sendToKotlin(
          'compose.camera:error',
          JSON.stringify({ message: 'Preview target changed before video recording started', code: 4101 })
        )
        restorePhotoPreview = true
        return
      }

      const recorderSurfaceId = await this.prepareVideoRecorder(videoProfile)
      this.previewOutput = cameraManager.createPreviewOutput(previewProfile, requestedSurfaceId)
      this.videoOutput = cameraManager.createVideoOutput(videoProfile, recorderSurfaceId)
      this.cameraInput = cameraManager.createCameraInput(cameraDevice)
      await this.cameraInput.open()

      this.videoSession = cameraManager.createSession(camera.SceneMode.NORMAL_VIDEO) as camera.VideoSession
      this.videoSession.beginConfig()
      this.videoSession.addInput(this.cameraInput)
      this.videoSession.addOutput(this.previewOutput)
      this.videoSession.addOutput(this.videoOutput)
      await this.videoSession.commitConfig()
      await this.videoSession.start()
      this.registerFocusStateListener(this.videoSession)
      await this.applySessionControlSettings(this.videoSession)
      await this.applyPreviewOrientation()
      try {
        await this.previewOutput.start?.()
      } catch (e) {
        ComposeLogger.w(TAG, 'video previewOutput.start failed: ' + e)
      }
      await this.videoOutput.start()
      // Align with photo: getVideoRotation(deviceDegree) → AVRecorder.updateRotation before start.
      try {
        this.avRecorder?.updateRotation?.(this.resolveVideoCaptureRotation())
      } catch (e) {
        ComposeLogger.w(TAG, 'AVRecorder.updateRotation failed: ' + e)
      }
      await this.avRecorder?.start()

      this.previewing = true
      this.currentCameraId = cameraId
      this.activePreviewKey = `${requestedCameraId ?? '__default__'}|${requestedSurfaceId}`
      this.videoSessionActive = true
      this.videoRecordingActive = true
      this.videoRecordingPaused = false
      this.emitActiveSessionReady()
      this.sendToKotlin(
        'compose.camera:videoRecordingStarted',
        JSON.stringify({ cameraId, path: this.videoRecordingPath ?? '' })
      )
    } catch (e) {
      ComposeLogger.e(TAG, 'startVideoRecordingInternal failed: ' + this.formatError(e))
      await this.releaseVideoSessionResources(false)
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: `Start video recording failed: ${this.formatError(e)}`, code: -21 })
      )
      restorePhotoPreview = photoPreviewTornDown
    } finally {
      this.videoTransitionActive = false
      if (restorePhotoPreview) {
        // Align with iOS: recording failure must not leave the camera without a preview session.
        this.previewRequested = true
        this.deferredPreviewRequested = null
        this.requestPreviewSync()
      } else if (this.videoSessionActive) {
        // Recording started — keep VideoSession; drop deferred stop from the permission dialog.
        this.previewRequested = true
        this.deferredPreviewRequested = null
      } else {
        // Aborted before VideoSession (permission denied / no profile / etc.).
        // Do not apply a deferred lifecycle stop from the permission dialog or the
        // still-running PhotoSession preview would be torn down incorrectly.
        if (this.deferredPreviewRequested === false) {
          ComposeLogger.i(TAG, 'discarding deferred preview stop after aborted video start')
          this.deferredPreviewRequested = null
        }
        this.applyDeferredPreviewRequestAndSync()
      }
    }
  }

  private async pauseVideoRecordingInternal(): Promise<void> {
    if (!this.videoRecordingActive || !this.avRecorder) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'No active video recording to pause', code: 4092 })
      )
      return
    }
    if (this.videoRecordingPaused) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Video recording is already paused', code: 4093 })
      )
      return
    }
    try {
      // OHOS AVRecorder state machine: pause() only from started, and VideoOutput must stop
      // so camera stops feeding the recorder surface while paused.
      const recorderState = this.avRecorder.state
      if (recorderState !== undefined && recorderState !== 'started') {
        this.sendToKotlin(
          'compose.camera:error',
          JSON.stringify({
            message: `Cannot pause video recording in state=${recorderState}`,
            code: 4093
          })
        )
        return
      }
      await this.avRecorder.pause()
      try {
        await this.videoOutput?.stop?.()
      } catch (e) {
        ComposeLogger.w(TAG, 'videoOutput.stop failed after recorder pause: ' + e)
      }
      this.videoRecordingPaused = true
      this.sendToKotlin('compose.camera:videoRecordingPaused', JSON.stringify({ path: this.videoRecordingPath ?? '' }))
    } catch (e) {
      ComposeLogger.e(TAG, 'pauseVideoRecordingInternal failed: ' + e)
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: `Pause video recording failed: ${e}`, code: -22 })
      )
    }
  }

  private async resumeVideoRecordingInternal(): Promise<void> {
    if (!this.videoRecordingActive || !this.avRecorder) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'No active video recording to resume', code: 4094 })
      )
      return
    }
    if (!this.videoRecordingPaused) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Video recording is not paused', code: 4095 })
      )
      return
    }
    try {
      // OHOS AVRecorder state machine: resume() only from paused; restart VideoOutput first.
      const recorderState = this.avRecorder.state
      if (recorderState !== undefined && recorderState !== 'paused') {
        this.sendToKotlin(
          'compose.camera:error',
          JSON.stringify({
            message: `Cannot resume video recording in state=${recorderState}`,
            code: 4095
          })
        )
        return
      }
      try {
        await this.videoOutput?.start?.()
      } catch (startError) {
        // ArkTS: throw only Error (arkts-limited-throw), not arbitrary catch values.
        const detail = this.formatError(startError)
        ComposeLogger.w(TAG, 'videoOutput.start failed before recorder resume: ' + detail)
        throw new Error(`videoOutput.start failed before recorder resume: ${detail}`)
      }
      await this.avRecorder.resume()
      this.videoRecordingPaused = false
      this.sendToKotlin('compose.camera:videoRecordingResumed', JSON.stringify({ path: this.videoRecordingPath ?? '' }))
    } catch (e) {
      ComposeLogger.e(TAG, 'resumeVideoRecordingInternal failed: ' + e)
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: `Resume video recording failed: ${e}`, code: -23 })
      )
    }
  }

  private async stopVideoRecordingInternal(): Promise<void> {
    if (!this.videoRecordingActive || !this.videoSessionActive) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'No active video recording to stop', code: 4096 })
      )
      return
    }
    const outputPath = this.videoRecordingPath
    this.videoTransitionActive = true
    this.deferredPreviewRequested = null
    try {
      // stop() is valid from started or paused; do not resume-then-stop (avoids a broken
      // resume without VideoOutput.start when still paused).
      await this.avRecorder?.stop?.()
      this.videoRecordingPaused = false
      try {
        await this.videoOutput?.stop?.()
      } catch (e) {
        ComposeLogger.w(TAG, 'videoOutput.stop failed after recorder stop: ' + e)
      }
      const mediaUri = outputPath ? await this.persistVideoToMediaLibrary(outputPath) : ''
      await this.releaseVideoSessionResources(false)
      this.sendToKotlin(
        'compose.camera:videoRecordingStopped',
        JSON.stringify({ path: mediaUri, sourcePath: outputPath ?? '', mimeType: 'video/mp4' })
      )
    } catch (e) {
      ComposeLogger.e(TAG, 'stopVideoRecordingInternal failed: ' + e)
      await this.releaseVideoSessionResources(false)
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: `Stop video recording failed: ${e}`, code: -24 })
      )
    } finally {
      this.videoTransitionActive = false
      this.previewRequested = true
      this.deferredPreviewRequested = null
      this.requestPreviewSync()
    }
  }

  private async startImageStreamInternal(): Promise<void> {
    if (this.imageStreamEnabled) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Image stream is already active', code: 4097 })
      )
      return
    }
    if (!this.previewing || !this.photoSession || !this.previewOutput) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'Camera preview is not ready for image stream', code: 4062 })
      )
      return
    }
    if (this.videoSessionActive || this.videoRecordingActive) {
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({
          message: 'Image stream is unavailable while video recording is active',
          code: 4063
        })
      )
      return
    }
    const granted = await this.requestPermission(CAMERA_PERMISSIONS)
    if (!granted) {
      this.sendToKotlin('compose.camera:error', JSON.stringify({ message: 'Camera permission denied', code: 4032 }))
      return
    }
    ComposeLogger.i(
      TAG,
      `startImageStreamInternal ready to rebind preview, previewing=${this.previewing}, ` +
        `photoSession=${this.photoSession !== null}, previewOutput=${this.previewOutput !== null}`
    )
    this.imageStreamEnabled = true
    this.imageStreamStartPending = true
    this.requestPreviewSync()
  }

  private async stopImageStreamInternal(): Promise<void> {
    if (!this.imageStreamEnabled && !this.imageStreamStartPending) {
      this.sendToKotlin('compose.camera:imageStreamStopped', JSON.stringify({ enabled: false }))
      return
    }
    this.resetImageStreamState(false)
    this.requestPreviewSync()
    this.sendToKotlin('compose.camera:imageStreamStopped', JSON.stringify({ enabled: false }))
  }

  private resetImageStreamState(notifyKotlin: boolean): void {
    const wasActive = this.imageStreamEnabled || this.imageStreamStartPending
    this.imageStreamEnabled = false
    this.imageStreamStartPending = false
    if (notifyKotlin && wasActive) {
      this.sendToKotlin('compose.camera:imageStreamStopped', JSON.stringify({ enabled: false }))
    }
  }

  private async createImageStreamOutput(
    cameraManager: camera.CameraManager,
    profile: camera.Profile,
  ): Promise<camera.PreviewOutput> {
    const receiverSurfaceId = await this.ensureImageReceiver(profile)
    ComposeLogger.i(
      TAG,
      `createImageStreamOutput profileFormat=${Number(profile.format ?? -1)}, ` +
        `size=${Number(profile.size?.width ?? 0)}x${Number(profile.size?.height ?? 0)}, ` +
        `receiverSurfaceId=${receiverSurfaceId}`
    )
    return cameraManager.createPreviewOutput(profile, receiverSurfaceId)
  }

  private async ensureImageReceiver(profile: camera.Profile): Promise<string> {
    const width = Number(profile.size?.width ?? 640)
    const height = Number(profile.size?.height ?? 480)
    const cameraFormat = Number(profile.format ?? camera.CameraFormat.CAMERA_FORMAT_YUV_420_SP)
    // ImageReceiver only accepts JPEG; actual frame format is determined by the camera profile.
    const receiverFormat = image.ImageFormat.JPEG
    const sizeKey = `${width}x${height}:${cameraFormat}->${receiverFormat}`
    if (this.imageReceiver && this.imageReceiverSurfaceId && this.imageStreamSizeKey === sizeKey) {
      return this.imageReceiverSurfaceId
    }
    await this.releaseImageReceiver()
    ComposeLogger.i(
      TAG,
      `ensureImageReceiver width=${width}, height=${height}, cameraFormat=${cameraFormat}, ` +
        `receiverFormat=${receiverFormat}, sizeKey=${sizeKey}`
    )
    const receiverSize: image.Size = { width: width, height: height }
    const receiver = image.createImageReceiver(receiverSize, receiverFormat, 8)
    const surfaceId = await receiver.getReceivingSurfaceId()
    ComposeLogger.i(TAG, `ensureImageReceiver surfaceId=${surfaceId}`)
    this.imageReceiver = receiver
    this.imageReceiverSurfaceId = surfaceId
    this.imageStreamSizeKey = sizeKey
    this.imageStreamListenerRegistered = true
    receiver.on('imageArrival', async () => {
      await this.handleImageArrival()
    })
    return surfaceId
  }

  private async handleImageArrival(): Promise<void> {
    if (!this.imageStreamEnabled || !this.imageReceiver || this.imageStreamDelivering) {
      return
    }
    this.imageStreamDelivering = true
    let frameImage: image.Image | null = null
    try {
      frameImage = await this.imageReceiver.readLatestImage()
      const payload = await this.buildImageStreamFramePayload(frameImage)
      if (payload) {
        this.sendToKotlin('compose.camera:imageStreamFrame', payload)
      }
    } catch (e) {
      ComposeLogger.e(TAG, 'handleImageArrival failed: ' + e)
    } finally {
      try {
        await frameImage?.release?.()
      } catch (_releaseError) {
      }
      this.imageStreamDelivering = false
    }
  }

  private async buildImageStreamFramePayload(frameImage: image.Image): Promise<string | null> {
    const width = Number(frameImage.size?.width ?? 0)
    const height = Number(frameImage.size?.height ?? 0)
    const format = Number(frameImage.format ?? 0)
    const yPlane = await this.tryBuildImagePlane(frameImage, image.ComponentType.YUV_Y, width, height)
    const uPlane = await this.tryBuildImagePlane(
      frameImage,
      image.ComponentType.YUV_U,
      Math.floor(width / 2),
      Math.floor(height / 2)
    )
    const vPlane = await this.tryBuildImagePlane(
      frameImage,
      image.ComponentType.YUV_V,
      Math.floor(width / 2),
      Math.floor(height / 2)
    )
    const jpegPlane = (!yPlane && !uPlane && !vPlane)
      ? await this.tryBuildImagePlane(frameImage, image.ComponentType.JPEG, width, height)
      : null
    if (!yPlane && !uPlane && !vPlane && !jpegPlane) {
      return null
    }
    const payload: ImageStreamFramePayload = { width, height, format, rotation: this.resolveCaptureDeviceDegree() }
    this.appendPlanePayload(payload, 'y', yPlane)
    this.appendPlanePayload(payload, 'u', uPlane)
    this.appendPlanePayload(payload, 'v', vPlane)
    this.appendPlanePayload(payload, 'jpeg', jpegPlane)
    return JSON.stringify(payload)
  }

  private async tryBuildImagePlane(
    frameImage: image.Image,
    componentType: image.ComponentType,
    width: number,
    height: number,
  ): Promise<ImageStreamPlanePayload | null> {
    try {
      const component = await frameImage.getComponent(componentType)
      const byteBuffer = component?.byteBuffer
      if (!byteBuffer || byteBuffer.byteLength <= 0) {
        return null
      }
      const plane: ImageStreamPlanePayload = {
        bytes: this.encodeBase64(byteBuffer),
        rowStride: Number(component.rowStride ?? 0),
        pixelStride: Number(component.pixelStride ?? 0),
        width: Math.max(width, 0),
        height: Math.max(height, 0),
      }
      return plane
    } catch (_e) {
      return null
    }
  }

  private appendPlanePayload(
    payload: ImageStreamFramePayload,
    prefix: string,
    plane: ImageStreamPlanePayload | null,
  ): void {
    if (!plane) {
      return
    }
    switch (prefix) {
      case 'y':
        payload.yBytes = plane.bytes
        payload.yRowStride = plane.rowStride
        payload.yPixelStride = plane.pixelStride
        payload.yWidth = plane.width
        payload.yHeight = plane.height
        break
      case 'u':
        payload.uBytes = plane.bytes
        payload.uRowStride = plane.rowStride
        payload.uPixelStride = plane.pixelStride
        payload.uWidth = plane.width
        payload.uHeight = plane.height
        break
      case 'v':
        payload.vBytes = plane.bytes
        payload.vRowStride = plane.rowStride
        payload.vPixelStride = plane.pixelStride
        payload.vWidth = plane.width
        payload.vHeight = plane.height
        break
      case 'jpeg':
        payload.jpegBytes = plane.bytes
        payload.jpegRowStride = plane.rowStride
        payload.jpegPixelStride = plane.pixelStride
        payload.jpegWidth = plane.width
        payload.jpegHeight = plane.height
        break
      default:
        break
    }
  }

  private async releaseImageReceiver(): Promise<void> {
    try {
      if (this.imageReceiver && this.imageStreamListenerRegistered) {
        this.imageReceiver.off('imageArrival')
      }
    } catch (_offError) {
    }
    try {
      await this.imageReceiver?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseImageReceiver failed: ' + e)
    }
    this.imageReceiver = null
    this.imageReceiverSurfaceId = null
    this.imageStreamListenerRegistered = false
    this.imageStreamDelivering = false
    this.imageStreamSizeKey = null
    this.imageStreamStartPending = false
  }

  private async prepareVideoRecorder(videoProfile: camera.VideoProfile): Promise<string> {
    await this.releaseVideoRecorderOnly()
    const context = this.getAbilityContext()
    const filePath = this.buildVideoOutputPath(context)
    const file = fs.openSync(
      filePath,
      fs.OpenMode.CREATE | fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC
    )
    try {
      const recorder = await media.createAVRecorder()
      const frameRate = Number(videoProfile.frameRateRange?.max ?? videoProfile.frameRateRange?.min ?? 30)
      const width = Number(videoProfile.size.width ?? 1280)
      const height = Number(videoProfile.size.height ?? 720)
      const config: media.AVRecorderConfig = {
        videoSourceType: media.VideoSourceType.VIDEO_SOURCE_TYPE_SURFACE_YUV,
        profile: {
          fileFormat: media.ContainerFormatType.CFT_MPEG_4,
          videoCodec: media.CodecMimeType.VIDEO_AVC,
          videoFrameWidth: width,
          videoFrameHeight: height,
          videoFrameRate: frameRate,
          videoBitrate: this.estimateVideoBitrate(width, height, frameRate),
        },
        url: `fd://${file.fd}`,
      }
      await recorder.prepare(config)
      const surfaceId = await recorder.getInputSurface()
      this.avRecorder = recorder
      this.videoRecordingFile = file
      this.videoRecordingPath = filePath
      return surfaceId
    } catch (e) {
      try {
        fs.closeSync(file)
      } catch (_closeError) {
      }
      const errorMessage = e instanceof Error ? e.message : String(e)
      throw new Error(errorMessage)
    }
  }

  private estimateVideoBitrate(width: number, height: number, frameRate: number): number {
    const pixelsPerFrame = Math.max(width, 1) * Math.max(height, 1)
    const bitsPerSecond = Math.round(pixelsPerFrame * Math.max(frameRate, 1) * 0.18)
    return Math.max(2_000_000, Math.min(bitsPerSecond, 24_000_000))
  }

  private buildVideoOutputPath(context: common.UIAbilityContext): string {
    const baseDir = context.filesDir || context.cacheDir || context.tempDir
    return `${baseDir}/compose_ui_adaptive_video_${Date.now()}.mp4`
  }

  private async forceStopVideoSession(reason: string, notifyError: boolean): Promise<void> {
    ComposeLogger.w(TAG, `forceStopVideoSession reason=${reason}`)
    await this.releaseVideoSessionResources(false)
    if (notifyError) {
      this.sendToKotlin('compose.camera:error', JSON.stringify({ message: reason, code: -25 }))
    }
  }

  private async releaseVideoSessionResources(resetPath: boolean): Promise<void> {
    try {
      await this.videoOutput?.stop?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoSessionResources videoOutput.stop failed: ' + e)
    }
    try {
      await this.videoSession?.stop?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoSessionResources videoSession.stop failed: ' + e)
    }
    this.unregisterFocusStateListener(this.videoSession)
    try {
      await this.videoSession?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoSessionResources videoSession.release failed: ' + e)
    }
    try {
      await this.videoOutput?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoSessionResources videoOutput.release failed: ' + e)
    }
    try {
      await this.previewOutput?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoSessionResources previewOutput.release failed: ' + e)
    }
    try {
      await this.cameraInput?.close?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoSessionResources cameraInput.close failed: ' + e)
    }
    await this.releaseVideoRecorderOnly()

    this.videoSession = null
    this.videoOutput = null
    this.previewOutput = null
    this.cameraInput = null
    this.previewing = false
    this.videoSessionActive = false
    this.videoRecordingActive = false
    this.videoRecordingPaused = false
    this.activePreviewKey = null
    if (resetPath) {
      this.videoRecordingPath = null
    }
  }

  private async releaseVideoRecorderOnly(): Promise<void> {
    try {
      await this.avRecorder?.release?.()
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoRecorderOnly recorder.release failed: ' + e)
    }
    try {
      if (this.videoRecordingFile) {
        fs.closeSync(this.videoRecordingFile)
      }
    } catch (e) {
      ComposeLogger.w(TAG, 'releaseVideoRecorderOnly file close failed: ' + e)
    }
    this.avRecorder = null
    this.videoRecordingFile = null
  }

  private rotationDegreesToImageRotation(degrees: number): camera.ImageRotation {
    const normalized = ((degrees % 360) + 360) % 360
    switch (normalized) {
      case 90:
        return camera.ImageRotation.ROTATION_90
      case 180:
        return camera.ImageRotation.ROTATION_180
      case 270:
        return camera.ImageRotation.ROTATION_270
      default:
        return camera.ImageRotation.ROTATION_0
    }
  }

  /** Same pattern as resolvePhotoCaptureRotation, using VideoOutput.getVideoRotation. */
  private resolveVideoCaptureRotation(): camera.ImageRotation {
    const deviceDegree = this.resolveCaptureDeviceDegree()
    const fallback = this.rotationDegreesToImageRotation(deviceDegree)
    if (!this.videoOutput) {
      return fallback
    }
    try {
      return this.videoOutput.getVideoRotation(deviceDegree)
    } catch (e) {
      ComposeLogger.w(TAG, 'getVideoRotation failed: ' + e)
      return fallback
    }
  }

  private registerDisplayChangeListener(): void {
    this.displayChangeCallback = () => {
      if (this.previewing && this.previewOutput) {
        void this.applyPreviewOrientation()
      }
    }
    try {
      display.on('change', this.displayChangeCallback)
    } catch (e) {
      ComposeLogger.w(TAG, 'display.on(\'change\') failed: ' + e)
      this.displayChangeCallback = null
    }
  }

  private unregisterDisplayChangeListener(): void {
    if (this.displayChangeCallback === null) {
      return
    }
    try {
      display.off('change', this.displayChangeCallback)
    } catch (e) {
      ComposeLogger.w(TAG, 'display.off(\'change\') failed: ' + e)
    }
    this.displayChangeCallback = null
  }

  private resolveDisplayImageRotation(): camera.ImageRotation {
    const displayRotation = display.getDefaultDisplaySync().rotation
    return displayRotation * camera.ImageRotation.ROTATION_90
  }

  private resolveCaptureDeviceDegree(): number {
    if (this.captureOrientationLocked) {
      return this.captureRotationDeg
    }
    return display.getDefaultDisplaySync().rotation * 90
  }

  private resolvePreviewRotation(output: camera.PreviewOutput): camera.ImageRotation {
    const displayImageRotation = this.resolveDisplayImageRotation()
    try {
      const previewRotation = output.getPreviewRotation?.(displayImageRotation)
      if (previewRotation !== undefined && previewRotation !== null) {
        return previewRotation
      }
    } catch (e) {
      ComposeLogger.w(TAG, 'getPreviewRotation failed: ' + e)
    }
    return camera.ImageRotation.ROTATION_0
  }

  private async applyPreviewOrientation(): Promise<void> {
    const outputs: (camera.PreviewOutput | null)[] = [this.previewOutput, this.streamOutput]
    for (const output of outputs) {
      if (!output) {
        continue
      }
      try {
        const previewRotation = this.resolvePreviewRotation(output)
        await output.setPreviewRotation?.(previewRotation, this.captureOrientationLocked)
        ComposeLogger.d(
          TAG,
          'setPreviewRotation displayRotation=' + display.getDefaultDisplaySync().rotation +
            ', previewRotation=' + previewRotation
        )
      } catch (e) {
        ComposeLogger.w(TAG, 'setPreviewRotation failed: ' + e)
      }
    }
  }

  private resolvePhotoCaptureRotation(): camera.ImageRotation {
    const deviceDegree = this.resolveCaptureDeviceDegree()
    const fallback = this.rotationDegreesToImageRotation(deviceDegree)
    if (!this.photoOutput) {
      return fallback
    }
    try {
      return this.photoOutput.getPhotoRotation(deviceDegree)
    } catch (e) {
      ComposeLogger.w(TAG, 'getPhotoRotation failed: ' + e)
      return fallback
    }
  }

  private buildPhotoCaptureSetting(): camera.PhotoCaptureSetting {
    return {
      quality: camera.QualityLevel.QUALITY_LEVEL_HIGH,
      rotation: this.resolvePhotoCaptureRotation(),
      mirror: this.previewMirror,
    }
  }

  private async applyCaptureOrientation(): Promise<void> {
    // Photo rotation is applied per capture via PhotoCaptureSetting.rotation (getPhotoRotation).
    ComposeLogger.d(
      TAG,
      'capture rotation=' + this.resolvePhotoCaptureRotation() + ', deviceDeg=' + this.resolveCaptureDeviceDegree()
    )
  }

  private createPhotoOutput(manager: camera.CameraManager, profile: camera.Profile): camera.PhotoOutput | null {
    try {
      return manager.createPhotoOutput(profile)
    } catch (e) {
      ComposeLogger.w(TAG, 'createPhotoOutput failed: ' + e)
      return null
    }
  }

  private registerPhotoOutputCallbacks(output: camera.PhotoOutput | null): void {
    if (!output) {
      return
    }
    try {
      output.on?.('photoAvailable', (...args: Object[]) => {
        if (!this.captureInFlight) {
          return
        }
        const callback = this.parsePhotoAvailableArgs(args)
        const err = callback.err
        const payload = callback.payload
        if (!payload) {
          if (err) {
            this.handlePhotoAvailable(err, payload)
          } else {
            ComposeLogger.w(TAG, 'photoAvailable callback without payload')
          }
          return
        }
        this.handlePhotoAvailable(err, payload)
      })
    } catch (e) {
      ComposeLogger.w(TAG, 'register photoAvailable failed: ' + e)
    }
    try {
      output.on?.('captureStartWithInfo', (_err: AsyncErrorPayload, info: Object) => {
        ComposeLogger.i(TAG, `captureStartWithInfo callback, info=${JSON.stringify(info)}`)
      })
    } catch (e) {
      ComposeLogger.w(TAG, 'register captureStartWithInfo failed: ' + e)
    }
    try {
      output.on?.('captureEnd', (_err: AsyncErrorPayload, info: Object) => {
        ComposeLogger.i(TAG, `captureEnd callback, info=${JSON.stringify(info)}`)
      })
    } catch (e) {
      ComposeLogger.w(TAG, 'register captureEnd failed: ' + e)
    }
    try {
      output.on?.('error', (error: Object) => {
        ComposeLogger.e(TAG, `photoOutput error callback, error=${JSON.stringify(error)}`)
      })
    } catch (e) {
      ComposeLogger.w(TAG, 'register photoOutput error failed: ' + e)
    }
  }

  private async handlePhotoAvailable(err: AsyncErrorPayload | null, photo: Object | null): Promise<void> {
    ComposeLogger.i(TAG, `photoAvailable callback, err=${JSON.stringify(err)}`)
    if (err) {
      this.captureInFlight = false
      this.clearCaptureTimeout()
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({
          message: `photoAvailable error: ${JSON.stringify(err)}`,
          code: err.code ?? -4
        })
      )
      return
    }
    if (!photo) {
      this.captureInFlight = false
      this.clearCaptureTimeout()
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: 'photoAvailable callback without photo payload', code: -8 })
      )
      return
    }
    try {
      const uri = await this.persistPhotoToMediaLibrary(photo)
      this.captureInFlight = false
      this.clearCaptureTimeout()
      this.sendToKotlin('compose.camera:pictureTaken', JSON.stringify({ path: uri, source: 'photoAvailable' }))
    } catch (e) {
      this.captureInFlight = false
      this.clearCaptureTimeout()
      ComposeLogger.e(TAG, `persistPhotoToMediaLibrary failed: ${e}`)
      this.sendToKotlin(
        'compose.camera:error',
        JSON.stringify({ message: `photoAvailable persist failed: ${e}`, code: -6 })
      )
    }
  }

  private parsePhotoAvailableArgs(args: Object[]): PhotoAvailableCallback {
    if (!Array.isArray(args) || args.length <= 0) {
      return this.buildPhotoAvailableCallback(null, null)
    }
    if (args.length >= 2) {
      return this.buildPhotoAvailableCallback(this.asAsyncError(args[0]), args[1] ?? null)
    }
    const single = args[0]
    const singleErr = this.asAsyncError(single)
    if (singleErr) {
      return this.buildPhotoAvailableCallback(singleErr, null)
    }
    return this.buildPhotoAvailableCallback(null, single ?? null)
  }

  private buildPhotoAvailableCallback(err: AsyncErrorPayload | null, payload: Object | null): PhotoAvailableCallback {
    const result: PhotoAvailableCallback = { err: null, payload: null }
    result.err = err
    result.payload = payload
    return result
  }

  private asAsyncError(value: Object): AsyncErrorPayload | null {
    if (!value || typeof value !== 'object') {
      return null
    }
    const record = value as Record<string, Object>
    const hasCode = typeof record['code'] === 'number'
    const hasMessage = typeof record['message'] === 'string'
    const hasName = typeof record['name'] === 'string'
    const hasStack = typeof record['stack'] === 'string'
    if (!hasCode && !hasMessage && !hasName && !hasStack) {
      return null
    }
    if (typeof record['main'] === 'object' || typeof record['uri'] === 'string') {
      return null
    }
    return value as AsyncErrorPayload
  }

  private async persistPhotoToMediaLibrary(photo: Object): Promise<string> {
    const context = this.getAbilityContext()
    const helper = photoAccessHelper.getPhotoAccessHelper(context)
    const uri = await helper.createAsset(photoAccessHelper.PhotoType.IMAGE, 'jpg')
    if (!uri) {
      throw new Error('createAsset returned empty uri')
    }
    const file = await fs.open(uri, fs.OpenMode.WRITE_ONLY)
    const photoPayload = photo as CameraPhotoPayload
    let imageReleased = false
    try {
      const mainImage = photoPayload.main
      if (!mainImage) {
        throw new Error('photo.main is undefined')
      }
      const jpegComponent = await mainImage.getComponent(image.ComponentType.JPEG)
      const jpegBuffer = jpegComponent?.byteBuffer
      if (!jpegBuffer || jpegBuffer.byteLength <= 0) {
        throw new Error('photo.main JPEG buffer is empty')
      }
      await fs.write(file.fd, jpegBuffer)
      await fs.fsync(file.fd)
      ComposeLogger.i(TAG, `persistPhotoToMediaLibrary success uri=${uri}, bytes=${jpegBuffer.byteLength}`)
      await mainImage.release()
      imageReleased = true
      return uri
    } finally {
      try {
        if (!imageReleased) {
          await photoPayload.main?.release?.()
        }
      } catch (_e) {
      }
      // HarmonyOS camera-shooting-case: release photo.main only; do not call photo.release()
      // after mainImage.release() — double release can hang ~15s and block pictureTaken.
      // try {
      //   await photoPayload.release?.()
      // } catch (_e) {
      // }
      try {
        await fs.close(file)
      } catch (_e) {
      }
    }
  }

  private async persistVideoToMediaLibrary(sourcePath: string): Promise<string> {
    const context = this.getAbilityContext()
    const helper = photoAccessHelper.getPhotoAccessHelper(context)
    const uri = await helper.createAsset(photoAccessHelper.PhotoType.VIDEO, 'mp4')
    if (!uri) {
      throw new Error('createAsset returned empty uri for video')
    }
    const sourceStat = fs.statSync(sourcePath)
    const sourceSize = Number(sourceStat.size ?? 0)
    if (sourceSize <= 0) {
      throw new Error(`video source file is empty: ${sourcePath}`)
    }
    const sourceFile = fs.openSync(sourcePath, fs.OpenMode.READ_ONLY)
    const file = await fs.open(uri, fs.OpenMode.WRITE_ONLY)
    try {
      const sourceBytes: ArrayBuffer = new ArrayBuffer(sourceSize)
      const bytesRead: number = fs.readSync(sourceFile.fd, sourceBytes)
      if (bytesRead <= 0) {
        throw new Error(`video source file read failed: ${sourcePath}`)
      }
      const bytesToWrite: ArrayBuffer = bytesRead === sourceBytes.byteLength
        ? sourceBytes
        : sourceBytes.slice(0, bytesRead)
      await fs.write(file.fd, bytesToWrite)
      await fs.fsync(file.fd)
      ComposeLogger.i(TAG, `persistVideoToMediaLibrary success uri=${uri}, sourcePath=${sourcePath}`)
      return uri
    } finally {
      try {
        fs.closeSync(sourceFile)
      } catch (_e) {
      }
      try {
        await fs.close(file)
      } catch (_e) {
      }
    }
  }

  private clearCaptureTimeout(): void {
    if (this.captureTimeoutId >= 0) {
      clearTimeout(this.captureTimeoutId)
      this.captureTimeoutId = -1
    }
  }

  private getCameraManager(): camera.CameraManager {
    if (this.cameraManager) {
      return this.cameraManager
    }
    const context = this.getAbilityContext()
    this.cameraManager = camera.getCameraManager(context)
    return this.cameraManager
  }

  private getAvailableCamerasInternal(): CameraDescriptor[] {
    const manager = this.getCameraManager()
    const devices = manager.getSupportedCameras?.()
    ComposeLogger.i(
      TAG,
      `getAvailableCamerasInternal raw devices length=${Array.isArray(devices) ? devices.length : -1}`
    )
    if (!Array.isArray(devices) || devices.length <= 0) {
      ComposeLogger.i(TAG, 'getAvailableCamerasInternal returning empty list')
      return []
    }

    const labelGroupCounts = new Map<string, number>()
    devices.forEach((device) => {
      const labelGroup = this.resolveLabelGroup(device)
      labelGroupCounts.set(labelGroup, (labelGroupCounts.get(labelGroup) ?? 0) + 1)
    })

    const descriptors: CameraDescriptor[] = []
    const labelGroupIndices = new Map<string, number>()
    devices.forEach((device, index) => {
      if (!device?.cameraId) {
        ComposeLogger.i(TAG, `getAvailableCamerasInternal skip device without cameraId index=${index}`)
        return
      }
      const facing = this.resolveFacing(device)
      const positionTag = this.resolvePositionTag(device)
      const cameraType = this.resolveCameraType(device)
      const connectionType = this.resolveConnectionType(device)
      const hostDeviceName = this.resolveHostDeviceName(device)
      const labelGroup = this.resolveLabelGroup(device)
      const labelIndex = labelGroupIndices.get(labelGroup) ?? 0
      labelGroupIndices.set(labelGroup, labelIndex + 1)
      const label = this.generateLabel(
        device,
        labelGroup,
        labelGroupCounts.get(labelGroup) ?? 1,
        labelIndex,
      )
      ComposeLogger.i(
        TAG,
        'getAvailableCamerasInternal device index=' + index +
          `, id=${device.cameraId}` +
          `, facing=${facing}` +
          `, positionTag=${positionTag}` +
          `, cameraType=${cameraType ?? 'undefined'}` +
          `, connectionType=${connectionType ?? 'undefined'}` +
          `, hostDeviceName=${hostDeviceName ?? 'undefined'}` +
          `, orientation=${Number(device.cameraOrientation ?? 0)}`
      )
      descriptors.push({
        id: device.cameraId,
        label,
        facing,
        orientation: Number(device.cameraOrientation ?? 0),
        positionTag,
        cameraType,
        connectionType,
        hostDeviceName,
      })
    })
    return descriptors
  }

  private resolveFacing(device: camera.CameraDevice): string {
    if (device.cameraPosition !== undefined && device.cameraPosition !== null) {
      switch (device.cameraPosition) {
        case camera.CameraPosition.CAMERA_POSITION_FRONT:
          return 'front'
        case camera.CameraPosition.CAMERA_POSITION_BACK:
          return 'back'
        case camera.CameraPosition?.CAMERA_POSITION_FOLD_INNER:
          return 'front'
      }
    }
    if (this.resolveCameraType(device) === 'true_depth') {
      return 'front'
    }
    if (this.resolveConnectionType(device) === 'usb_plugin' ||
      this.resolveConnectionType(device) === 'remote') {
      return 'external'
    }
    const raw = JSON.stringify(device ?? {}).toLowerCase()
    if (raw.includes('front')) {
      return 'front'
    }
    if (raw.includes('back')) {
      return 'back'
    }
    if (raw.includes('external')) {
      return 'external'
    }
    return 'unknown'
  }

  private resolvePositionTag(device: camera.CameraDevice): string {
    if (device.cameraPosition !== undefined && device.cameraPosition !== null) {
      switch (device.cameraPosition) {
        case camera.CameraPosition.CAMERA_POSITION_FRONT:
          return 'front'
        case camera.CameraPosition.CAMERA_POSITION_BACK:
          return 'back'
        case camera.CameraPosition?.CAMERA_POSITION_FOLD_INNER:
          return 'fold_inner'
        default:
          return 'unspecified'
      }
    }
    return 'unknown'
  }

  private resolveCameraType(device: camera.CameraDevice): string | undefined {
    if (device.cameraType === undefined || device.cameraType === null) {
      return undefined
    }
    switch (device.cameraType) {
      case camera.CameraType?.CAMERA_TYPE_DEFAULT:
        return 'default'
      case camera.CameraType?.CAMERA_TYPE_WIDE_ANGLE:
        return 'wide_angle'
      case camera.CameraType?.CAMERA_TYPE_ULTRA_WIDE:
        return 'ultra_wide'
      case camera.CameraType?.CAMERA_TYPE_TELEPHOTO:
        return 'telephoto'
      case camera.CameraType?.CAMERA_TYPE_TRUE_DEPTH:
        return 'true_depth'
      default:
        return 'unknown'
    }
  }

  private resolveConnectionType(device: camera.CameraDevice): string | undefined {
    if (device.connectionType === undefined || device.connectionType === null) {
      return undefined
    }
    switch (device.connectionType) {
      case camera.ConnectionType?.CAMERA_CONNECTION_BUILT_IN:
        return 'built_in'
      case camera.ConnectionType?.CAMERA_CONNECTION_USB_PLUGIN:
        return 'usb_plugin'
      case camera.ConnectionType?.CAMERA_CONNECTION_REMOTE:
        return 'remote'
      default:
        return 'unknown'
    }
  }

  private resolveHostDeviceName(device: camera.CameraDevice): string | undefined {
    return device.hostDeviceName && device.hostDeviceName.length > 0
      ? device.hostDeviceName
      : undefined
  }

  private resolveLabelGroup(device: camera.CameraDevice): string {
    const positionTag = this.resolvePositionTag(device)
    const connectionType = this.resolveConnectionType(device)
    if (connectionType === 'remote' || connectionType === 'usb_plugin') {
      return 'external'
    }
    if (positionTag === 'fold_inner') {
      return 'fold_inner'
    }
    const cameraType = this.resolveCameraType(device)
    if (cameraType === 'true_depth') {
      return 'front'
    }
    return this.resolveFacing(device)
  }

  private generateLabel(
    device: camera.CameraDevice,
    labelGroup: string,
    labelGroupCount: number,
    labelGroupIndex: number,
  ): string {
    const hostDeviceName = this.resolveHostDeviceName(device)
    if (hostDeviceName) {
      return labelGroupCount > 1
        ? `${hostDeviceName} Camera ${labelGroupIndex + 1}`
        : `${hostDeviceName} Camera`
    }

    const cameraType = this.resolveCameraType(device)
    const typeSuffix = this.generateTypeSuffix(cameraType)
    switch (labelGroup) {
      case 'front':
        return labelGroupCount > 1
          ? `Front Camera ${labelGroupIndex + 1}${typeSuffix}`
          : `Front Camera${typeSuffix}`
      case 'back':
        return labelGroupCount > 1
          ? `Back Camera ${labelGroupIndex + 1}${typeSuffix}`
          : `Back Camera${typeSuffix}`
      case 'fold_inner':
        return labelGroupCount > 1
          ? `Fold Inner Camera ${labelGroupIndex + 1}${typeSuffix}`
          : `Fold Inner Camera${typeSuffix}`
      case 'external':
        return labelGroupCount > 1
          ? `External Camera ${labelGroupIndex + 1}${typeSuffix}`
          : `External Camera${typeSuffix}`
      default:
        return labelGroupCount > 1
          ? `Camera ${labelGroupIndex + 1}${typeSuffix}`
          : `Camera${typeSuffix}`
    }
  }

  private generateTypeSuffix(cameraType: string | undefined): string {
    switch (cameraType) {
      case 'wide_angle':
        return ' (Wide Angle)'
      case 'ultra_wide':
        return ' (Ultra Wide)'
      case 'telephoto':
        return ' (Telephoto)'
      case 'true_depth':
        return ' (True Depth)'
      default:
        return ''
    }
  }

  private resolveCameraDevice(manager: camera.CameraManager): camera.CameraDevice | null {
    const devices = manager.getSupportedCameras?.()
    if (Array.isArray(devices) && devices.length > 0) {
      if (this.currentCameraId) {
        const selected = devices.find((device) => device?.cameraId === this.currentCameraId)
        if (selected) {
          return selected
        }
      }
      const firstDevice = devices[0]
      if (typeof firstDevice?.cameraId === 'string' && firstDevice.cameraId.length > 0) {
        return firstDevice
      }
    }
    return null
  }

  private encodeBase64(buffer: ArrayBuffer): string {
    const bytes = new Uint8Array(buffer)
    if (bytes.length <= 0) {
      return ''
    }
    const base64Chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
    let result = ''
    for (let index = 0; index < bytes.length; index += 3) {
      const b1 = bytes[index]
      const hasB2 = index + 1 < bytes.length
      const hasB3 = index + 2 < bytes.length
      const b2 = hasB2 ? bytes[index + 1] : 0
      const b3 = hasB3 ? bytes[index + 2] : 0
      const bitmap = (b1 << 16) | (b2 << 8) | b3
      result += base64Chars.substring((bitmap >> 18) & 63, ((bitmap >> 18) & 63) + 1)
      result += base64Chars.substring((bitmap >> 12) & 63, ((bitmap >> 12) & 63) + 1)
      result += hasB2 ? base64Chars.substring((bitmap >> 6) & 63, ((bitmap >> 6) & 63) + 1) : '='
      result += hasB3 ? base64Chars.substring(bitmap & 63, (bitmap & 63) + 1) : '='
    }
    return result
  }

  private getOutputCapability(
    manager: camera.CameraManager,
    device: camera.CameraDevice
  ): camera.CameraOutputCapability | null {
    try {
      return manager.getSupportedOutputCapability(device)
    } catch (e) {
      ComposeLogger.w(TAG, 'getSupportedOutputCapability(default) failed: ' + e)
    }
    try {
      return manager.getSupportedOutputCapability(
        device,
        camera.SceneMode?.NORMAL_PHOTO ?? 0
      )
    } catch (e) {
      ComposeLogger.w(TAG, 'getSupportedOutputCapability(scene) failed: ' + e)
      return null
    }
  }

  private getVideoOutputCapability(
    manager: camera.CameraManager,
    device: camera.CameraDevice
  ): camera.CameraOutputCapability | null {
    try {
      return manager.getSupportedOutputCapability(
        device,
        camera.SceneMode.NORMAL_VIDEO
      )
    } catch (e) {
      ComposeLogger.w(TAG, 'getSupportedOutputCapability(NORMAL_VIDEO) failed: ' + e)
    }
    // Fall back to default / photo capability if VIDEO scene query is unavailable.
    return this.getOutputCapability(manager, device)
  }

  private async requestPermission(permissions: Permissions[]): Promise<boolean> {
    try {
      const atManager = abilityAccessCtrl.createAtManager()
      const context = this.getAbilityContext()
      const result: PermissionRequestResult = await atManager.requestPermissionsFromUser(context, permissions)
      const authResults: number[] = result.authResults ?? []
      ComposeLogger.i(TAG, 'requestPermission authResults=' + JSON.stringify(authResults))
      if (authResults.length <= 0) {
        return false
      }
      return authResults.every((value) => value === 0)
    } catch (e) {
      ComposeLogger.w(TAG, 'requestPermission failed: ' + e)
      return false
    }
  }

  private getAbilityContext(): common.UIAbilityContext {
    return this.uiAbilityContext ?? (getContext() as common.UIAbilityContext)
  }

  private formatError(error: Object): string {
    const businessError = error as BusinessErrorLike
    if (typeof businessError.code === 'number') {
      const code = businessError.code
      const message = businessError.message ?? ''
      if (message.length > 0) {
        return `code=${code}, message=${message}`
      }
      return `code=${code}`
    }
    if (error instanceof Error) {
      if (error.message.length > 0) {
        return `${error.name}: ${error.message}`
      }
      return `${error.name} (camera operation rejected)`
    }
    return String(error)
  }

  private safeParseJson(message: string): Object | null {
    if (!message) {
      return null
    }
    try {
      return JSON.parse(message)
    } catch (e) {
      return null
    }
  }

  private sendToKotlin(event: string, data: string | Object): void {
    this.messenger.send(event, typeof data === 'string' ? data : JSON.stringify(data))
  }

  private getActiveSession(): camera.PhotoSession | camera.VideoSession | null {
    if (this.videoSessionActive && this.videoSession) {
      return this.videoSession
    }
    return this.photoSession
  }

  private resetControlState(): void {
    this.currentFlashMode = camera.FlashMode.FLASH_MODE_CLOSE
    this.currentExposureMode = camera.ExposureMode.EXPOSURE_MODE_AUTO
    this.currentFocusMode = camera.FocusMode.FOCUS_MODE_AUTO
    this.currentExposureBias = 0
    this.nowZoom = 1.0
    this.lastFocusPoint = null
    this.lastMeteringPoint = null
  }

  private parseRequestId(message: string): number {
    const payload = this.safeParseJson(message) as ControlPayload | null
    return typeof payload?.requestId === 'number' ? payload.requestId : -1
  }

  private parseFlashMode(modeStr: string | undefined): camera.FlashMode | null {
    switch (modeStr) {
      case 'off':
        return camera.FlashMode.FLASH_MODE_CLOSE
      case 'auto':
        return camera.FlashMode.FLASH_MODE_AUTO
      case 'always':
        return camera.FlashMode.FLASH_MODE_OPEN
      case 'torch':
        return camera.FlashMode.FLASH_MODE_ALWAYS_OPEN
      default:
        return null
    }
  }

  private parseExposureMode(modeStr: string | undefined): camera.ExposureMode | null {
    switch (modeStr) {
      case 'auto':
        return camera.ExposureMode.EXPOSURE_MODE_AUTO
      case 'locked':
        return camera.ExposureMode.EXPOSURE_MODE_LOCKED
      default:
        return null
    }
  }

  private parseFocusMode(modeStr: string | undefined): camera.FocusMode | null {
    switch (modeStr) {
      case 'auto':
        return camera.FocusMode.FOCUS_MODE_AUTO
      case 'locked':
        return camera.FocusMode.FOCUS_MODE_LOCKED
      default:
        return null
    }
  }

  private parsePointPayload(message: string): PointPayload {
    const payload = this.safeParseJson(message) as ControlPayload | null
    const reset = payload?.reset === true
    const x = typeof payload?.x === 'number' ? payload.x : null
    const y = typeof payload?.y === 'number' ? payload.y : null
    const result: PointPayload = { x: x, y: y, reset: reset }
    return result
  }

  private parseNumberField(message: string, field: string): number | null {
    const payload = this.safeParseJson(message) as ControlPayload | null
    if (payload === null) {
      return null
    }
    if (field === 'offset') {
      return typeof payload.offset === 'number' ? payload.offset : null
    }
    if (field === 'zoom') {
      return typeof payload.zoom === 'number' ? payload.zoom : null
    }
    return null
  }

  private createControlError(code: number, message: string): ControlErrorPayload {
    const error: ControlErrorPayload = { code: code, message: message }
    return error
  }

  private sendControlResult(requestId: number, success: boolean, error?: ControlErrorPayload, value?: number): void {
    const payload: ControlResultPayload = { requestId: requestId, success: success }
    if (error) {
      payload.error = error
    }
    if (typeof value === 'number') {
      payload.value = value
    }
    this.sendToKotlin('compose.camera:controlResult', payload)
  }

  private handleSetFlashMode(message: string): string {
    const requestId = this.parseRequestId(message)
    const payload = this.safeParseJson(message) as ControlPayload | null
    const mode = this.parseFlashMode(payload?.mode)
    const session = this.getActiveSession()
    if (!session) {
      this.sendControlResult(requestId, false, this.createControlError(406, 'Camera is not ready'))
      return ''
    }
    if (!session.hasFlash()) {
      this.sendControlResult(requestId, false, this.createControlError(501, 'Device has no flash'))
      return ''
    }
    if (mode === null) {
      this.sendControlResult(requestId, false, this.createControlError(502, 'Invalid flash mode'))
      return ''
    }
    if (!session.isFlashModeSupported(mode)) {
      this.sendControlResult(requestId, false, this.createControlError(502, 'Flash mode unsupported'))
      return ''
    }
    try {
      session.setFlashMode(mode)
      this.currentFlashMode = mode
      this.sendControlResult(requestId, true)
    } catch (e) {
      this.sendControlResult(requestId, false, this.createControlError(-1, this.formatError(e)))
    }
    return ''
  }

  private handleSetExposureMode(message: string): string {
    const requestId = this.parseRequestId(message)
    const payload = this.safeParseJson(message) as ControlPayload | null
    const mode = this.parseExposureMode(payload?.mode)
    const session = this.getActiveSession()
    if (!session) {
      this.sendControlResult(requestId, false, this.createControlError(406, 'Camera is not ready'))
      return ''
    }
    if (mode === null) {
      this.sendControlResult(requestId, false, this.createControlError(502, 'Invalid exposure mode'))
      return ''
    }
    if (!session.isExposureModeSupported(mode)) {
      this.sendControlResult(requestId, false, this.createControlError(502, 'Exposure mode unsupported'))
      return ''
    }
    try {
      session.setExposureMode(mode)
      this.currentExposureMode = mode
      this.sendControlResult(requestId, true)
    } catch (e) {
      this.sendControlResult(requestId, false, this.createControlError(-1, this.formatError(e)))
    }
    return ''
  }

  private handleSetExposurePoint(message: string): string {
    const requestId = this.parseRequestId(message)
    const pointPayload = this.parsePointPayload(message)
    const x = pointPayload.x
    const y = pointPayload.y
    const reset = pointPayload.reset
    const session = this.getActiveSession()
    if (!session) {
      this.sendControlResult(requestId, false, this.createControlError(406, 'Camera is not ready'))
      return ''
    }
    let point: camera.Point | null = null
    if (!reset && x !== null && y !== null) {
      point = { x: x, y: y }
    }
    try {
      session.setMeteringPoint(point)
      this.lastMeteringPoint = point
      this.sendControlResult(requestId, true)
    } catch (e) {
      this.sendControlResult(requestId, false, this.createControlError(-1, this.formatError(e)))
    }
    return ''
  }

  private handleSetExposureOffset(message: string): string {
    const requestId = this.parseRequestId(message)
    const offset = this.parseNumberField(message, 'offset')
    const session = this.getActiveSession()
    if (!session || offset === null) {
      this.sendControlResult(requestId, false, this.createControlError(406, 'Camera is not ready or invalid offset'))
      return ''
    }
    try {
      const range = session.getExposureBiasRange()
      if (range.length <= 0) {
        this.sendControlResult(requestId, false, this.createControlError(502, 'Exposure bias range unavailable'))
        return ''
      }
      const min = range[0]
      const max = range[range.length - 1]
      if (offset < min || offset > max) {
        this.sendControlResult(requestId, false, this.createControlError(503, `Offset out of range [${min}, ${max}]`))
        return ''
      }
      session.setExposureBias(offset)
      this.currentExposureBias = offset
      this.sendControlResult(requestId, true, undefined, offset)
    } catch (e) {
      this.sendControlResult(requestId, false, this.createControlError(-1, this.formatError(e)))
    }
    return ''
  }

  private handleGetExposureOffsetRange(message: string): string {
    const requestId = this.parseRequestId(message)
    const session = this.getActiveSession()
    if (!session) {
      const fallback: ExposureOffsetRangeResultPayload = {
        requestId: requestId,
        min: 0,
        max: 0,
        step: 0.5,
        current: this.currentExposureBias,
      }
      this.sendToKotlin('compose.camera:exposureOffsetRangeResult', fallback)
      return ''
    }
    try {
      const range = session.getExposureBiasRange()
      const min = range.length > 0 ? range[0] : 0
      const max = range.length > 0 ? range[range.length - 1] : 0
      const step = this.computeExposureBiasStep(range)
      const result: ExposureOffsetRangeResultPayload = {
        requestId: requestId,
        min: min,
        max: max,
        step: step,
        current: this.currentExposureBias,
      }
      this.sendToKotlin('compose.camera:exposureOffsetRangeResult', result)
    } catch (e) {
      const fallback: ExposureOffsetRangeResultPayload = {
        requestId: requestId,
        min: 0,
        max: 0,
        step: 0.5,
        current: this.currentExposureBias,
      }
      this.sendToKotlin('compose.camera:exposureOffsetRangeResult', fallback)
    }
    return ''
  }

  private delay(ms: number): Promise<void> {
    return new Promise((resolve) => setTimeout(resolve, ms))
  }

  private registerFocusStateListener(session: camera.PhotoSession | camera.VideoSession): void {
    this.teardownFocusStateListener()
    this.lastCameraFocusState = null
    const listener = (err: BusinessError, focusState: camera.FocusState) => {
      if (err !== undefined && err.code !== 0) {
        return
      }
      this.lastCameraFocusState = focusState
    }
    this.focusStateListener = listener
    try {
      session.on('focusStateChange', listener)
    } catch (e) {
      ComposeLogger.w(TAG, 'registerFocusStateListener failed: ' + this.formatError(e))
      this.focusStateListener = null
    }
  }

  private unregisterFocusStateListener(session: camera.PhotoSession | camera.VideoSession | null): void {
    if (!session || !this.focusStateListener) {
      return
    }
    try {
      session.off('focusStateChange', this.focusStateListener)
    } catch (e) {
    }
    this.focusStateListener = null
    this.lastCameraFocusState = null
  }

  private teardownFocusStateListener(): void {
    if (!this.focusStateListener) {
      return
    }
    const listener = this.focusStateListener
    try {
      this.photoSession?.off('focusStateChange', listener)
    } catch (e) {
    }
    try {
      this.videoSession?.off('focusStateChange', listener)
    } catch (e) {
    }
    this.focusStateListener = null
    this.lastCameraFocusState = null
  }

  private async waitForCameraFocused(timeoutMs: number): Promise<boolean> {
    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      if (this.lastCameraFocusState === camera.FocusState.FOCUS_STATE_FOCUSED) {
        return true
      }
      await this.delay(100)
    }
    return this.lastCameraFocusState === camera.FocusState.FOCUS_STATE_FOCUSED
  }

  private async handleSetFocusModeAsync(message: string): Promise<void> {
    const requestId = this.parseRequestId(message)
    const payload = this.safeParseJson(message) as ControlPayload | null
    const mode = this.parseFocusMode(payload?.mode)
    const session = this.getActiveSession()
    if (!session) {
      this.sendControlResult(requestId, false, this.createControlError(406, 'Camera is not ready'))
      return
    }
    if (mode === null) {
      this.sendControlResult(requestId, false, this.createControlError(502, 'Invalid focus mode'))
      return
    }
    try {
      if (mode === camera.FocusMode.FOCUS_MODE_LOCKED) {
        if (!session.isFocusModeSupported(mode)) {
          this.sendControlResult(
            requestId,
            false,
            this.createControlError(502, 'Focus lock mode is not supported on this camera'),
          )
          return
        }
        if (!session.isFocusModeSupported(camera.FocusMode.FOCUS_MODE_AUTO)) {
          this.sendControlResult(
            requestId,
            false,
            this.createControlError(502, 'Auto focus is required before locking focus'),
          )
          return
        }
        this.lastCameraFocusState = null
        try {
          session.setFocusMode(camera.FocusMode.FOCUS_MODE_AUTO)
          const focusPoint = this.lastFocusPoint ?? { x: 0.5, y: 0.5 }
          session.setFocusPoint(focusPoint)
          this.lastFocusPoint = focusPoint
        } catch (e) {
          ComposeLogger.w(TAG, 'prepare focus lock failed: ' + this.formatError(e))
        }
        const focused = await this.waitForCameraFocused(2000)
        if (!focused) {
          ComposeLogger.w(TAG, 'focus lock proceeding without confirmed FOCUS_STATE_FOCUSED')
          await this.delay(500)
        }
        session.setFocusMode(mode)
        this.currentFocusMode = mode
        this.sendControlResult(requestId, true)
        return
      }

      if (!session.isFocusModeSupported(mode)) {
        this.sendControlResult(requestId, false, this.createControlError(502, 'Focus mode unsupported'))
        return
      }
      session.setFocusMode(mode)
      this.currentFocusMode = mode
      this.sendControlResult(requestId, true)
    } catch (e) {
      this.sendControlResult(requestId, false, this.createControlError(-1, this.formatError(e)))
    }
  }

  private handleSetFocusPoint(message: string): string {
    const requestId = this.parseRequestId(message)
    const pointPayload = this.parsePointPayload(message)
    const x = pointPayload.x
    const y = pointPayload.y
    const reset = pointPayload.reset
    const session = this.getActiveSession()
    if (!session) {
      this.sendControlResult(requestId, false, this.createControlError(406, 'Camera is not ready'))
      return ''
    }
    let point: camera.Point | null = null
    if (!reset && x !== null && y !== null) {
      point = { x: y, y: 1 - x }
    }
    try {
      session.setFocusPoint(point)
      this.lastFocusPoint = point
      this.sendControlResult(requestId, true)
    } catch (e) {
      this.sendControlResult(requestId, false, this.createControlError(-1, this.formatError(e)))
    }
    return ''
  }

  private handleSetZoomLevel(message: string): string {
    const requestId = this.parseRequestId(message)
    const zoom = this.parseNumberField(message, 'zoom')
    const session = this.getActiveSession()
    if (!session || zoom === null) {
      this.sendControlResult(requestId, false, this.createControlError(406, 'Camera is not ready or invalid zoom'))
      return ''
    }
    try {
      const range = session.getZoomRatioRange()
      if (range.length <= 0) {
        this.sendControlResult(requestId, false, this.createControlError(502, 'Zoom range unavailable'))
        return ''
      }
      const min = Math.min(...range)
      const max = Math.max(...range)
      if (zoom < min || zoom > max) {
        this.sendControlResult(requestId, false, this.createControlError(503, `Zoom out of bounds [${min}, ${max}]`))
        return ''
      }
      session.setZoomRatio(zoom)
      this.nowZoom = zoom
      this.sendControlResult(requestId, true)
    } catch (e) {
      this.sendControlResult(requestId, false, this.createControlError(-1, this.formatError(e)))
    }
    return ''
  }

  private handleGetZoomRange(message: string): string {
    const requestId = this.parseRequestId(message)
    const session = this.getActiveSession()
    if (!session) {
      const fallback: ZoomRangeResultPayload = {
        requestId: requestId,
        min: 1.0,
        max: 1.0,
        current: this.nowZoom,
      }
      this.sendToKotlin('compose.camera:zoomRangeResult', fallback)
      return ''
    }
    try {
      const range = session.getZoomRatioRange()
      const min = range.length > 0 ? Math.min(...range) : 1.0
      const max = range.length > 0 ? Math.max(...range) : 1.0
      const result: ZoomRangeResultPayload = {
        requestId: requestId,
        min: min,
        max: max,
        current: this.nowZoom,
      }
      this.sendToKotlin('compose.camera:zoomRangeResult', result)
    } catch (e) {
      const fallback: ZoomRangeResultPayload = {
        requestId: requestId,
        min: 1.0,
        max: 1.0,
        current: this.nowZoom,
      }
      this.sendToKotlin('compose.camera:zoomRangeResult', fallback)
    }
    return ''
  }

  private computeExposureBiasStep(range: number[]): number {
    if (range.length >= 2) {
      const step = range[1] - range[0]
      if (step > 0) {
        return step
      }
    }
    return 0.5
  }

  private async applyFlashMode(session: camera.PhotoSession | camera.VideoSession): Promise<void> {
    if (!session.hasFlash()) {
      return
    }
    try {
      if (session.isFlashModeSupported(this.currentFlashMode)) {
        session.setFlashMode(this.currentFlashMode)
      }
    } catch (e) {
      ComposeLogger.w(TAG, 'applyFlashMode failed: ' + this.formatError(e))
    }
  }

  private async applySessionControlSettings(session: camera.PhotoSession | camera.VideoSession): Promise<void> {
    try {
      session.setZoomRatio(this.nowZoom)
    } catch (e) {
      ComposeLogger.w(TAG, 'restore zoom failed: ' + this.formatError(e))
    }
    await this.applyFlashMode(session)
    try {
      if (session.isExposureModeSupported(this.currentExposureMode)) {
        session.setExposureMode(this.currentExposureMode)
      }
    } catch (e) {
      ComposeLogger.w(TAG, 'restore exposure mode failed: ' + this.formatError(e))
    }
    try {
      if (session.isFocusModeSupported(this.currentFocusMode)) {
        session.setFocusMode(this.currentFocusMode)
      }
    } catch (e) {
      ComposeLogger.w(TAG, 'restore focus mode failed: ' + this.formatError(e))
    }
    try {
      const range = session.getExposureBiasRange()
      if (range.length > 0) {
        const min = range[0]
        const max = range[range.length - 1]
        const bias = Math.min(Math.max(this.currentExposureBias, min), max)
        session.setExposureBias(bias)
        this.currentExposureBias = bias
      }
    } catch (e) {
      ComposeLogger.w(TAG, 'restore exposure bias failed: ' + this.formatError(e))
    }
    try {
      session.setMeteringPoint(this.lastMeteringPoint)
    } catch (e) {
      ComposeLogger.w(TAG, 'restore metering point failed: ' + this.formatError(e))
    }
    try {
      session.setFocusPoint(this.lastFocusPoint)
    } catch (e) {
      ComposeLogger.w(TAG, 'restore focus point failed: ' + this.formatError(e))
    }
  }

  private probeMeteringPointSupported(session: camera.PhotoSession | camera.VideoSession): boolean {
    try {
      const centerPoint: camera.Point = { x: 0.5, y: 0.5 }
      session.setMeteringPoint(centerPoint)
      return true
    } catch (e) {
      return false
    }
  }

  private probeFocusPointSupported(session: camera.PhotoSession | camera.VideoSession): boolean {
    try {
      const centerPoint: camera.Point = { x: 0.5, y: 0.5 }
      session.setFocusPoint(centerPoint)
      return true
    } catch (e) {
      return false
    }
  }

  private buildCapabilitiesSnapshot(
    session: camera.PhotoSession | camera.VideoSession | null
  ): CameraCapabilitiesSnapshot {
    if (!session) {
      const emptySnapshot: CameraCapabilitiesSnapshot = {
        hasFlash: false,
        flashModes: [],
        focusModes: [],
        exposurePointSupported: false,
        focusPointSupported: false,
        minZoom: 1.0,
        maxZoom: 1.0,
        minExposureOffset: 0,
        maxExposureOffset: 0,
        exposureOffsetStep: 0.5,
      }
      return emptySnapshot
    }
    const flashModes: string[] = []
    const hasFlash = session.hasFlash()
    if (hasFlash) {
      const candidates: FlashModeCandidate[] = [
        { mode: camera.FlashMode.FLASH_MODE_CLOSE, name: 'off' },
        { mode: camera.FlashMode.FLASH_MODE_AUTO, name: 'auto' },
        { mode: camera.FlashMode.FLASH_MODE_OPEN, name: 'always' },
        { mode: camera.FlashMode.FLASH_MODE_ALWAYS_OPEN, name: 'torch' },
      ]
      candidates.forEach((candidate) => {
        try {
          if (session.isFlashModeSupported(candidate.mode)) {
            flashModes.push(candidate.name)
          }
        } catch (e) {
        }
      })
    }
    const focusModes: string[] = []
    let autoFocusSupported = false
    try {
      autoFocusSupported = session.isFocusModeSupported(camera.FocusMode.FOCUS_MODE_AUTO)
    } catch (e) {
    }
    if (autoFocusSupported) {
      focusModes.push('auto')
      try {
        if (session.isFocusModeSupported(camera.FocusMode.FOCUS_MODE_LOCKED)) {
          focusModes.push('locked')
        }
      } catch (e) {
      }
    } else {
      const focusModeCandidates: FocusModeCandidate[] = [
        { mode: camera.FocusMode.FOCUS_MODE_AUTO, name: 'auto' },
        { mode: camera.FocusMode.FOCUS_MODE_LOCKED, name: 'locked' },
      ]
      focusModeCandidates.forEach((candidate) => {
        try {
          if (session.isFocusModeSupported(candidate.mode)) {
            focusModes.push(candidate.name)
          }
        } catch (e) {
        }
      })
    }
    let minZoom = 1.0
    let maxZoom = 1.0
    try {
      const zoomRange = session.getZoomRatioRange()
      if (zoomRange.length > 0) {
        minZoom = Math.min(...zoomRange)
        maxZoom = Math.max(...zoomRange)
      }
    } catch (e) {
    }
    let minExposureOffset = 0
    let maxExposureOffset = 0
    let exposureOffsetStep = 0.5
    try {
      const biasRange = session.getExposureBiasRange()
      if (biasRange.length > 0) {
        minExposureOffset = biasRange[0]
        maxExposureOffset = biasRange[biasRange.length - 1]
        exposureOffsetStep = this.computeExposureBiasStep(biasRange)
      }
    } catch (e) {
    }
    const snapshot: CameraCapabilitiesSnapshot = {
      hasFlash: hasFlash,
      flashModes: flashModes,
      focusModes: focusModes,
      exposurePointSupported: this.probeMeteringPointSupported(session),
      focusPointSupported: this.probeFocusPointSupported(session),
      minZoom: minZoom,
      maxZoom: maxZoom,
      minExposureOffset: minExposureOffset,
      maxExposureOffset: maxExposureOffset,
      exposureOffsetStep: exposureOffsetStep,
    }
    return snapshot
  }

  public destroy(): void {
    this.unregisterDisplayChangeListener()
    this.previewRequested = false
    this.resetImageStreamState(true)
    this.resetControlState()
    this.previewSurfaceId = null
    this.requestPreviewSync()
    notifyCameraProxyReleased()
  }
}
