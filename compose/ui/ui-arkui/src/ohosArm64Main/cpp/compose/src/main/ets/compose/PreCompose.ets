import { ComposeNodeController, ComposeChildRenderNode, NodeStatusModify } from './ComposeNode';
import { ArkUIViewController, InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { NodeContent, display } from '@kit.ArkUI';
import { displaySync } from '@kit.ArkGraphics2D';
import { deviceInfo } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { ArkUIRootView } from './ArkUIRootView';
import { FusionRenderFrameManager } from '../fusionRenderer/ComposeNode';

const DOMAIN = 0x0000
const TAG = 'PreCompose'

/** Internal map — not exported in Index.d.ets. Library-internal use only (FusionRendererCompose, DisposePreCompose). */
const preControllerMap = new Map<string, ComposeNodeController>()

export { preControllerMap }

/**
 * Read-only lookup for a pre-composed entry. Callers (pages) use this instead of
 * directly accessing preControllerMap — prevents accidental mutation (delete/set/clear).
 */
export function getPreComposedEntry(composeUUID: string): ComposeNodeController | null {
  return preControllerMap.get(composeUUID) ?? null
}

const capiRenderNodeFixed: boolean = (deviceInfo.distributionOSApiVersion > 60000 ||
  (deviceInfo.distributionOSApiVersion == 60000 && deviceInfo.buildVersion >= 107));
const capiRenderNodeSupported: boolean = (deviceInfo.distributionOSApiVersion > 60000 ||
  (deviceInfo.distributionOSApiVersion == 60000 && deviceInfo.buildVersion >= 45));

export function PreCompose(
  uiContext: UIContext,
  preController: ArkUIViewController,
  size: SizeResult | undefined = undefined
): string {
  const ctrl = preController as InternalArkUIViewController
  if (ctrl.getRenderBackendId() !== 1) {
    hilog.error(DOMAIN, TAG, 'preCompose: fusion-renderer backend required, got backendId=%{public}d; skip',
      ctrl.getRenderBackendId())
    return ''
  }
  const composeUUID: string = ctrl.getId()
  if (!preControllerMap.has(composeUUID)) {
    const context = uiContext.getHostContext() as Context
    const rootContent = new NodeContent()
    const frameMgr = new FusionRenderFrameManager(uiContext, displaySync.create())
    const density = vp2px(1)
    const useCApi = capiRenderNodeSupported
    let touchableRootView = new ArkUIRootView(uiContext)
    let foreRootView = new ArkUIRootView(uiContext)
    let backRootView = new ArkUIRootView(uiContext)
    let appeared = false
    try {
      ctrl.init(composeUUID, backRootView, foreRootView, touchableRootView)
      ctrl.initContext(context)
      ctrl.initUIContext(uiContext)
      ctrl.aboutToAppear()
      appeared = true
      let resolvedSize: SizeResult = size ?? { width: 0, height: 0 }
      let preNodeController = new ComposeNodeController(frameMgr, useCApi, rootContent, ctrl)
      preNodeController.touchableRootView = touchableRootView
      preNodeController.foreRootView = foreRootView
      preNodeController.backRootView = backRootView

      ctrl.initRenderNodeContext(ComposeChildRenderNode, NodeStatusModify, density, capiRenderNodeFixed)
      ctrl.initFusionRendererNode(useCApi, rootContent, frameMgr, true)

      if (resolvedSize.width == 0 || resolvedSize.height == 0) {
        let screenSize = display.getDefaultDisplaySync()
        resolvedSize = { width: screenSize.width, height: screenSize.height }
      }
      ctrl.onSurfaceChanged(resolvedSize.width, resolvedSize.height)

      frameMgr?.setCallbackController(ctrl)
      preControllerMap.set(composeUUID, preNodeController)
    } catch (e) {
      hilog.error(DOMAIN, TAG, 'preCompose: init failed, rolling back uuid=%{public}s err=%{public}s',
        composeUUID, String(e))
      if (appeared) {
        ctrl.aboutToDisappear()
      }
      return ''
    }
  } else {
    hilog.info(DOMAIN, TAG, '%{public}s page preCompose already done', composeUUID)
  }
  return composeUUID
}

export function DisposePreCompose(composeUUID: string) {
  if (preControllerMap.has(composeUUID)) {
    let nodeController = preControllerMap.get(composeUUID)
    if (!nodeController?.hasUsed) {
      const ctrl = nodeController?.getController() as InternalArkUIViewController
      ctrl?.aboutToDisappear()
      ctrl?.onSurfaceDestroyed()
      nodeController?.getFrameMgr()?.onDispose()
      nodeController?.onDestroy()
    }
    preControllerMap.delete(composeUUID)
  }
}
