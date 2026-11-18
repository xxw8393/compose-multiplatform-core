import { RenderNode, FrameNode, NodeController, DrawContext, ShapeClip, Matrix4, Rect, Position,
  FrameCallback, RoundRect } from '@kit.ArkUI';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { displaySync } from '@kit.ArkGraphics2D';
import { nativeCreateRootNode, nativeOHRenderNodeDraw, nativeOHRenderNotifyRedraw } from 'libentry.so';
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so';

class RenderFrameCallback extends FrameCallback {
  private nodeControl: CanvasNodeController;
  constructor(control: CanvasNodeController) {
    super()
    this.nodeControl = control;
  }

  onFrame(frameTimeNanos: number) {
    this.nodeControl.nodeIsDrawing = false;
  }
  onIdle(timeLeftInNano: number): void {

  }
}

export class CanvasNodeController extends NodeController {
  private rootNode: FrameNode | null = null;
  private canvasNode: CanvasRenderNode | null = null;
  public context: UIContext
  public nodeIsDrawing: boolean = false;
  private frameRate: displaySync.DisplaySync;
  private nodeSize: SizeResult = {
    width: 0,
    height: 0
  };
  public hasCreated: boolean = false;

  constructor(uiContext: UIContext) {
    super();
    this.context = uiContext;
    this.context.getUIObserver().on("willDraw", () => {
      this.notifyRedraw()
    }) // The correct pose should be to connect the invalidate of renderNode to the logic that needs
       // to be redrawn in compose. Here is only an example.
    this.frameRate = displaySync.create();
    this.frameRate.setExpectedFrameRateRange({expected: 120, min: 0, max: 120});
    hilog.info(0x0000, 'testTag', `ArkUIRootView constructor`);
  }

  makeNode(uiContext: UIContext): FrameNode | null {
    this.rootNode = new FrameNode(uiContext)
    const rootRenderNode = this.rootNode.getRenderNode();
    if (rootRenderNode !== null) {
      // this.canvasNode.size = {width: 300, height: 300};
      // if (!this.canvasNode) {
      this.canvasNode = nativeCreateRootNode() as CanvasRenderNode;
      // }
      rootRenderNode.appendChild(this.canvasNode);
      hilog.info(0x0000, 'testTag', `rootNode id: ${this.rootNode.getId()}`);
      hilog.info(0x0000, 'testTag', `add root node ${this.canvasNode}}`);
    }
    return this.rootNode
  }

  notifyRedraw() {
    // this.canvasNode?.notifyRedraw();
    // this.canvasNode.invalidate();
    if (!this.nodeIsDrawing) {
      this.nodeIsDrawing = true;
      this.canvasNode?.notifyRedraw();
      this.context.postFrameCallback(new RenderFrameCallback(this));
    }
  }

  onTouchEvent(event: TouchEvent): void {
    // let x: number = 0;
    // let y: number = 0;
    // let id: number = 0;
    // let changedTouchLen = event.changedTouches.length;
    // for (let i = 0; i < changedTouchLen; i++) {
    //   x = vp2px(event.changedTouches[i].x);
    //   y = vp2px(event.changedTouches[i].y);
    //   id = event.changedTouches[i].id;
    //   let moveType: number = 0;
    //   if (event.changedTouches[i].type == TouchType.Move) {
    //     moveType = 1;
    //   } else if (event.changedTouches[i].type == TouchType.Down) {
    //     this.frameRate.start();
    //     moveType = 0;
    //   } else if (event.changedTouches[i].type == TouchType.Up) {
    //     this.frameRate.stop();
    //     moveType = 2;
    //   } else {
    //     moveType = 3;
    //   }
    // }
    // this.ArkUIViewController?.dispatchTouchEvent(event, true)
    this.notifyRedraw();
  }

  onResize(size: SizeResult): void {
    this.nodeSize = size;
    if (this.canvasNode) {
      this.canvasNode.size = size;
    }
    hilog.info(0x0000, 'testTag', `size change(${size.width} ${size.height})`);
    hilog.info(0x0000, 'testTag', `rootNode id: ${this.rootNode?.getId()}`);
    this.notifyRedraw();
  }

  dispose(): void {
    // The following do not actually call and do not affect the release of the node
    this.canvasNode?.clearChildren()
    this.canvasNode?.dispose()
    this.canvasNode = null
  }
}

export class CanvasRenderNode extends RenderNode {
  draw(context: DrawContext) {
    hilog.info(0x0000, 'testTag', `onDraw ${vp2px(this.size.width)} ${vp2px(this.size.height)}`);
    nativeOHRenderNodeDraw(context, this);

    // if (context.size.width == 0 || context.size.height == 0) {
    //   return;
    // }
    // nativeCanvas.nativeOnDraw(0, context, vp2px(context.size.width), vp2px(context.size.height));
    // hilog.info(0x0000, 'testTag', 'onDraw');
    // setTimeout(() => {
    //   console.info('delay 2ms');
    //   this.invalidate();
    // }, 2);
  }

  invalidate() {
    hilog.info(0x0000, 'testTag', `node invalidate ${vp2px(this.position.x)} ${vp2px(this.position.y)} ${vp2px(this.frame.width)} ${vp2px(this.frame.height)}`);
    super.invalidate();
  }

  notifyRedraw() {
    nativeOHRenderNotifyRedraw(this);
  }
}

export class NodeStatusModify {
  private opArray: Int32Array | null = null;
  private opIndex: number = 0;
  private numberArray: Float32Array | null = null;
  private numberIndex: number = 0;
  private svgStrArray: string[] | null = null;
  private svgStrIndex: number = 0;
  private nodeArray: CanvasRenderNode[] | null[] = [];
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
          bottomLeft: { x: this.numberArray[this.numberIndex++], y: this.numberArray[this.numberIndex++] },
          bottomRight: { x: this.numberArray[this.numberIndex++], y: this.numberArray[this.numberIndex++] }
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
            // @TODO: The "setCommandPath" interface cannot set the fillType of path.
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
          default:
            hilog.info(0x0000, 'CanvasPage', `invaild op: ${op}`);
            break;
        }
      }
    }
    this.nodeArray = []
  }
}