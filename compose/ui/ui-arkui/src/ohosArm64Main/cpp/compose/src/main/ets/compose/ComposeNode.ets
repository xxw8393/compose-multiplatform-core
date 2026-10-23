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

import { RenderNode, FrameNode, NodeController, DrawContext, ShapeClip, Matrix4, Rect, Position,
  FrameCallback, RoundRect,
  BuilderNode,
  NodeContent} from '@kit.ArkUI';
import { hilog, hiTraceMeter } from '@kit.PerformanceAnalysisKit';
import { displaySync } from '@kit.ArkGraphics2D';
import { ControllerManager } from './ControllerManager';
import { ArkUIViewController, InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { ArkUIRootView } from './ArkUIRootView';
import { LTPO_DIAGNOSTICS_ENABLED as LTPO_DIAGNOSTICS_BUILD_ENABLED } from './LtpoDiagnosticsConfig';

interface ComposeRenderNode {
  dispose(): void

  reSize(size: SizeResult): void

  /** Optional draw invalidate; default no-op for CAPI / non-Js nodes. */
  invalidateDraw(): void
}

class RenderFrameCallback extends FrameCallback {
  renderNodeUIView :InternalArkUIViewController | null = null

  onFrame(frameTimeNanos: number) {
    this.renderNodeUIView?.onFrame(frameTimeNanos)
  }
  onIdle(timeLeftInNano: number): void {
    this.renderNodeUIView?.onIdle(timeLeftInNano)
  }
}

enum LtpoTouchState {
  INACTIVE = 0,
  DOWN,
  UP_HOLD,
  IDLE_GRACE,
}

class LtpoVoteManager {
  private static readonly DEFAULT_FPS = 60
  private static readonly FPS_72 = 72
  private static readonly FPS_90 = 90
  private static readonly TOUCH_FPS = 120

  private touchState = LtpoTouchState.INACTIVE
  private translateFrameRate = 0
  private animateFrameRate = 0

  setTouchState(state: LtpoTouchState): void {
    this.touchState = state
  }

  setTranslateVote(frameRate: number): void {
    this.translateFrameRate = this.clampFrameRate(Math.round(frameRate))
  }

  clearTranslateVote(): void {
    this.translateFrameRate = 0
  }

  setAnimateVote(frameRate: number): void {
    this.animateFrameRate = this.clampFrameRate(Math.round(frameRate))
  }

  clearAnimateVote(): void {
    this.animateFrameRate = 0
  }

  hasTranslateVote(): boolean {
    return this.translateFrameRate > 0
  }

  hasAnimateVote(): boolean {
    return this.animateFrameRate > 0
  }

  resolveExpectedFrameRate(): number {
    if (this.touchState === LtpoTouchState.DOWN || this.touchState === LtpoTouchState.UP_HOLD) {
      return LtpoVoteManager.TOUCH_FPS
    }
    const motionFrameRate = Math.max(this.translateFrameRate, this.animateFrameRate)
    if (this.touchState === LtpoTouchState.IDLE_GRACE) {
      if (motionFrameRate > 0) {
        return motionFrameRate
      }
      return 0
    }
    if (motionFrameRate > 0) {
      return motionFrameRate
    }
    return LtpoVoteManager.DEFAULT_FPS
  }

  getTranslateFrameRate(): number {
    return this.translateFrameRate
  }

  getAnimateFrameRate(): number {
    return this.animateFrameRate
  }

  resolveTranslateFrameRate(velocityPxPerSecond: number, densityScale: number): number {
    if (velocityPxPerSecond <= 0) {
      return 0
    }
    const velocityMmPerSecond = this.resolveTranslateVelocityMmPerSecond(
      velocityPxPerSecond,
      densityScale
    )
    if (velocityMmPerSecond > 800) {
      return LtpoVoteManager.FPS_90
    }
    if (velocityMmPerSecond > 77) {
      return LtpoVoteManager.TOUCH_FPS
    }
    if (velocityMmPerSecond > 46) {
      return LtpoVoteManager.FPS_90
    }
    if (velocityMmPerSecond > 10) {
      return LtpoVoteManager.FPS_72
    }
    return LtpoVoteManager.DEFAULT_FPS
  }

  resolveTranslateVelocityMmPerSecond(
    velocityPxPerSecond: number,
    densityScale: number
  ): number {
    let velocityMmPerSecond = velocityPxPerSecond
    if (densityScale > 0) {
      velocityMmPerSecond = velocityPxPerSecond / (densityScale * 160)
      velocityMmPerSecond *= 25.4
    }
    return velocityMmPerSecond
  }

  private clampFrameRate(frameRate: number): number {
    return Math.max(24, Math.min(frameRate, LtpoVoteManager.TOUCH_FPS))
  }
}

interface DisplaySyncFrameRateRange {
  expected: number;
  min: number;
  max: number;
}

export class RenderFrameManager {
  private static readonly DOMAIN = 0x0000
  private static readonly TAG = 'CMP_LTPO'
  private static readonly LTPO_DIAGNOSTICS_ENABLED = LTPO_DIAGNOSTICS_BUILD_ENABLED
  private static readonly DISPLAY_SYNC_NO_VOTING_FPS = 30
  private static readonly TRANSLATE_VOTE_TTL_MS = 160
  private static readonly ANIMATE_VOTE_TTL_MS = 160
  private static readonly TOUCH_UP_HOLD_MS = 100
  private static readonly TOUCH_IDLE_FALLBACK_MS = 3000

 	private frameCallback = new RenderFrameCallback()
 	private context: UIContext
 	private sync: displaySync.DisplaySync
 	private nodeIdSet = new Set<number>()
 	private isSyncStart = false
  private isDisposed = false
  private ltpoVoteManager = new LtpoVoteManager()
  private lastAppliedExpected = -1
  private translateVoteTimeoutId: number | undefined = undefined
  private animateVoteTimeoutId: number | undefined = undefined
  private touchUpHoldTimeoutId: number | undefined = undefined
  private touchIdleFallbackTimeoutId: number | undefined = undefined

  constructor(context: UIContext, sync: displaySync.DisplaySync) {
    this.context = context
    this.sync = sync
    this.applyFrameRateRangeIfNeeded()
  }
 
 	setCallbackController(UIView :InternalArkUIViewController) {
 	  this.frameCallback.renderNodeUIView = UIView
 	  // First-frame kick (postFrameCallback) is fusion-specific behavior — see
 	  // FusionRenderFrameManager.setCallbackController override in fusionRenderer/ComposeNode.ets.
 	  // Skia self-rendering does not use this code path (skiarender/Compose.ets has its own pump).
 	}
 	 
 	postFrameCallback() {
    if (this.isDisposed) {
 	    return
 	  }
    this.applyFrameRateRangeIfNeeded()
 	  this.context.postFrameCallback(this.frameCallback)
 	}
 	 
	enableFrameCallback(id: number) {
	  if (this.isDisposed) {
	    return
	  }
	  this.nodeIdSet.add(id)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'enableFrameCallback id=%{public}d size=%{public}d', id, this.nodeIdSet.size)
    }
	  this.applyFrameRateRangeIfNeeded()
	  if (!this.isSyncStart) {
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'sync.start from enableFrameCallback id=%{public}d', id)
      }
	    this.sync.start()
	    this.isSyncStart = true
	  }
	}
 
	disableFrameCallback(id: number) {
	  if (this.isDisposed) {
	    return
	  }
	  this.nodeIdSet.delete(id)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'disableFrameCallback id=%{public}d size=%{public}d', id, this.nodeIdSet.size)
    }
	  if (this.isSyncStart && this.nodeIdSet.size == 0) {
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'sync.stop from disableFrameCallback id=%{public}d', id)
      }
	    this.sync.stop()
	    this.isSyncStart = false
	  }
	}

  voteTouchActive(active: boolean) {
    if (this.isDisposed) {
      return
    }
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      const traceName = `CMP_LTPO:touchVote:active=${active}`
      hiTraceMeter.startTrace(traceName, 1)
      try {
        this.updateTouchState(active)
        this.applyFrameRateRangeIfNeeded()
      } finally {
        hiTraceMeter.finishTrace(traceName, 1)
      }
    } else {
      this.updateTouchState(active)
      this.applyFrameRateRangeIfNeeded()
    }
  }

  voteTranslateVelocity(pxPerSecond: number, densityScale: number) {
    if (this.isDisposed) {
      return
    }
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      const traceName = `CMP_LTPO:translateVote:px=${Math.round(pxPerSecond)}`
      hiTraceMeter.startTrace(traceName, 1)
      try {
        this.applyTranslateVelocityVote(pxPerSecond, densityScale)
      } finally {
        hiTraceMeter.finishTrace(traceName, 1)
      }
    } else {
      this.applyTranslateVelocityVote(pxPerSecond, densityScale)
    }
  }

  private applyTranslateVelocityVote(pxPerSecond: number, densityScale: number) {
    const velocityMmPerSecond = this.ltpoVoteManager.resolveTranslateVelocityMmPerSecond(
      pxPerSecond,
      densityScale
    )
    const translateFrameRate = this.ltpoVoteManager.resolveTranslateFrameRate(
      pxPerSecond,
      densityScale
    )
    if (translateFrameRate <= 0) {
      return
    }
    this.ltpoVoteManager.setTranslateVote(translateFrameRate)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(
        RenderFrameManager.DOMAIN,
        RenderFrameManager.TAG,
        'translate vote velocityPxPerSecond=%{public}s velocityMmPerSecond=%{public}s densityScale=%{public}s expected=%{public}d',
        pxPerSecond.toString(),
        velocityMmPerSecond.toString(),
        densityScale.toString(),
        translateFrameRate
      )
    }
    this.scheduleTranslateVoteReset()
    this.applyFrameRateRangeIfNeeded()
  }

  voteAnimateFrameRate(frameRate: number) {
    if (this.isDisposed) {
      return
    }
    const sanitizedFrameRate = Math.round(frameRate)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      const traceName = `CMP_LTPO:animateVote:fps=${sanitizedFrameRate}`
      hiTraceMeter.startTrace(traceName, 1)
      try {
        this.applyAnimateFrameRateVote(sanitizedFrameRate)
      } finally {
        hiTraceMeter.finishTrace(traceName, 1)
      }
    } else {
      this.applyAnimateFrameRateVote(sanitizedFrameRate)
    }
  }

  private applyAnimateFrameRateVote(sanitizedFrameRate: number) {
      if (sanitizedFrameRate <= 0) {
        this.ltpoVoteManager.clearAnimateVote()
        this.clearAnimateVoteReset()
        if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
          hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'animate vote clear')
        }
        this.applyFrameRateRangeIfNeeded()
        return
      }
      this.ltpoVoteManager.setAnimateVote(sanitizedFrameRate)
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'animate vote expected=%{public}d translate=%{public}d',
          sanitizedFrameRate,
          this.ltpoVoteManager.getTranslateFrameRate()
        )
      }
      this.scheduleAnimateVoteReset()
      this.applyFrameRateRangeIfNeeded()
  }
 
 	onDispose() {
 	  if (this.isDisposed) {
 	    return
 	  }
 	  this.isDisposed = true
 	  this.frameCallback.renderNodeUIView = null
 	  if (this.isSyncStart) {
 	    this.sync.stop()
 	    this.isSyncStart = false
 	  }
    this.clearTranslateVoteReset()
    this.clearAnimateVoteReset()
    this.clearTouchTimeouts()
 	  this.nodeIdSet.clear()
  }

  private applyFrameRateRangeIfNeeded() {
    const expected = this.ltpoVoteManager.resolveExpectedFrameRate()
    if (expected === this.lastAppliedExpected) {
      return
    }
    const appliedExpected =
      expected === 0 ? RenderFrameManager.DISPLAY_SYNC_NO_VOTING_FPS : expected
    const range: DisplaySyncFrameRateRange =
      { expected: appliedExpected, min: 0, max: 120 }
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      const traceName = `CMP_LTPO:applyRange:expected=${expected}:applied=${appliedExpected}`
      hiTraceMeter.startTrace(traceName, 1)
      try {
        this.applyFrameRateRange(expected, appliedExpected, range)
      } finally {
        hiTraceMeter.finishTrace(traceName, 1)
      }
    } else {
      this.applyFrameRateRange(expected, appliedExpected, range)
    }
  }

  private applyFrameRateRange(
    expected: number,
    appliedExpected: number,
    range: DisplaySyncFrameRateRange
  ) {
    try {
      this.sync.setExpectedFrameRateRange(range)
      this.sync.start()
      this.isSyncStart = true
      this.lastAppliedExpected = expected
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'apply range expected=%{public}d appliedExpected=%{public}d min=%{public}d max=%{public}d nodeSize=%{public}d isSyncStart=%{public}s translate=%{public}d animate=%{public}d',
          expected,
          appliedExpected,
          range.min,
          range.max,
          this.nodeIdSet.size,
          this.isSyncStart.toString(),
          this.ltpoVoteManager.getTranslateFrameRate(),
          this.ltpoVoteManager.getAnimateFrameRate()
        )
      }
    } catch (error) {
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.error(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'setExpectedFrameRateRange failed expected=%{public}d appliedExpected=%{public}d error=%{public}s',
          expected,
          appliedExpected,
          JSON.stringify(error)
        )
      }
    }
  }

  private updateTouchState(active: boolean) {
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(
        RenderFrameManager.DOMAIN,
        RenderFrameManager.TAG,
        'touch vote active=%{public}s nodeSize=%{public}d lastAppliedExpected=%{public}d',
        active.toString(),
        this.nodeIdSet.size,
        this.lastAppliedExpected
      )
    }
    if (active) {
      this.clearTouchTimeouts()
      this.ltpoVoteManager.setTouchState(LtpoTouchState.DOWN)
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'touch state -> DOWN')
      }
      return
    }

    this.clearTouchTimeouts()
    this.ltpoVoteManager.setTouchState(LtpoTouchState.UP_HOLD)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(
        RenderFrameManager.DOMAIN,
        RenderFrameManager.TAG,
        'touch state -> UP_HOLD for %{public}d ms',
        RenderFrameManager.TOUCH_UP_HOLD_MS
      )
    }

    this.touchUpHoldTimeoutId = setTimeout(() => {
      this.touchUpHoldTimeoutId = undefined
      if (this.isDisposed) {
        return
      }
      this.ltpoVoteManager.setTouchState(LtpoTouchState.IDLE_GRACE)
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'touch state -> IDLE_GRACE'
        )
      }
      this.applyFrameRateRangeIfNeeded()
    }, RenderFrameManager.TOUCH_UP_HOLD_MS)

    this.touchIdleFallbackTimeoutId = setTimeout(() => {
      this.touchIdleFallbackTimeoutId = undefined
      if (this.isDisposed) {
        return
      }
      this.ltpoVoteManager.setTouchState(LtpoTouchState.INACTIVE)
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'touch idle timeout reached, fallback after %{public}d ms',
          RenderFrameManager.TOUCH_IDLE_FALLBACK_MS
        )
      }
      this.applyFrameRateRangeIfNeeded()
    }, RenderFrameManager.TOUCH_IDLE_FALLBACK_MS)
  }

  private clearTouchTimeouts() {
    if (this.touchUpHoldTimeoutId !== undefined) {
      clearTimeout(this.touchUpHoldTimeoutId)
      this.touchUpHoldTimeoutId = undefined
    }
    if (this.touchIdleFallbackTimeoutId !== undefined) {
      clearTimeout(this.touchIdleFallbackTimeoutId)
      this.touchIdleFallbackTimeoutId = undefined
    }
  }

  private scheduleTranslateVoteReset() {
    this.clearTranslateVoteReset()
    this.translateVoteTimeoutId = setTimeout(() => {
      this.translateVoteTimeoutId = undefined
      this.ltpoVoteManager.clearTranslateVote()
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'translate vote expired')
      }
      this.applyFrameRateRangeIfNeeded()
    }, RenderFrameManager.TRANSLATE_VOTE_TTL_MS)
  }

  private clearTranslateVoteReset() {
    if (this.translateVoteTimeoutId !== undefined) {
      clearTimeout(this.translateVoteTimeoutId)
      this.translateVoteTimeoutId = undefined
    }
  }

  private scheduleAnimateVoteReset() {
    this.clearAnimateVoteReset()
    this.animateVoteTimeoutId = setTimeout(() => {
      this.animateVoteTimeoutId = undefined
      this.ltpoVoteManager.clearAnimateVote()
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'animate vote expired')
      }
      this.applyFrameRateRangeIfNeeded()
    }, RenderFrameManager.ANIMATE_VOTE_TTL_MS)
  }

  private clearAnimateVoteReset() {
    if (this.animateVoteTimeoutId !== undefined) {
      clearTimeout(this.animateVoteTimeoutId)
      this.animateVoteTimeoutId = undefined
    }
  }
}

