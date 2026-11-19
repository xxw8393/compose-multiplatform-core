/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { describe, it, expect } from '@ohos/hypium'
import { abilityDelegatorRegistry } from '@kit.TestKit'
import { TestEnv } from '../../../main/ets/entryability/EntryAbility'
import {
  PreCompose,
  DisposePreCompose,
  getPreComposedEntry,
  ArkUIViewController,
  // LifecycleLimitHandle
} from '@cpf-kmp-cmp/compose'

interface PreComposeSize { width: number; height: number }

// Minimal stand-in for an ArkUIViewController. PreCompose internally casts this to
// InternalArkUIViewController and calls getRenderBackendId/getId/init*/onSurfaceChanged.
// All init/lifecycle hooks are no-ops so the PreCompose main path can run to completion
// (preControllerMap.set) without a real Compose runtime, exercising every branch.
class FakePreComposeController {
  private readonly backendId: number
  private readonly uuid: string
  onSurfaceDestroyedCalled: boolean = false

  constructor(backendId: number, uuid: string) {
    this.backendId = backendId
    this.uuid = uuid
  }

  // ArkUIViewController
  onPageShow(): void {}
  onPageHide(): void {}
  // acquireLifecycleLimit(maxState: 2 | 3): LifecycleLimitHandle {
  //   return { dispose: () => {} }
  // }
  onSurfaceShow(): void {}
  onSurfaceHide(): void {}
  onBackPress(): boolean { return false }
  setParentScrollBridge(scroller: Object): void {}
  setNestedScrollInterop(interop: Object | undefined): void {}
  consumeOuterScroll(offsetVp: number, sourceInt: number): number { return 0 }

  // InternalArkUIViewController
  getId(): string { return this.uuid }
  getRenderBackendId(): number { return this.backendId }
  getRenderBackend(): string { return this.backendId === 1 ? 'fusion-renderer' : 'skia' }
  init(id: string, back: Object, fore: Object, touch: Object): void {}
  initContext(context: Object): void {}
  initUIContext(uiContext: Object): void {}
  initMessenger(messenger: Object): void {}
  registerLocaleAndStringProvider(provider: Object): void {}
  sendMessage(type: string, message: string): string | null { return null }
  findNodeIdAt(x: number, y: number): number { return -1 }
  aboutToAppear(): void {}
  aboutToDisappear(): void {}
  onConfigurationUpdate(): void {}
  dispatchTouchEvent(touchEvent: Object, ignoreInteropView: boolean): boolean { return false }
  dispatchComposeMouseEvent(mouseEvent: Object): boolean { return false }
  dispatchComposePinchEvent(pinchEvent: Object): boolean { return false }
  dispatchComposeKeyEvent(keyCode: number, nativeAction: number, modifierKeyStates: number): boolean { return false }
  onKeyboardShow(keyboardHeight: number): void {}
  onKeyboardHide(): void {}
  requestSyncRefresh(): number { return 0 }
  cancelSyncRefresh(refreshId: number): void {}
  onSurfaceCreated(width: number, height: number): void {}
  onSurfaceChanged(width: number, height: number): void {}
  onSurfaceDestroyed(): void { this.onSurfaceDestroyedCalled = true }
  setAccessibilityFrameNode(frameNode: Object): boolean { return true }
  onFrame(timeStamp: number): void {}
  onIdle(timeLeft: number): void {}
  draw(canvas: Object): void {}
  getJsNode(): Object | null { return null }
  JsNodeDraw(canvas: Object, node: Object): void {}
  initRenderNodeContext(nodeConstructor: Object, statusModifyConstructor: Object, ratio: number, fixed: boolean): void {}
  initFusionRendererNode(enableCApi: boolean, rootContent: Object, frameMgr: Object, isPreCompose?: boolean): void {}
  initLtpoFrameRateController(frameMgr: Object): void {}
}

// Fake UIContext: PreCompose's new signature internally calls uiContext.getHostContext()
// (for the controller's initContext, a no-op on the fake) and, via FusionRenderFrameManager
// .setCallbackController -> postFrameCallback, calls uiContext.postFrameCallback. Both are
// no-ops here so the main path runs without a live ability window (Hypium has no ability).
class FakeUIC {
  getHostContext(): Context {
    return abilityDelegatorRegistry.getAbilityDelegator().getAppContext()
  }
  postFrameCallback(callback: (timeStamp: number) => void): void {}
}

function fakeUIC(): UIContext {
  if (TestEnv.uiContext === null) {
    throw new Error('TestEnv.uiContext not ready (OpenHarmonyTestRunner must start EntryAbility first)')
  }
  return TestEnv.uiContext
}

