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
  RoundRect,
  BuilderNode,
  NodeContent} from '@kit.ArkUI';
import { displaySync } from '@kit.ArkGraphics2D';
import { systemDateTime } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { ControllerManager } from './ControllerManager';
import { ArkUIViewController, InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { ArkUIRootView } from './ArkUIRootView';
import { RenderFrameManager } from './RenderFrameManager';
export { RenderFrameManager } from './RenderFrameManager';

interface ComposeRenderNode {
  dispose(): void

  reSize(size: SizeResult): void

  /** Optional draw invalidate; default no-op for CAPI / non-Js nodes. */
  invalidateDraw(): void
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
      this.composeNode = new ComposeJsRenderNode(this.controller as InternalArkUIViewController, uiContext)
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
 
  constructor(renderNodeUIView: InternalArkUIViewController, uiContext?: UIContext) {
 	  super()
 	  this.renderNodeUIView = renderNodeUIView
    const jsNode = this.renderNodeUIView?.getJsNode() as ComposeChildRenderNode | null | undefined

    if (!jsNode) {
      const errorMsg = '[ComposeJsRenderNode] getJsNode() returned null'
      hilog.error(0x0000, 'CanvasPage', errorMsg)
      throw new Error(errorMsg)
    }

    this.child = jsNode
    this.child.translationUIContext = uiContext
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
    this.child.translationUIContext = undefined
 	  super.dispose()
 	  if (this.renderNodeUIView) {
 	    this.child.renderNodeUIView = null
 	    this.renderNodeUIView = null
 	  }
 	}
}

export class ComposeChildRenderNode extends RenderNode {
  translationUIContext?: UIContext
  translationEndTime?: number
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
  // MPCore checks for this property before sending op 18. Older Fusion sets the op directly.
  private animationHost: ComposeChildRenderNode | null = null;
  private animatedTransformOp: number = 18;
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

  private setTranslation(node: ComposeChildRenderNode, matrix: Matrix4, uiContext?: UIContext,
    duration?: number): void {
    if (uiContext && duration !== undefined && duration > 0) {
      node.translationEndTime = systemDateTime.getUptime(systemDateTime.TimeType.ACTIVE) + duration;
      uiContext.animateTo({ duration: duration, curve: Curve.Linear }, () => {
        node.transform = matrix;
      });
      return;
    }

    // Older Fusion sends duration 0 to stop. MPCore sends an ordinary transform.
    const endTime = node.translationEndTime;
    if (endTime !== undefined) {
      node.translationEndTime = undefined;
    }
    if (uiContext && (duration === 0 ||
      (endTime !== undefined && systemDateTime.getUptime(systemDateTime.TimeType.ACTIVE) < endTime))) {
      // ArkUI ignores a repeated target, so replace it before fixing the requested position.
      const reset = matrix.slice() as Matrix4;
      reset[12] = matrix[12] > 0 ? -1 : 1;
      reset[13] = matrix[13] > 0 ? -1 : 1;
      uiContext.animateTo({ duration: 0 }, () => { node.transform = reset; });
      uiContext.animateTo({ duration: 0 }, () => { node.transform = matrix; });
    } else {
      node.transform = matrix;
    }
  }

  doModify(legacyContext?: UIContext) {
    const uiContext = this.animationHost?.translationUIContext ?? legacyContext;
    this.animationHost = null;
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
            this.setTranslation(node, this.getNextMatrix(), uiContext);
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
          case this.animatedTransformOp: {
            const duration = this.getNextFloat() * 65536 + this.getNextFloat();
            this.setTranslation(node, this.getNextMatrix(), uiContext, duration);
            break;
          }
          default:
            hilog.info(0x0000, 'CanvasPage', `invaild op: ${op}`);
            break;
        }
      }
    }
    this.nodeArray = []
  }
}