@Builder
export function ContentBuilder(rootSlot: NodeContent) {
  Stack() {
    ContentSlot(rootSlot)
  }
  .height('auto')
  .width('auto')
}

export class ComposeNodeController extends NodeController {
 	private controller: InternalArkUIViewController | null = null
 	private rootNode: FrameNode | null = null;
 	private composeNode: ComposeRenderNode | null = null;
  private enableCApi: boolean = false
  private rootContent: NodeContent | null = null
  private nodeBuilder: BuilderNode<[NodeContent]> | null = null
  private frameMgr: RenderFrameManager | null = null
  hasUsed: boolean = false
  touchableRootView: ArkUIRootView | null = null
  foreRootView: ArkUIRootView | null = null
  backRootView: ArkUIRootView | null = null

  constructor(
    frameMgr: RenderFrameManager | null = null,
    enableCApi: boolean = false,
    rootContent: NodeContent | null = null,
    controller: InternalArkUIViewController | null = null
  ) {
    super();
    this.frameMgr = frameMgr
    this.enableCApi = enableCApi
    this.rootContent = rootContent
    this.controller = controller
  }

  makeNode(uiContext: UIContext): FrameNode | null {
    if (this.enableCApi && this.rootContent !== null) {
      this.nodeBuilder = new BuilderNode(uiContext)
      this.nodeBuilder.build(wrapBuilder(ContentBuilder), this.rootContent)
      this.composeNode = new ComposeCRenderNode(this.controller as InternalArkUIViewController)
      const rootFrameNode = this.nodeBuilder.getFrameNode()
      if (rootFrameNode !== null) {
        this.controller?.setFusionRendererRootNode(rootFrameNode, uiContext)
        // Prefer ArkTS FrameNode as ExportTree Bind owner (higher priority than RenderNode handle).
        this.controller?.setAccessibilityFrameNode(rootFrameNode)
        this.controller?.sendMessage('compose.ui:Accessibility.ownerFrameNodeReady', '')
      }
      return rootFrameNode
    }
    this.rootNode = new FrameNode(uiContext)
    this.controller?.setFusionRendererRootNode(this.rootNode, uiContext)
    const rootRenderNode = this.rootNode.getRenderNode();
    if (rootRenderNode !== null) {
      this.composeNode = new ComposeJsRenderNode(this.controller as InternalArkUIViewController)
      rootRenderNode.appendChild(this.composeNode as ComposeJsRenderNode);
    }
    this.controller?.setAccessibilityFrameNode(this.rootNode)
    this.controller?.sendMessage('compose.ui:Accessibility.ownerFrameNodeReady', '')
    return this.rootNode
  }

