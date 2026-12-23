/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { Configuration } from '@ohos.app.ability.Configuration';
import { ArkUIViewController, InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { TextToolbarOverlay, TextToolbarParams } from '../compose/texttoolbar/TextToolbar';
import { ComposeNodeController, ComposeChildRenderNode, NodeStatusModify, RenderFrameManager } from '../compose/ComposeNode';
import { FusionRenderFrameManager } from './ComposeNode';
import { FrameNode, NodeContent } from '@kit.ArkUI';
import { deviceInfo } from '@kit.BasicServicesKit';
import { displaySync } from '@kit.ArkGraphics2D';
import { ComposeComponentHost, ComposeLifecycleMode } from '../compose/ComposeComponentHost';
import { dispatchAxisToCompose, dispatchComposeKeyFromArkTs } from '../compose/input/InputFallbackDispatcher';
import { buildComposeMouseDispatchPayload, shouldSkipTouchDispatchForCompose } from '../compose/input/MouseEventBridge';
import { common } from '@kit.AbilityKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { MediaQueryProxy } from '../compose/mediaquery/MediaQueryProxy';
import { getPreComposedEntry, preControllerMap } from '../compose/PreCompose';
import {
  resolveComposeComponentId,
} from '../compose/OhosComposeControllerIdContracts';
import { NestedScrollInterop } from '../compose/NestedScrollInterop';
import { isAccessibilityEnabledSync } from '../compose/accessibility/AccessibilityStateManager';

import { FoldDisplayHandler } from '../compose/window/FoldDisplayHandler';
import { cacheRendererBackendId } from '../compose/RendererBackendState';
// RenderNode CAPI was introduced in 6.0.0.45, fixed in 6.0.0.107.
const capiRenderNodeFixed: boolean = (deviceInfo.distributionOSApiVersion > 60000 ||
  (deviceInfo.distributionOSApiVersion == 60000 && deviceInfo.buildVersion >= 107));
const capiRenderNodeSupported: boolean = (deviceInfo.distributionOSApiVersion > 60000 ||
  (deviceInfo.distributionOSApiVersion == 60000 && deviceInfo.buildVersion >= 45));

// Mirror of Kotlin's useStackedInterop(): in fusion mode, the back/fore/touchable
// NodeContainers are only needed when CAPI RenderNode interop is unavailable
// (capiRenderNodeSupported==false) or pre-CAPI-fix devices (sdkApiVersion < 22).
// When CAPI RenderNode interop is active, ArkUIView/ArkUINativeView are composited
// via ExternalRenderNode inside the compose layer, so the stacked containers would
// only add empty hierarchy and steal hit-test events.
const stackedInteropLayout: boolean = capiRenderNodeSupported && deviceInfo.sdkApiVersion < 22;
// In fusion mode, isOHRender() is always true, so isArkTSRenderNodeInterOp() simplifies
// to !enableCApi (i.e., !capiRenderNodeSupported). Set HitTestMode.Block on the outer
// Stack so touch on the compose layer (where ArkTS RenderNodes are drawn) is dispatched
// through Compose's input pipeline instead of leaking to underlying ArkUI nodes.
const arkTsRenderNodeInterop: boolean = !capiRenderNodeSupported;

// Cross-axis nested-scroll gate: distance (px) the dominant axis must lead by before the gate
// locks the gesture to that axis until touch-up (anti-flicker near the 45° boundary). See gateAllowsInner.
const XAXIS_GATE_CONFIRM_PX: number = 8;

interface InternalUIContext {
  getFrameNodeByUniqueId(id: number): FrameNode | null;
  /** ExportTree bind owner: resolve the FrameNode after the host attaches. The API depends on the SDK. */
  getAttachedFrameNodeById?(id: string): FrameNode | null | undefined;
  getFrameNodeById?(id: string): FrameNode | null | undefined;
}

@Component
export struct FusionRendererCompose {
  public componentId: string = '';
  @Require public controller: ArkUIViewController | undefined = undefined;
  public composeUUID: string = '';
  public onBackPressed: (() => boolean) | undefined;
  public nestedScroll: NestedScrollInterop | undefined = undefined;
  public lifecycleMode: ComposeLifecycleMode = ComposeLifecycleMode.RouterPageAuto;
  @Prop private bgColor: string | undefined = undefined;
  @Prop @Watch('onRotationParticipantChanged') public rotationParticipant: boolean = true;
  // FusionRenderer resources — auto-created by framework if not provided (unified API path)
  public frameMgr: RenderFrameManager | undefined = undefined;
  public rootContent: NodeContent | null = null;
  private composeNodeController: ComposeNodeController | null = null;
  /** Last NodeContainer area in vp; used to recompute px size when display density changes. */
  private lastAreaWidthVp: number = 0;
  private lastAreaHeightVp: number = 0;
  /** Last physical surface size in px from [onAreaChange]; kept on density-only updates. */
  private lastAreaWidthPx: number = 0;
  private lastAreaHeightPx: number = 0;

  private applySurfaceSizeFromArea(widthVp: number, heightVp: number): void {
    this.lastAreaWidthVp = widthVp;
    this.lastAreaHeightVp = heightVp;
    const widthPx = vp2px(widthVp);
    const heightPx = vp2px(heightVp);
    this.lastAreaWidthPx = widthPx;
    this.lastAreaHeightPx = heightPx;
    this.composeNodeController?.reSize({ width: widthPx, height: heightPx });
  }

  private readonly syncFusionDensity = (): void => {
    if (this.lastAreaWidthPx <= 0 || this.lastAreaHeightPx <= 0) {
      return;
    }
    const pixelRatio = vp2px(1.0);
    const widthPx = this.lastAreaWidthPx;
    const heightPx = this.lastAreaHeightPx;
    // Mirror SkiaRenderCompose.syncSkiaClipSize: refresh vp from cached px under the new ratio.
    this.lastAreaWidthVp = px2vp(widthPx);
    this.lastAreaHeightVp = px2vp(heightPx);
    hilog.info(0x0000, 'FusionRendererCompose',
      `syncFusionDensity[v2]: ratio=${pixelRatio} vp=${this.lastAreaWidthVp}x${this.lastAreaHeightVp} px=${widthPx}x${heightPx}`);
    this.requireController().initRenderNodeContext(ComposeChildRenderNode, NodeStatusModify, pixelRatio, capiRenderNodeFixed);
    this.composeNodeController?.reSize({ width: widthPx, height: heightPx });
    // vp size may stay constant while px/density changes; force a fresh draw at the new resolution.
    this.composeNodeController?.invalidateDraw();
    this.requireController().requestSyncRefresh();
  };
  // @State must remain in the struct: drives TextToolbarOverlay in build()
  @State private textToolbarParams: TextToolbarParams = new TextToolbarParams();
  // Shared infrastructure: node slots, lifecycle, keyboard, drag, screen-change, etc.
  private host = new ComposeComponentHost();
  private mediaQueryProxy: MediaQueryProxy | null = null;
  private foldDisplayHandler: FoldDisplayHandler | null = null;
  private hostInitialized: boolean = false;
  /** Whether the ExportTree bind owner FrameNode has been written into g_nodeHandles. */
  private accessibilityOwnerFrameNodeRegistered: boolean = false;
  /** Reset-and-reregister lambda registered with AccessibilityStateManager for a11y state flips / page returns. */
  private accessibilityOwnerRefreshCallback: (() => void) | undefined = undefined;
  // Opt-in cross-axis nested-scroll gate, passed through from the public Compose (see gateAllowsInner).
  public nestedScrollInnerAxis: string | undefined = undefined;
  private gatePhase: string = 'idle';   // 'detect' | 'inner' | 'outer'
  private gateStartX: number = 0;
  private gateStartY: number = 0;
  /**
   * pointerId of the finger this gesture is tracking; -1 = no active gesture. Mirrors ArkUI's
   * per-pointer recognizers (each tracks only the finger it owns), so that with several fingers
   * down the gate never judges this gesture by some other finger's movement.
   */
  private gatePointerId: number = -1;
  /** True while this component's own PanGesture holds the gesture, i.e. the arena ruled for us. */
  private gateArenaWon: boolean = false;
  /**
   * Whether the arena channel is known to work: set the first time our PanGesture is recognized.
   * Until then the gate falls back to its own dominant-axis math, so a host that never delivers
   * gestures to this node degrades to the previous behaviour instead of freezing the inner engine.
   */
  private gateArenaUsable: boolean = false;

  private onRotationParticipantChanged(): void {
    this.host.msgService.windowStateManager?.setRotationParticipant(this.rotationParticipant);
  }

  aboutToAppear(): void {
    if (this.hostInitialized) {
      return;
    }
    // Cache the process-global backend id. This component is fusion-only, so its identity is fixed
    // (= 1); writing it here (in addition to the Compose dispatcher) covers apps that use
    // FusionRendererCompose directly instead of the backend-neutral Compose entry. See
    // RendererBackendState / isFusionNestedScrollEnabledByApi.
    cacheRendererBackendId(1)
    let preComposed = false
    if (this.composeUUID != '') {
      const entry = getPreComposedEntry(this.composeUUID)
      if (entry != null) {
        this.composeNodeController = entry
        this.host.backRootView = this.composeNodeController.backRootView!
        this.host.foreRootView = this.composeNodeController.foreRootView!
        this.host.touchableRootView = this.composeNodeController.touchableRootView!
        this.composeNodeController.backRootView = null
        this.composeNodeController.foreRootView = null
        this.composeNodeController.touchableRootView = null
        this.composeNodeController.hasUsed = true
        const preFrameMgr = this.composeNodeController.getFrameMgr()
        if (preFrameMgr != null) {
          this.frameMgr = preFrameMgr
        }
        const preRootContent = this.composeNodeController.getRootContent()
        if (preRootContent != null) {
          this.rootContent = preRootContent
        }
        preControllerMap.delete(this.composeUUID)
        preComposed = true
      }
    }

    // FusionRenderer: auto-create resources if not provided (unified API path)
    if (this.rootContent === null) {
      this.rootContent = new NodeContent();
    }
    if (this.frameMgr === undefined) {
      this.frameMgr = new FusionRenderFrameManager(this.getUIContext(), displaySync.create());
    }

    const ctrl = this.requireController();
    this.componentId = resolveComposeComponentId(this.componentId, ctrl.getId());
    const abilityCtx = this.getUIAbilityContext();

    this.host.onAppear(
      this.componentId, ctrl, this.getUIContext(), abilityCtx,
      this.queryRouterPageInfo()?.pageId,
      this.lifecycleMode,
      this.onBackPressed,
      (params) => { this.textToolbarParams.update(params); },
      () => { this.textToolbarParams.reset(); },
      preComposed,
      () => this.queryRouterPageInfo()
    );
    ctrl.setNestedScrollInterop(this.nestedScroll);
    /*
     * Drag mirror/preview UI is constructed inside DragAndDropProxy.startDrag() via UIContext.getDragController()
     * .createDragAction(), i.e. CustomBuilder callbacks that execute outside this struct's normal build() path.
     *
     * Standalone module-level @Builder functions are not tied to a @Component instance; when ArkUI expands
     * components such as Image() there, the decoration pipeline lacks a valid context and runtime fails with
     * errors like "Cannot read property observeComponentCreation2 of undefined".
     *
     * Registering lambdas that delegate to @Builder methods on this struct keeps the same component binding as
     * the legacy single-file Compose.ets pattern and makes drag start reliable.
     */
    this.host.msgService.setupDragBuilders(
      (w, h) => { this.dragMirrorSourceBuilder(w, h); },
      (w, h, data) => { this.dragPreviewSourceBuilder(w, h, data); }
    );
    this.host.registerScreenChange(this, ctrl);
    this.onRotationParticipantChanged();
    this.host.startKeyboard(abilityCtx, ctrl);

    // Initialize FoldDisplayHandler for fold status/crease display operations
    this.foldDisplayHandler = new FoldDisplayHandler(this.host.msgService.messenger);

    // FusionRenderer-specific: initialize RenderNode context and ComposeNodeController
    ctrl.initRenderNodeContext(ComposeChildRenderNode, NodeStatusModify, vp2px(1.0), capiRenderNodeFixed);
    ctrl.initFusionRendererNode(capiRenderNodeSupported, this.rootContent, this.frameMgr, false);
    if (!preComposed) {
      this.composeNodeController = new ComposeNodeController(this.frameMgr, capiRenderNodeSupported, this.rootContent);
      this.composeNodeController.setController(ctrl);
      this.frameMgr?.setCallbackController(ctrl);
    }
    this.mediaQueryProxy = new MediaQueryProxy(this.host.msgService.messenger);
    this.host.msgService.registerDensitySyncCallback(this.syncFusionDensity);
    this.accessibilityOwnerRefreshCallback = () => {
      this.accessibilityOwnerFrameNodeRegistered = false;
      this.registerAccessibilityOwnerFrameNode('ownerRefresh');
    };
    this.host.msgService.accessibilityStateManager?.registerOwnerRefreshCallback(this.accessibilityOwnerRefreshCallback);
    this.hostInitialized = true;
  }

  onDidBuild(): void {
    this.host.syncRouterPage();
  }

  aboutToDisappear(): void {
    if (!this.hostInitialized) {
      return;
    }
    this.host.msgService.windowStateManager?.aboutToDisappear();
    const ctrl = this.requireController();
    this.accessibilityOwnerFrameNodeRegistered = false;
    if (this.accessibilityOwnerRefreshCallback !== undefined) {
      this.host.msgService.accessibilityStateManager?.unregisterOwnerRefreshCallback(this.accessibilityOwnerRefreshCallback);
      this.accessibilityOwnerRefreshCallback = undefined;
    }
    ctrl.setNestedScrollInterop(undefined);
    this.frameMgr?.onDispose();               // FusionRenderer-specific: dispose frame manager first
    ctrl.aboutToDisappear();
    this.foldDisplayHandler?.destroy();
    this.host.msgService.clearDragBuilders();
    this.host.unregisterScreenChange(this);
    this.host.msgService.unregisterDensitySyncCallback(this.syncFusionDensity);
    this.host.onDisappear();
    this.composeNodeController?.onDestroy();  // FusionRenderer-specific: destroy RenderNode
    ctrl.onSurfaceDestroyed();               // FusionRenderer-specific: notify surface destroyed
    this.composeNodeController = null;
    this.mediaQueryProxy = null;
    this.foldDisplayHandler = null;
    this.frameMgr = undefined;
    this.hostInitialized = false;
  }

  onConfigurationUpdate(config: Configuration): void {
    this.host.onConfigurationUpdate(config, this.requireController());
  }

  private requestInputFocus(): void {
    if (!this.componentId) {
      return;
    }
    try {
      // The rendering host owns native keyboard focus; Compose owns the focused editor.
      this.getUIContext().getFocusController().requestFocus(this.componentId);
    } catch (e) {
      // 150003: The component doesn't exist, is currently invisible, or has been disabled.
      hilog.warn(0x0000, 'FusionRendererCompose',
        'requestInputFocus ignored id=%{public}s: %{public}s', this.componentId, `${e}`);
    }
  }

  build() {
    Stack() {
      Stack() {
        if (stackedInteropLayout) {
          // Back interop container. Must be declared BEFORE the Compose NodeContainer
          // so the child order forms the BACK -> Compose -> FORE -> TOUCHABLE sandwich.
          NodeContainer(this.host.backRootView)
            .size({ width: '100%', height: '100%' })
            .clip(true)
        }
        // FusionRenderer: compose layer via NodeContainer driven by ComposeNodeController
        NodeContainer(this.composeNodeController)
          .width('100%')
          .height('100%')
          // Keep BACK hole clearing inside the Compose layer. In the BACK -> Compose -> FORE ->
          // TOUCHABLE sandwich (stackedInteropLayout, API < 22), transparent holes in Compose
          // content would otherwise clear the BACK layer's video/image surface (black blocks).
          // Compositing the layer offscreen with SRC_OVER keeps those holes from punching through.
          // Outside the sandwich layout the default blend path is preserved (NONE/FAST equals
          // the framework default, no extra offscreen pass).
          .blendMode(stackedInteropLayout ? BlendMode.SRC_OVER : BlendMode.NONE,
            stackedInteropLayout ? BlendApplyType.OFFSCREEN : BlendApplyType.FAST)
          // The compose layer must not escape its own surface. Compose drives ArkUI RenderNodes
          // under this container and their rects routinely extend past it (a scrolled list keeps
          // the items it scrolled away above the viewport). Without clipping, that leaks twice:
          //   - visually: the engine paints over sibling ArkUI content;
          //   - into hit testing: FrameNode::IsOutOfTouchTestRegion treats a node as "in region"
          //     whenever *any* descendant rect contains the point, unless the node clips. An
          //     unclipped container therefore claims points that lie in a sibling, returns
          //     BUBBLING, and — being HitTestMode.Default — blocks every sibling behind it in the
          //     parent's reverse child walk. With two Compose instances side by side, scrolling
          //     one made the other stop receiving touches entirely (empty touch test result).
          // SkiaRenderCompose has always clipped its surface (clipShape on the interop container);
          // this is the fusion counterpart.
          .clip(true)
          // Page activation can lag behind a clipped surface entering its viewport.
          // Report the two edges without taking over the application's lifecycle.
          .onVisibleAreaChange([0.0, 1.0], (visible: boolean, ratio: number) => {
            const state = ratio <= 0 && !visible ? 'outside' : (ratio >= 1 && visible ? 'full' : 'partial');
            this.host.msgService.messenger?.send('compose.ui:ImageSurface.visibility', state);
          })
          .onAreaChange((oldValue: Area, newValue: Area) => {
            const widthVp = newValue.width as number;
            const heightVp = newValue.height as number;
            hilog.info(0x0000, 'FusionRendererCompose', 'onAreaChange: %{public}d x %{public}d',
              Math.round(vp2px(widthVp)),
              Math.round(vp2px(heightVp)));
            this.applySurfaceSizeFromArea(widthVp, heightVp);
            this.host.reportCoordinateOffsets(this.componentId);
            // Window chrome state (isImmersiveLayout etc.) can flip when the host area changes
            // because setWindowLayoutFullScreen was toggled at runtime; the windowSizeChange
            // path does not always deliver a chrome refresh for that transition, so nudge
            // every Kotlin host to re-query its window chrome on area changes.
            this.host.msgService.messenger?.send('compose.ui:WindowChrome.refresh', '');
            // Fallback: some SDKs resolve FrameNode only after first layout.
            if (!this.accessibilityOwnerFrameNodeRegistered) {
              this.registerAccessibilityOwnerFrameNode('onAreaChange');
            }
           }).backgroundColor(Color.Transparent)

        if (stackedInteropLayout) {
          // Fore interop container
          NodeContainer(this.host.foreRootView).size({ width: '100%', height: '100%' })

          // Touchable interop container (drag events)
          NodeContainer(this.host.touchableRootView)
            .size({ width: '100%', height: '100%' })
            .onDragEnter(e => { this.host.msgService.dragAndDropProxy?.handleDragEnter(e); })
            .onDragMove(e => { this.host.msgService.dragAndDropProxy?.handleDragMove(e); })
            .onDragLeave(e => { this.host.msgService.dragAndDropProxy?.handleDragLeave(e); })
            .onDrop(e => {
              this.host.msgService.dragAndDropProxy?.handleDropEvent(e, 'drop');
              this.host.msgService.dragAndDropProxy?.handleDragEnd(e);
            })
        }
        // Under ArkTS RenderNode interop (OH < 6.0.0), touch handling is on a sibling
        // component instead of the parent Stack. Block on a sibling prevents ArkUI hit-test
        // from reaching interop FrameNodes inside NodeContainer, while not preventing parent
        // ArkTS scroll containers from receiving gestures (Block only affects siblings, not ancestors).
        if (arkTsRenderNodeInterop) {
          Stack()
            .width('100%')
            .height('100%')
            .backgroundColor(Color.Transparent)
            .hitTestBehavior(HitTestMode.Default)
            .onTouch(e => {
              this.host.msgService.dragAndDropProxy?.updateTouchEvent(e);
              if (shouldSkipTouchDispatchForCompose(e)) {
                return;
              }
              if (this.gateAllowsInner(e)) {
                if (e.type === TouchType.Down) {
                  this.requestInputFocus();
                }
                this.requireController().dispatchTouchEvent(e, true);
              }
            })
        }
      }.backgroundColor(this.bgColor)
      .id(this.componentId)
      .onAttach(() => {
        // ExportTree Bind needs owner in g_nodeHandles; register composeId -> FrameNode
        this.registerAccessibilityOwnerFrameNode('onAttach');
      })
      // A clickable scope can hold focus itself when its Compose content has no native focus node.
      // Register before focusable: ArkUI otherwise keeps the scope dependent on child focus.
      .onClick(() => { this.requestInputFocus(); })
      .focusable(true)
      .onKeyEvent((event: KeyEvent): boolean => {
        return dispatchComposeKeyFromArkTs(this.requireController(), event);
      })
      .onTouch(e => {
        // In arkTsRenderNodeInterop mode, touch is handled by the sibling Stack above;
        // skip here to avoid double dispatchTouchEvent.
        if (!arkTsRenderNodeInterop) {
          this.host.msgService.dragAndDropProxy?.updateTouchEvent(e);
          if (shouldSkipTouchDispatchForCompose(e)) {
             return;
          }
          if (this.gateAllowsInner(e)) {
            if (e.type === TouchType.Down) {
              this.requestInputFocus();
            }
            this.requireController().dispatchTouchEvent(e, true);
          }
        }
      })
      .onMouse((event: object) => {
        if (!event) {
          return;
        }
        const payload = buildComposeMouseDispatchPayload(event);
        this.requireController().dispatchComposeMouseEvent(payload);
      })
      .onAxisEvent((event?: object) => {
        if (!event) return false;
        return dispatchAxisToCompose(this.requireController(), event);
      })

      TextToolbarOverlay({ params: this.textToolbarParams })
        .width('100%')
        .height('100%')
        .hitTestBehavior(HitTestMode.Transparent)
    }
    /*
     * Cross-axis arbitration is delegated to ArkUI's own gesture arena (see gateAllowsInner).
     * The embedded engine keeps consuming raw touches; optional policy callbacks can hand off
     * scrolling to a parent. This node remains a real arena participant on the inner scroll axis:
     *   - winning it means ArkUI has ruled the gesture ours and has rejected the outer scrollable's
     *     pan for the rest of the touch sequence (that is what freezes the outer, natively);
     *   - not winning it means the outer owns the gesture, so we must not feed the engine.
     * Distance is left at the framework default on purpose: the outer scrollable's built-in pan uses
     * the same default, and equal thresholds are what make "whoever moves first wins" fair. Lowering
     * it here would hand the inner an unfair head start on diagonal gestures.
     * With no inner-axis gate, a nestedScroll policy uses All so Compose owns the gesture and
     * delegates scrolling to the policy. With neither option set, None keeps this recognizer inert.
     */
    .gesture(
      PanGesture({ direction: this.crossAxisPanDirection(), fingers: 1 })
        .onActionStart(() => {
          this.gateArenaUsable = true;
          this.gateArenaWon = true;
          this.nestedScroll?.onHostPanStart?.();
        })
        .onActionUpdate((event: GestureEvent) => {
          this.gateArenaWon = true;
          this.nestedScroll?.onHostPanUpdate?.(event.offsetX, event.offsetY);
        })
        .onActionEnd((event: GestureEvent) => {
          this.gateArenaWon = false;
          this.nestedScroll?.onHostPanEnd?.(event.velocityX, event.velocityY);
        })
        .onActionCancel(() => {
          this.gateArenaWon = false;
          this.nestedScroll?.onHostPanCancel?.();
        })
    )
  }

  /** Keep the inner-axis gate when configured; otherwise let an interop policy own all directions. */
  private crossAxisPanDirection(): PanDirection {
    if (this.nestedScrollInnerAxis === 'vertical') {
      return PanDirection.Vertical;
    }
    if (this.nestedScrollInnerAxis === 'horizontal') {
      return PanDirection.Horizontal;
    }
    return this.nestedScroll ? PanDirection.All : PanDirection.None;
  }

  // Cross-axis nested-scroll gate. Returns whether this touch event should be forwarded to the inner
  // Compose engine. Down/Up/Cancel are always forwarded so taps still reach the inner; only Moves
  // are arbitrated. nestedScrollInnerAxis === undefined disables the gate (no behavior change).
  // e.type: 0=Down 1=Up 2=Move 3=Cancel.
  //
  // The verdict comes from ArkUI's gesture arena via this node's own PanGesture (see build()):
  // Moves are forwarded exactly while that gesture holds the touch sequence. Winning it also makes
  // ArkUI reject the outer scrollable's pan until touch-up, so the two axes are mutually exclusive
  // the same way two nested ArkUI lists are — measured on device: zero frames where the outer
  // scrolled while our gesture was active, two fingers included.
  //
  // Fallback (gateArenaUsable === false): until this node's gesture has been recognized at least
  // once we cannot tell "the outer legitimately won" from "gestures never reach this node", so the
  // gate keeps using its own dominant-axis math. That math follows a single pointerId for the whole
  // sequence (see gatePointerId), mirroring ArkUI's per-pointer recognizers.
  private gateAllowsInner(e: TouchEvent): boolean {
    if (this.nestedScrollInnerAxis === undefined) {
      return true;
    }
    const t = e.type as number;
    if (t !== 2) { // Down / Up / Cancel: always reach the inner
      if (t === 0 && e.touches.length <= 1) {
        this.resetGateForNewSequence();
      }
      this.trackGateFinger(e);
      return true;
    }
    if (this.gateArenaUsable) {
      return this.gateArenaWon;
    }
    return this.gateAllowsInnerByOwnMath(e);
  }

  /**
   * Clears everything the previous touch sequence left behind, on the first finger of a new one.
   *
   * A sequence is not guaranteed to end with an Up or a Cancel: the platform drops the rest of the
   * stream when the window rotates, folds or goes to the background, and ArkUI documents only two
   * Cancel triggers, neither of which is rotation. Without this, a sequence that never closed would
   * leave the gate latched — 'outer' means every later Move is withheld from the inner engine for
   * good — and nothing else in the component would ever clear it. Reclaiming on the next Down is
   * the same contract Android states for views: tolerate a new down that follows no up.
   */
  private resetGateForNewSequence(): void {
    this.gatePhase = 'idle';
    this.gatePointerId = -1;
    this.gateArenaWon = false;
  }

  /** Keeps the fallback math's pointer tracking alive while the arena path is in charge. */
  private trackGateFinger(e: TouchEvent): void {
    this.gateAllowsInnerByOwnMath(e);
  }
  /**
   * Starts tracking [pointerId] and takes the judgment origin from its current position.
   * The origin must come from `e.touches` (same coordinate space as later Moves); `changedTouches`
   * is projected differently in some events, and mixing the two yields a huge bogus delta that
   * locks the gesture to the wrong axis. changedTouches is only a fallback when the finger is
   * absent from `e.touches`.
   */
  private beginGate(e: TouchEvent, pointerId: number): void {
    this.gatePointerId = pointerId;
    this.gatePhase = 'detect';
    for (let i = 0; i < e.changedTouches.length; i++) {
      if (e.changedTouches[i].id === pointerId) {
        this.gateStartX = e.changedTouches[i].x;
        this.gateStartY = e.changedTouches[i].y;
      }
    }
    for (let i = 0; i < e.touches.length; i++) {
      if (e.touches[i].id === pointerId) {
        this.gateStartX = e.touches[i].x;
        this.gateStartY = e.touches[i].y;
      }
    }
  }

  /** Pre-arena dominant-axis math; also keeps per-sequence pointer state for the fallback path. */
  private gateAllowsInnerByOwnMath(e: TouchEvent): boolean {
    if (this.nestedScrollInnerAxis === undefined) {
      return true;
    }
    const t = e.type as number;
    if (t === 0) { // Down
      // Only the gesture's first finger opens the gate: a later finger's Down must not reset
      // phase/origin. e.touches holds every finger on the screen, so the old "reset on any Down
      // and read touches[0]" judged the moving finger by a stationary one (62% of frames judged
      // the wrong way on device), leaving the gate stuck in detect and feeding the inner in bursts.
      if (this.gatePointerId < 0 && e.changedTouches.length > 0) {
        this.beginGate(e, e.changedTouches[0].id);
      }
      return true;
    }
    if (t === 1 || t === 3) { // Up / Cancel
      let trackedLifted: boolean = t === 3; // Cancel always ends the gesture
      for (let i = 0; i < e.changedTouches.length; i++) {
        if (e.changedTouches[i].id === this.gatePointerId) {
          trackedLifted = true;
        }
      }
      if (trackedLifted) {
        this.gatePhase = 'idle';
        this.gatePointerId = -1;
        // The tracked finger lifted but others are still down: adopt one of them and re-detect,
        // otherwise the gate would stay idle for the rest of the gesture.
        if (t !== 3) {
          for (let i = 0; i < e.touches.length; i++) {
            let lifted: boolean = false;
            for (let j = 0; j < e.changedTouches.length; j++) {
              if (e.changedTouches[j].id === e.touches[i].id) {
                lifted = true;
              }
            }
            if (!lifted) {
              this.beginGate(e, e.touches[i].id);
              break;
            }
          }
        }
      }
      return true;
    }
    // Move
    if (this.gatePhase === 'inner') {
      return true;
    }
    if (this.gatePhase === 'outer') {
      return false; // locked to outer: don't feed the inner
    }
    if (e.touches.length === 0) {
      return true;
    }
    // Judge by the tracked finger only (never touches[0], which is screen-global and unstable).
    let tx: number = 0;
    let ty: number = 0;
    let found: boolean = false;
    for (let i = 0; i < e.touches.length; i++) {
      if (e.touches[i].id === this.gatePointerId) {
        tx = e.touches[i].x;
        ty = e.touches[i].y;
        found = true;
      }
    }
    if (!found) {
      // The tracked finger is gone from this frame (its Up never reached this component):
      // self-heal by adopting the first pressed finger; judge from the next frame on.
      this.beginGate(e, e.touches[0].id);
      return true;
    }
    const dx: number = tx - this.gateStartX;
    const dy: number = ty - this.gateStartY;
    const adx: number = dx < 0 ? -dx : dx;
    const ady: number = dy < 0 ? -dy : dy;
    // Is the inner axis the dominant one? Horizontal inner -> |dx|>|dy|, vertical inner -> |dy|>|dx|.
    const innerDominant: boolean = (this.nestedScrollInnerAxis === 'horizontal') ? (adx > ady) : (ady > adx);
    // Once the dominant axis leads by enough, lock to it until touch-up (anti-flicker near 45 degrees).
    const lead: number = adx > ady ? adx : ady;
    if (lead >= XAXIS_GATE_CONFIRM_PX) {
      this.gatePhase = innerDominant ? 'inner' : 'outer';
    }
    // Forward only while the inner's axis dominates; otherwise the cross-axis (outer) gesture owns it.
    return innerDominant;
  }

  private requireController(): InternalArkUIViewController {
    if (this.controller === undefined) {
      throw new Error('controller is undefined');
    }
    return this.controller as InternalArkUIViewController;
  }

  /**
   * Register host FrameNode as ExportTree Bind owner (composeId → NodeHandle).
   * Must run after host attach; otherwise bindAccessibilityExportTree returns -10002
   * and never enters OH_ArkUI_Accessibility_BindExportTree.
   */
  private registerAccessibilityOwnerFrameNode(source: string): void {
    if (this.accessibilityOwnerFrameNodeRegistered) {
      return;
    }
    if (!isAccessibilityEnabledSync()) {
      return;
    }
    try {
      const ctrl = this.requireController();
      const ctx = this.getUIContext() as InternalUIContext;
      const attached = ctx.getAttachedFrameNodeById?.(this.componentId) ?? null;
      const byId = attached == null ? (ctx.getFrameNodeById?.(this.componentId) ?? null) : null;
      const frameNode = attached ?? byId;
      if (frameNode == null) {
        console.warn(
          `ComposeA11y: ExportTree owner FrameNode missing id=${this.componentId} ` +
            `source=${source} hasAttachedApi=${ctx.getAttachedFrameNodeById != null} ` +
            `hasByIdApi=${ctx.getFrameNodeById != null}`
        );
        return;
      }
      const ok = ctrl.setAccessibilityFrameNode(frameNode);
      if (!ok) {
        console.warn(
          `ComposeA11y: ExportTree owner setAccessibilityFrameNode returned false ` +
            `id=${this.componentId} source=${source}`
        );
        return;
      }
      this.accessibilityOwnerFrameNodeRegistered = true;
      this.host.msgService.messenger?.send(
        'compose.ui:Accessibility.ownerFrameNodeReady',
        this.componentId
      );
      console.info(
        `ComposeA11y: ExportTree owner registered id=${this.componentId} source=${source} ` +
          `via=${attached != null ? 'getAttachedFrameNodeById' : 'getFrameNodeById'}`
      );
    } catch (e) {
      console.warn(
        `ComposeA11y: ExportTree owner register failed id=${this.componentId} source=${source} err=${e}`
      );
    }
  }

  /** Used only as drag CustomBuilder targets — must stay struct @Builder; see block comment on setupDragBuilders. */
  @Builder
  private dragMirrorSourceBuilder(width: number, height: number) {
    Stack() {}
      .width(Math.max(1, width))
      .height(Math.max(1, height))
      .backgroundColor('#00000000')
      .opacity(0)
  }

  /** Same requirement as dragMirrorSourceBuilder — Image() needs @Component-scoped @Builder expansion. */
  @Builder
  private dragPreviewSourceBuilder(width: number, height: number, base64Data: string) {
    Image(`data:image/png;base64,${base64Data}`)
      .width(Math.max(1, width))
      .height(Math.max(1, height))
      .opacity(0.8)
      .syncLoad(true)
  }

  private getUIAbilityContext(): common.UIAbilityContext {
      const hostContext = this.getUIContext()?.getHostContext?.();
      if (hostContext) {
        return hostContext as common.UIAbilityContext;
      }
      return getContext() as common.UIAbilityContext;
    }
}