export default function preComposeTestSuite() {
  describe('PreComposeTests', () => {
    // 1. getPreComposedEntry: map no entry → null
    it('getPreComposedEntry_notExists_returnsNull', 0, () => {
      const entry = getPreComposedEntry('definitely-nonexistent-uuid')
      expect(entry).assertNull()
    })

    // 2. PreCompose: non-fusion → early departure return empty string(Do not trigger the main process)
    it('PreCompose_nonFusion_returnsEmptyString', 0, () => {
      const ctrl = new FakePreComposeController(0, 'uuid-pc-early')
      const result = PreCompose(
        fakeUIC(), ctrl as ArkUIViewController,
        { width: 100, height: 100 } as PreComposeSize
      )
      expect(result).assertEqual('')
      expect(getPreComposedEntry('uuid-pc-early')).assertNull()
    })

    // 5. PreCompose: First time → return uuid and deposit map
    it('PreCompose_firstTime_returnsUuidAndStores', 0, () => {
      const uuid = 'uuid-pc-first'
      DisposePreCompose(uuid)
      const ctrl = new FakePreComposeController(1, uuid)
      const result = PreCompose(
        fakeUIC(), ctrl as ArkUIViewController,
        { width: 100, height: 100 } as PreComposeSize
      )
      expect(result).assertEqual(uuid)
      expect(getPreComposedEntry(uuid) !== null).assertTrue()
      DisposePreCompose(uuid)
    })

    // 6. PreCompose: Twice the same uuid → Go else(already done),return a same uuid,Instance not rebuilt
    it('PreCompose_secondTime_alreadyDone', 0, () => {
      const uuid = 'uuid-pc-second'
      DisposePreCompose(uuid)
      const ctrl = new FakePreComposeController(1, uuid)
      const size = { width: 200, height: 300 } as PreComposeSize
      PreCompose(fakeUIC(), ctrl as ArkUIViewController, size)
      const before = getPreComposedEntry(uuid)
      const result = PreCompose(fakeUIC(), ctrl as ArkUIViewController, size)
      expect(result).assertEqual(uuid)
      const after = getPreComposedEntry(uuid)
      expect(before === after).assertTrue()
      DisposePreCompose(uuid)
    })

    // 7. PreCompose: size={0,0} → Take screenSize back branch
    it('PreCompose_zeroSize_fallsBackToScreenSize', 0, () => {
      const uuid = 'uuid-pc-zerosize'
      DisposePreCompose(uuid)
      const ctrl = new FakePreComposeController(1, uuid)
      const result = PreCompose(
        fakeUIC(), ctrl as ArkUIViewController,
        { width: 0, height: 0 } as PreComposeSize
      )
      expect(result).assertEqual(uuid)
      expect(getPreComposedEntry(uuid) !== null).assertTrue()
      DisposePreCompose(uuid)
    })

    // 8. PreCompose: size=undefined(Default)→ resolvedSize={0,0} → screenSize fallback branch
    it('PreCompose_sizeUndefined_fallsBackToScreenSize', 0, () => {
      const uuid = 'uuid-pc-sizeundef'
      DisposePreCompose(uuid)
      const ctrl = new FakePreComposeController(1, uuid)
      const result = PreCompose(fakeUIC(), ctrl as ArkUIViewController, undefined)
      expect(result).assertEqual(uuid)
      expect(getPreComposedEntry(uuid) !== null).assertTrue()
      DisposePreCompose(uuid)
    })

    // 9. PreCompose: normal size(mistake 0)→ Don't take the screenSize branch
    it('PreCompose_normalSize_skipsScreenSize', 0, () => {
      const uuid = 'uuid-pc-normalsize'
      DisposePreCompose(uuid)
      const ctrl = new FakePreComposeController(1, uuid)
      const result = PreCompose(
        fakeUIC(), ctrl as ArkUIViewController,
        { width: 1080, height: 1920 } as PreComposeSize
      )
      expect(result).assertEqual(uuid)
      expect(getPreComposedEntry(uuid) !== null).assertTrue()
      DisposePreCompose(uuid)
    })

    // 10. DisposePreCompose: Does not exist → No operation does not throw error
    it('DisposePreCompose_notExists_noop', 0, () => {
      DisposePreCompose('nonexistent-dispose-uuid')
      expect(getPreComposedEntry('nonexistent-dispose-uuid')).assertNull()
    })

    // 11. DisposePreCompose: hasUsed=false → destroy(onSurfaceDestroyed)+ delete
    it('DisposePreCompose_unused_destroysAndDeletes', 0, () => {
      const uuid = 'uuid-dispose-unused'
      DisposePreCompose(uuid)
      const ctrl = new FakePreComposeController(1, uuid)
      PreCompose(fakeUIC(), ctrl as ArkUIViewController, { width: 100, height: 100 } as PreComposeSize)
      const entry = getPreComposedEntry(uuid)
      expect(entry !== null).assertTrue()
      expect(entry?.hasUsed).assertFalse()
      DisposePreCompose(uuid)
      expect(ctrl.onSurfaceDestroyedCalled).assertTrue()
      expect(getPreComposedEntry(uuid)).assertNull()
    })

    // 12. DisposePreCompose: hasUsed=true → only delete(not destroy)
    it('DisposePreCompose_used_onlyDeletes', 0, () => {
      const uuid = 'uuid-dispose-used'
      DisposePreCompose(uuid)
      const ctrl = new FakePreComposeController(1, uuid)
      PreCompose(fakeUIC(), ctrl as ArkUIViewController, { width: 100, height: 100 } as PreComposeSize)
      const entry = getPreComposedEntry(uuid)
      expect(entry !== null).assertTrue()
      entry!.hasUsed = true
      DisposePreCompose(uuid)
      expect(ctrl.onSurfaceDestroyedCalled).assertFalse()
      expect(getPreComposedEntry(uuid)).assertNull()
    })
  })
}