  setController(controller: InternalArkUIViewController) {
 	  this.controller = controller
 	}
 
 	reSize(size: SizeResult) {
 	  this.composeNode?.reSize(size)
 	}

 	invalidateDraw() {
 	  this.composeNode?.invalidateDraw()
 	}

  aboutToDisappear() {
    // NodeContainer may detach and reattach without calling makeNode again. Final cleanup is
    // owned by FusionRendererCompose.aboutToDisappear() or DisposePreCompose().
  }

  getFrameMgr(): RenderFrameManager | null {
    return this.frameMgr
  }

  getController(): ArkUIViewController | null {
    return this.controller
  }

  getRootContent(): NodeContent | null {
    return this.rootContent
  }

 	onDestroy() {
 	  if (this.composeNode) {
      if (this.composeNode instanceof  ComposeJsRenderNode) {
        this.composeNode.clearChildren()
        this.rootNode?.getRenderNode()?.clearChildren()
        this.rootNode?.clearChildren()
      }
 	    this.composeNode.dispose()
 	    this.composeNode = null
 	  }
	  this.nodeBuilder?.dispose()
	  this.nodeBuilder = null
	  this.rootNode = null
	  // NodeContent may be supplied by the host. Drop the reference without disposing external ownership.
	  this.rootContent = null
	  this.controller = null
	  this.frameMgr = null
 	}
}

export class ComposeCRenderNode implements ComposeRenderNode {
  private renderNodeUIView: InternalArkUIViewController | null
  constructor(renderNodeUIView: InternalArkUIViewController) {
    this.renderNodeUIView = renderNodeUIView
  }
  dispose(): void {
    if (this.renderNodeUIView) {
      this.renderNodeUIView = null
    }
  }

  reSize(size: SizeResult): void {
    this.renderNodeUIView?.onSurfaceChanged(size.width, size.height)
  }

  invalidateDraw(): void {}
}

export class ComposeJsRenderNode extends RenderNode implements ComposeRenderNode {
 	private renderNodeUIView: InternalArkUIViewController | null
 	private child: ComposeChildRenderNode
 
 	constructor(renderNodeUIView: InternalArkUIViewController) {
 	  super()
 	  this.renderNodeUIView = renderNodeUIView
    const jsNode = this.renderNodeUIView?.getJsNode() as ComposeChildRenderNode | null | undefined

    if (!jsNode) {
      const errorMsg = '[ComposeJsRenderNode] getJsNode() returned null'
      hilog.error(0x0000, 'CanvasPage', errorMsg)
      throw new Error(errorMsg)
    }

    this.child = jsNode
    this.child.renderNodeUIView = this.renderNodeUIView
    this.appendChild(this.child)
 	}
 
 	reSize(size: SizeResult) {
 	  if (this.renderNodeUIView == null) {
 	    return
 	  }
 	  // Kotlin layout / OHRender draw in px; ArkUI RenderNode.size is in vp (see SkiaRenderCompose).
 	  this.renderNodeUIView?.onSurfaceChanged(size.width, size.height)
 	  this.resetSize({
 	    width: px2vp(size.width),
 	    height: px2vp(size.height),
 	  })
 	}

 	invalidateDraw() {
 	  this.invalidate()
 	  this.child.invalidate()
 	}
 
 	resetSize(size: SizeResult) {
 	  this.size = size
 	  this.child.size = size
 	}
 
 	dispose() {
 	  super.dispose()
 	  if (this.renderNodeUIView) {
 	    this.child.renderNodeUIView = null
 	    this.renderNodeUIView = null
 	  }
 	}
}

export class ComposeChildRenderNode extends RenderNode {
 	renderNodeUIView: InternalArkUIViewController | null  = null

  draw(context: DrawContext) {
   if (this.renderNodeUIView != null) {
	    this.renderNodeUIView.draw(context)
	  } else {
      ControllerManager.getInstance().JsNodeDraw(context, this)
	  }
 }
}

// Native RenderNode blur config for the fusion ArkTS path. content/background/foreground
// blur all take a { radius } value. These properties are @since API 26 and absent from the
// compile SDK, so they are set dynamically via Reflect (see doModify cases 15/16/17).
class BlurConfig {
  radius: number;
  constructor(radius: number) {
    this.radius = radius;
  }
}

export class NodeStatusModify {
  private opArray: Int32Array | null = null;
  private opIndex: number = 0;
  private numberArray: Float32Array | null = null;
  private numberIndex: number = 0;
  private svgStrArray: string[] | null = null;
  private svgStrIndex: number = 0;
  private nodeArray: ComposeChildRenderNode[] | null[] = [];
  private nodeIndex: number = 0;
  private shape = new ShapeClip();

  getNextFloat(): number {
    if (this.numberArray == null) {
      return 0.0;
    } else {
      return this.numberArray[this.numberIndex++];
    }
  }

  getNextSize(): Size {
    if (this.numberArray == null) {
      return {width: 0, height: 0};
    } else {
      return {
        width: this.numberArray[this.numberIndex++],
        height: this.numberArray[this.numberIndex++]
      }
    }
  }

  getNextPosition(): Position {
    if (this.numberArray == null) {
      return {x: 0, y: 0};
    } else {
      return {
        x: this.numberArray[this.numberIndex++],
        y: this.numberArray[this.numberIndex++]
      }
    }
  }

  getNextRect(): Rect {
    if (this.numberArray == null) {
      return {left: 0, top: 0, right:0, bottom: 0};
    } else {
      return {
        left: this.numberArray[this.numberIndex++],
        top: this.numberArray[this.numberIndex++],
        right: this.numberArray[this.numberIndex++],
        bottom: this.numberArray[this.numberIndex++]
      }
    }
  }

  getNextRoundRect(): RoundRect {
    if (this.numberArray == null) {
      return {
        rect: { left: 0, top: 0, right: 0, bottom: 0 },
        corners: {
          topLeft: { x: 0, y: 0 },
          topRight: { x: 0, y: 0 },
          bottomLeft: { x: 0, y: 0 },
          bottomRight: { x: 0, y: 0 }
        }
      };
    } else {
      return {
        rect: {
          left: this.numberArray[this.numberIndex++],
          top: this.numberArray[this.numberIndex++],
          right: this.numberArray[this.numberIndex++],
          bottom: this.numberArray[this.numberIndex++]
        },
        corners: {
          topLeft: { x: this.numberArray[this.numberIndex++], y: this.numberArray[this.numberIndex++] },
          topRight: { x: this.numberArray[this.numberIndex++], y: this.numberArray[this.numberIndex++] },
          bottomRight: { x: this.numberArray[this.numberIndex++], y: this.numberArray[this.numberIndex++] },
          bottomLeft: { x: this.numberArray[this.numberIndex++], y: this.numberArray[this.numberIndex++] }
        }
      }
    }
  }

  getNextMatrix(): Matrix4 {
    if (this.numberArray == null) {
      return [
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        0, 0, 0, 1
      ]
    }
    return [
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++],
      this.numberArray[this.numberIndex++]
    ]
  }

  getNextCommandPath(): string {
    if (this.svgStrArray == null) {
      return "";
    }
    return this.svgStrArray[this.svgStrIndex++];
  }

  // Sets a native RenderNode blur property (content/background/foreground); radius <= 0 clears it.
  // The property is @since API 26 and absent from the compile SDK, so it is set via Reflect.
  setNativeBlur(node: ComposeChildRenderNode, propName: string, radius: number): void {
    try {
      Reflect.set(node as Object, propName, radius > 0 ? new BlurConfig(radius) : undefined);
      hilog.info(0x0000, 'ComposeBlur', `ArkTS ${propName} set radius=${radius}`);
    } catch (e) {
      hilog.error(0x0000, 'ComposeBlur', `ArkTS ${propName} failed: ${e}`);
    }
  }

  doModify() {
    this.opIndex = 0;
    this.numberIndex = 0;
    this.nodeIndex = 0;
    this.svgStrIndex = 0;
    if (this.opArray != null) {

      for(this.opIndex = 0; this.opIndex < this.opArray.length; this.opIndex++) {
        const op = this.opArray[this.opIndex];
        const node = this.nodeArray[this.nodeIndex++];
        if (node == null) {
          hilog.info(0x0000, 'CanvasPage', `invaild: null node with op: ${op}`);
          continue;
        }
        switch (op) {
          case 0:
            node.invalidate();
            break;
          case 1:
            node.removeChild(this.nodeArray[this.nodeIndex++]);
            break;
          case 2:
            node.insertChildAfter(this.nodeArray[this.nodeIndex++], this.nodeArray[this.nodeIndex++]);
            break;
          case 3:
            node.clearChildren();
            break;
          case 10:
            node.appendChild(this.nodeArray[this.nodeIndex++]);
            break;
          case 4:
            node.size = this.getNextSize();
            break;
          case 5:
            node.position = this.getNextPosition();
            break;
          case 6:
            node.transform = this.getNextMatrix();
            break;
          case 7:
            this.shape.setRectShape(this.getNextRect());
            node.shapeClip = this.shape;
            break;
          case 8:
            this.shape.setRoundRectShape(this.getNextRoundRect())
            node.shapeClip = this.shape;
            break;
          case 9:
            this.shape.setCommandPath({ commands: this.getNextCommandPath() });
            node.shapeClip = this.shape;
            break;
          case 11:
            if (!node.markNodeGroup) {
              node.markNodeGroup = true;
              hilog.info(0x0000, '[NODE GROUP]', `Mark Node Group`);
            }
            break;
          case 12:
            if (node.markNodeGroup) {
              node.markNodeGroup = false;
              hilog.info(0x0000, '[NODE GROUP]', `Unmark Node Group`);
            }
            break;
          case 13:
            node.opacity = this.getNextFloat();
            hilog.info(0x0000, 'CanvasPage', `setAlpha ${node.opacity}`);
            break;
          case 14:
            node.backgroundColor = this.getNextFloat() * 65536 + this.getNextFloat();
            break;
          // Native RenderNode blur (fusion ArkTS path). Each MUST consume exactly one float
          // (paired with RenderNodeImplTS CONTENT_BLUR/BACKGROUND_BLUR/FOREGROUND_BLUR) to keep
          // numberIndex aligned. Op values match the NodeOp enum: content=15/background=16/foreground=17.
          case 15:
            this.setNativeBlur(node, 'contentBlur', this.getNextFloat());
            break;
          case 16:
            this.setNativeBlur(node, 'backgroundBlur', this.getNextFloat());
            break;
          case 17:
            this.setNativeBlur(node, 'foregroundBlur', this.getNextFloat());
            break;
          default:
            hilog.info(0x0000, 'CanvasPage', `invaild op: ${op}`);
            break;
        }
      }
    }
    this.nodeArray = []
  }
}
