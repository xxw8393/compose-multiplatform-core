/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { Configuration } from '@ohos.app.ability.Configuration';
import { ArkUIViewController, InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { RectShape, FrameNode } from '@kit.ArkUI';
import { TextToolbarOverlay, TextToolbarParams } from '../compose/texttoolbar/TextToolbar';
import { common } from '@kit.AbilityKit';
import { ComposeSizeProxy } from '../compose/ComposeSizeProxy';
import { MediaQueryProxy } from '../compose/mediaquery/MediaQueryProxy';
import { ComposeComponentHost, ComposeLifecycleMode } from '../compose/ComposeComponentHost';
import { RenderFrameManager } from '../compose/ComposeNode';
import { displaySync } from '@kit.ArkGraphics2D';
import { FoldDisplayHandler } from '../compose/window/FoldDisplayHandler';
import { dispatchAxisToCompose } from '../compose/input/InputFallbackDispatcher';
import { buildComposeMouseDispatchPayload, shouldSkipTouchDispatchForCompose } from '../compose/input/MouseEventBridge';
import { cacheRendererBackendId } from '../compose/RendererBackendState';
import { isAccessibilityEnabledSync } from '../compose/accessibility/AccessibilityStateManager';
import {
  resolveComposeComponentId,
} from '../compose/OhosComposeControllerIdContracts';

interface ScanRange {
  start: number;
  end: number;
}

interface InternalRect {
  left: number;
  top: number;
  right: number;
  bottom: number;
}

/** Axis-aligned hit rectangle in the window coordinate system (ArkTS requires explicit interfaces and prohibits anonymous object types) */
interface AxisAlignedWindowRect {
  l: number;
  t: number;
  r: number;
  b: number;
}

interface InternalAccessibilityProperty {
  /** May be unset at runtime. When both this field and getAccessibilityId exist,
   * log both so they can be compared with the system accessibility tree. */
  accessibilityId?: number;
  getBounds?(): InternalRect;
  /** Some SDK declarations omit this getter, but the runtime may still have it. */
  getAccessibilityId?(): number;
  /** Matches declarative .accessibilityLevel(). Different SDKs may expose only one of the two. */
  accessibilityLevel?: string;
  /** If the runtime provides a getter */
  getAccessibilityLevel?(): string;
  accessibilityGroup?: boolean;
  getAccessibilityGroup?(): boolean;
  /** If the accessibility attribute layer exposes visibility alone (complementary to layout visibility) */
  isVisible?: boolean;
  getVisible?(): boolean;
}

interface NativeHitCandidate {
  /** Passed to requestFocusForAccessibility: priority accessibilityId, otherwise uniqueId */
  focusId: number;
  area: number;
  depth: number;
  childIndex: number;
  /** Smaller takes precedence (interactive controls take precedence over containers such as Row/Column) */
  typeRank: number;
}

interface InternalFrameNode {
  getChildrenCount?(): number;
  getChild?(index: number): FrameNode | null;
  getPositionToParentWithTransform?(): Position;
  getPositionToWindow?(): Position;
  getMeasuredSize?(): Size;
  getAccessibilityProperty?(): InternalAccessibilityProperty;
  getNodeType?(): string;
  getParent?(): FrameNode | null;
  getUniqueId?(): number;
  /**
   * Matches ace_engine FrameNode::GetAccessibilityId, the accessibility element id.
   * Some SDK declarations omit it, but the runtime may still have it.
   * Prefer it over getAccessibilityProperty().accessibilityId and getUniqueId()
   * when calling requestFocusForAccessibility.
   */
  getAccessibilityId?(): number;
  /**
   * ArkUI Resolve hit nodes (HitTestMode, Stack/z-order, etc.) at window coordinates according to rules consistent with touch distribution.
   * Some versions are not exported on type; if they do not exist at runtime, they go through geometric traversal.
   */
  hitTest?(globalPoint: Position): FrameNode | null;
}

interface InternalUIContext {
  getFrameNodeByUniqueId(id: number): FrameNode | null;
  /** ExportTree bind owner: resolve this XComponent's FrameNode after attach. The API depends on the SDK. */
  getAttachedFrameNodeById?(id: string): FrameNode | null | undefined;
  getFrameNodeById?(id: string): FrameNode | null | undefined;
}

/**
 * Master switch for accessibility hit and handoff debug logs in this file (`ComposeA11yHitDebug`).
 * Logs use `console.info` and do not import `@ohos.hilog`. HarmonyOS forwards that call to HiLog.
 * Set to false to silence those logs. `ComposeA11y Search Error` still uses `console.error` and stays on.
 */
const COMPOSE_A11Y_HIT_DEBUG_ENABLED = false;

/**
 * True: Turns on the "Handoff" logic for Compose accessibility hit tests to native ArkUI nodes.
 * Suitable for Compose and native ArkUI mixed "sandwich" layout.
 * False: accessibility exploration stays inside Compose nodes and does not pass through to native nodes below.
 */
const COMPOSE_A11Y_ENABLE_HYBRID_HANDOFF = false;

/** Debug one accessibility hover hit: FrameNode against the hover point.
 * Log volume is capped. Effective only when COMPOSE_A11Y_HIT_DEBUG_ENABLED is true. */
const COMPOSE_A11Y_HIT_DEBUG_MAX_LINES = 800;

function composeA11yHitConsoleInfo(message: string): void {
  if (!COMPOSE_A11Y_HIT_DEBUG_ENABLED) {
    return;
  }
  console.info(message);
}

/** Consistent with Kotlin notifyPageChanged rf offset (1e9): ≥ considered CMP code id, otherwise native/FrameNode small integer space */
const CMP_ENCODED_ACCESSIBILITY_ID_THRESHOLD = 1_000_000_000;

@Component
export struct SkiaRenderCompose {
  public componentId: string = '';
  @Require public controller: ArkUIViewController | undefined = undefined;
  @Require public libraryName: string | undefined = undefined;
  public onBackPressed: (() => boolean) | undefined;
  public lifecycleMode: ComposeLifecycleMode = ComposeLifecycleMode.RouterPageAuto;
  @Prop private bgColor: string | undefined = undefined;
  @Prop @Watch('onRotationParticipantChanged') public rotationParticipant: boolean = true;
  // SkiaRender-specific: XComponent dimensions driven by EGL surface size via ComposeSizeProxy
  @State private xComponentWidth: number = 0;
  @State private xComponentHeight: number = 0;
  // @State must remain in the struct: drives TextToolbarOverlay in build()
  @State private textToolbarParams: TextToolbarParams = new TextToolbarParams();
  @State private componentGlobalX: number = 0;
  @State private componentGlobalY: number = 0;
  // SkiaRender-specific: relays EGL surface size changes to the ArkTS layer
  private composeSizeProxy: ComposeSizeProxy | null = null;
  /** LTPO: DisplaySync voting only (Skia draw uses XComponent, not this manager's frame callbacks). */
  private frameMgr: RenderFrameManager | undefined = undefined;
  // Shared infrastructure: node slots, lifecycle, keyboard, drag, screen-change, etc.
  private host = new ComposeComponentHost();
  private foldDisplayHandler: FoldDisplayHandler | null = null;
  private mediaQueryProxy: MediaQueryProxy | null = null;
  private lastHandoffTime: number = 0;
  private a11yHitDebugLogRemaining: number = 0;
  private lastHoverX: number = -1;
  private lastHoverY: number = -1;
  private lastFullScanTime: number = 0;
  private hostInitialized: boolean = false;
  /** Known valid native node ID cache for accelerated Fallback scanning */
  private knownNativeIds: Set<number> = new Set();
  /** Whether the XComponent FrameNode owner has been written into g_nodeHandles. */
  private accessibilityOwnerFrameNodeRegistered: boolean = false;
  /** Reset-and-reregister lambda registered with AccessibilityStateManager for a11y state flips / page returns. */
  private accessibilityOwnerRefreshCallback: (() => void) | undefined = undefined;

  private composeA11yHitDebugLog(message: string): void {
    if (!COMPOSE_A11Y_HIT_DEBUG_ENABLED) {
      return;
    }
    if (this.a11yHitDebugLogRemaining <= 0) {
      return;
    }
    this.a11yHitDebugLogRemaining--;
    console.info(message);
  }

  /** Distinguish host native accessibility id from CMP virtual node code (large number), align with Kotlin side log */
  private composeA11yIdSpaceLabel(id: number): string {
    if (id < 0) {
      return "negative";
    }
    if (id >= CMP_ENCODED_ACCESSIBILITY_ID_THRESHOLD) {
      return "CMP-encoded";
    }
    return "native-small-int";
  }

  private onRotationParticipantChanged(): void {
    this.host.msgService.windowStateManager?.setRotationParticipant(this.rotationParticipant);
  }

  aboutToAppear(): void {
    if (this.hostInitialized) {
      return;
    }
    // Cache the process-global backend id. This component is skia-only (identity fixed = 0); writing
    // it here (in addition to the Compose dispatcher) covers apps that use SkiaRenderCompose directly
    // instead of the backend-neutral Compose entry. See RendererBackendState.
    cacheRendererBackendId(0)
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
      false,
      () => this.queryRouterPageInfo()
    );

    this.frameMgr = new RenderFrameManager(this.getUIContext(), displaySync.create());
    this.frameMgr.setControllerId(ctrl.getId());
    ctrl.initLtpoFrameRateController(this.frameMgr);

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

    // SkiaRender-specific: ComposeSizeProxy created after messenger is ready
    this.composeSizeProxy = new ComposeSizeProxy(this.host.msgService.messenger);
    this.registerComposeSizeChange();

    // Initialize FoldDisplayHandler for fold status/crease display operations
    this.foldDisplayHandler = new FoldDisplayHandler(this.host.msgService.messenger);

    this.host.registerScreenChange(this, ctrl);
    this.onRotationParticipantChanged();
    this.host.startKeyboard(abilityCtx, ctrl);

    // AccessibilityStateManager is exclusively instantiated in ComposeMessengerServices.init (process hub listener).
    // Re-creating it here would duplicate accessibility.on napi_ref under MultiInstance.
    this.mediaQueryProxy = new MediaQueryProxy(this.host.msgService.messenger);
    this.accessibilityOwnerRefreshCallback = () => {
      this.accessibilityOwnerFrameNodeRegistered = false;
      this.registerAccessibilityOwnerFrameNode('ownerRefresh');
    };
    this.host.msgService.accessibilityStateManager?.registerOwnerRefreshCallback(this.accessibilityOwnerRefreshCallback);
    this.hostInitialized = true;
  }

  private registerComposeSizeChange(): void {
    const size = this.composeSizeProxy!!.getComposeSize();
    this.composeSizeProxy!!.registerSizeChange((width: number, height: number) => {
      this.xComponentWidth = px2vp(width);
      this.xComponentHeight = px2vp(height);
    });
    this.xComponentWidth = px2vp(size.width);
    this.xComponentHeight = px2vp(size.height);
  }

  onDidBuild(): void {
    this.host.syncRouterPage();
  }

  aboutToDisappear(): void {
    if (!this.hostInitialized) {
      try {
        const ctrl = this.requireController();
        ctrl.aboutToDisappear();
        ctrl.disposeOnDetach();
      } catch (e) {
        console.warn(`ComposeSurface: controller destroy skipped id=${this.componentId} err=${e}`);
      }
      return;
    }
    this.host.msgService.windowStateManager?.aboutToDisappear();
    const ctrl = this.requireController();
    this.accessibilityOwnerFrameNodeRegistered = false;
    if (this.accessibilityOwnerRefreshCallback !== undefined) {
      this.host.msgService.accessibilityStateManager?.unregisterOwnerRefreshCallback(this.accessibilityOwnerRefreshCallback);
      this.accessibilityOwnerRefreshCallback = undefined;
    }
    this.frameMgr?.onDispose();
    this.frameMgr = undefined;
    ctrl.aboutToDisappear();
    // SkiaRender-specific cleanup
    this.host.msgService.clearDragBuilders();
    this.composeSizeProxy?.unregisterSizeChange();
    this.foldDisplayHandler?.destroy();
    this.host.unregisterScreenChange(this);
    // ASM is released via host.onDisappear -> lifecycle / msgService.dispose
    this.host.onDisappear();
    this.composeSizeProxy = null;
    this.foldDisplayHandler = null;
    this.mediaQueryProxy = null;
    this.knownNativeIds.clear();
    ctrl.disposeOnDetach();
    this.hostInitialized = false;
  }

  onConfigurationUpdate(config: Configuration): void {
    this.host.onConfigurationUpdate(config, this.requireController());
  }

  build() {
    Stack() {
      Stack() {
        NodeContainer(this.host.backRootView)
          .size({ width: '100%', height: '100%' })
          .clipShape(new RectShape({ width: this.xComponentWidth, height: this.xComponentHeight }))

        // SkiaRender: compose layer via XComponent (EGL/GL surface)
        // SkiaRender: compose layer via XComponent (EGL/GL surface)
        // NOTE: constructor `id` is OH_NativeXComponent surface id; ArkUI FrameNode lookup
        // for ExportTree owner requires the universal attribute `.id()` (see OH napi-xcomponent guidelines).
        XComponent({
          id: this.componentId,
          type: XComponentType.TEXTURE,
          libraryname: this.requireLibraryName(),
        })
          .id(this.componentId)
          .backgroundColor('#00000000')
          .size({ width: '100%', height: '100%' })
          .renderFit(RenderFit.TOP_LEFT)
          .onAttach(() => {
            // ExportTree bind needs the owner in g_nodeHandles. The Skia provider reads the
            // XComponent directly, but BindExportTree still needs composeId mapped to a
            // FrameNode. Otherwise the call returns -10002 and never reaches the system.
            this.registerAccessibilityOwnerFrameNode('onAttach');
          })
          .onAreaChange((oldArea: Area, newArea: Area) => {
            // Synchronize global window offset to CMP for correct accessibility bounds mapping.
            // This is critical for mixed "sandwich" layouts where XComponent is not at (0,0).
            this.componentGlobalX = newArea.globalPosition.x as number;
            this.componentGlobalY = newArea.globalPosition.y as number;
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
          })
          .focusable(true) // Must set to true to allow XComponent to receive focus; otherwise, keyboard events cannot be listened to
          .defaultFocus(true)
          .id(this.componentId)

        NodeContainer(this.host.foreRootView).size({ width: '100%', height: '100%' })

        NodeContainer(this.host.touchableRootView)
          .size({ width: '100%', height: '100%' })
          .onAccessibilityHover((isHover: boolean, event: AccessibilityHoverEvent) => {
            if (!COMPOSE_A11Y_ENABLE_HYBRID_HANDOFF) {
              return;
            }
            if (isHover && (event.type === AccessibilityHoverType.HOVER_MOVE || event.type === AccessibilityHoverType.HOVER_ENTER)) {
              // Optimization 1: Beat filtering (Movement Threshold)
              // If the displacement is very small (< 3vp), the target is considered unchanged and the recalculation is skipped.
              const distSq = Math.pow(event.x - this.lastHoverX, 2) + Math.pow(event.y - this.lastHoverY, 2);
              if (event.type === AccessibilityHoverType.HOVER_MOVE && distSq < 9) {
                return;
              }
              this.lastHoverX = event.x;
              this.lastHoverY = event.y;

              const targetX = event.x + this.componentGlobalX;
              const targetY = event.y + this.componentGlobalY;
              // Kotlin [findNodeIdAt] uses [SemanticsNode.boundsInRoot] — same space as the Compose
              // root (Skia / XComponent content), not window. Passing window VP (event + global) skews
              // Y/X by ~vp2px(globalOffset) and yields constant -1 on grids → native handoff / root flash.
              const cmpLocalX = vp2px(event.x);
              const cmpLocalY = vp2px(event.y);

              const cmpId: number | undefined = this.requireController()?.findNodeIdAt(cmpLocalX, cmpLocalY);
              if (cmpId !== -1 && cmpId !== undefined) {
                // Unlock CMP accessibility when moving back to Compose nodes
                this.host.msgService.messenger?.send('compose.ui:Accessibility.nativeFocusShift', 'false');
                return;
              }

              try {
                let nativeId: number = -1;
                /** of true indicates [nativeId] From uniqueId scan, not tree traversal pickBest (suppression logic only for the latter) */
                let nativeIdFromUniqueIdScan = false;
                const pxForCmpX = vp2px(targetX);
                const pxForCmpY = vp2px(targetY);
                composeA11yHitConsoleInfo(
                  `[ComposeA11yHitDebug] hover eventType=${event.type} eventLocal=(${event.x},${event.y}) ` +
                  `XComponentGlobal=(${this.componentGlobalX},${this.componentGlobalY}) ` +
                  `windowTarget=(${targetX},${targetY}) findNodeIdAt_px=(${cmpLocalX},${cmpLocalY}) ` +
                  `windowPx=(${pxForCmpX},${pxForCmpY})`
                );
                const rootsFrontToBack = [
                  this.host.touchableRootView.frameNode,
                  this.host.foreRootView.frameNode,
                  this.host.backRootView.frameNode,
                ];
                const entryNodes = [this.host.backRootView.frameNode, this.host.foreRootView.frameNode, this.host.touchableRootView.frameNode];
                const treeCandidates: NativeHitCandidate[] = [];
                this.a11yHitDebugLogRemaining = COMPOSE_A11Y_HIT_DEBUG_ENABLED ? COMPOSE_A11Y_HIT_DEBUG_MAX_LINES : 0;
                for (const startNode of entryNodes) {
                  if (!startNode) {
                    continue;
                  }
                  this.collectNativeAccessibilityHits(startNode, targetX, targetY, 0, 0, treeCandidates);
                }
                const hitFromTouchChain = this.tryGetFrameNodeFromHitTest(rootsFrontToBack, targetX, targetY);
                if (hitFromTouchChain) {
                  this.appendHitTestBackedCandidate(hitFromTouchChain, targetX, targetY, treeCandidates);
                }
                const prunedForPick = this.pruneRedundantLayoutContainersFromHitCandidates(treeCandidates);
                const bestPool: NativeHitCandidate[] = prunedForPick.length > 0 ? prunedForPick : treeCandidates;
                const treePickCand: NativeHitCandidate | undefined = this.pickBestAccessibilityCandidate(bestPool);
                nativeId = treePickCand !== undefined ? treePickCand.focusId : -1;
                composeA11yHitConsoleInfo(
                  `[ComposeA11yHitDebug] pickBest from tree nativeId=${nativeId} rawCandidates=${treeCandidates.length} pruned=${prunedForPick.length}`
                );
                const maxCandLog = 120;
                for (let ci = 0; ci < treeCandidates.length && ci < maxCandLog; ci++) {
                  const c = treeCandidates[ci];
                  composeA11yHitConsoleInfo(
                    `[ComposeA11yHitDebug] rawCandidate[${ci}] focusId=${c.focusId} typeRank=${c.typeRank} area=${c.area} depth=${c.depth} childIdx=${c.childIndex}`
                  );
                }
                if (treeCandidates.length > maxCandLog) {
                  composeA11yHitConsoleInfo(`[ComposeA11yHitDebug] rawCandidate ... ${treeCandidates.length - maxCandLog} more omitted`);
                }
                for (let pi = 0; pi < prunedForPick.length; pi++) {
                  const c = prunedForPick[pi];
                  composeA11yHitConsoleInfo(
                    `[ComposeA11yHitDebug] prunedCandidate[${pi}] focusId=${c.focusId} typeRank=${c.typeRank} area=${c.area} depth=${c.depth}`
                  );
                }

                if (nativeId === -1) {
                  const ctx = this.getUIContext() as InternalUIContext;
                  let bestRank: number = 9999;
                  let bestWeighted: number = Number.MAX_VALUE;
                  let bestFocusId: number = -1;

                  // Optimization 2: Priority scanning known ID (Cache Scan)
                  this.knownNativeIds.forEach((id) => {
                    const node = ctx.getFrameNodeByUniqueId(id);
                    if (!node) {
                      this.knownNativeIds.delete(id); // failure cleaning
                      return;
                    }
                    const ifn = node as InternalFrameNode;
                    const hitRect = this.frameNodeWindowHitRect(ifn);
                    if (hitRect && this.rectContainsPoint(hitRect, targetX, targetY)) {
                      const aprop = ifn.getAccessibilityProperty?.();
                      if (this.isAccessibilitySubtreeVisible(aprop)) {
                        const type = ifn.getNodeType?.() || "";
                        const rank = this.classifyArkUiNodeTypeRank(type);
                        const focusId = this.resolveAccessibilityFocusId(ifn, aprop);
                        if (focusId > 0) {
                          const area = (hitRect.r - hitRect.l) * (hitRect.b - hitRect.t);
                          const weight = (type === "Toggle" || type === "Checkbox" || type === "Button" || type === "Text") ? 0.0001 : 1.0;
                          const weightedArea = area * weight;
                          if (rank < bestRank || (rank === bestRank && weightedArea < bestWeighted)) {
                            bestRank = rank;
                            bestWeighted = weightedArea;
                            bestFocusId = focusId;
                          }
                        }
                      }
                    }
                  });

                  // Optimization 3: Frequency limited full scan (Throttled Fallback Scan)
                  // 31,000 polls are performed only in the case of cache misses and more than 1s since the last full scan.
                  const now = Date.now();
                  if (bestFocusId === -1 && (now - this.lastFullScanTime > 1000)) {
                    this.lastFullScanTime = now;
                    const scanRanges: ScanRange[] = [{ start: 1, end: 15000 }, { start: 268435456, end: 268451456 }];
                    for (const range of scanRanges) {
                      for (let id: number = range.start; id <= range.end; id++) {
                        const node = ctx.getFrameNodeByUniqueId(id);
                        if (!node) continue;
                        const ifn = node as InternalFrameNode;
                        const hitRect = this.frameNodeWindowHitRect(ifn);
                        if (!hitRect || !this.rectContainsPoint(hitRect, targetX, targetY)) {
                          continue;
                        }
                        const aprop = ifn.getAccessibilityProperty?.();
                        if (!this.isAccessibilitySubtreeVisible(aprop)) {
                          continue;
                        }
                        if (!this.isAccessibilityPropertyVisibleToService(aprop)) {
                          continue;
                        }
                        const type = ifn.getNodeType?.() || "";
                        if (!this.isNodeAccessibilitySelectable(aprop, type)) {
                          continue;
                        }
                        const rank = this.classifyArkUiNodeTypeRank(type);
                        const focusId = this.resolveAccessibilityFocusId(ifn, aprop);
                        if (focusId <= 0) {
                          continue;
                        }

                        // Found new valid nodes, stored in cache
                        this.knownNativeIds.add(id);

                        const area = (hitRect.r - hitRect.l) * (hitRect.b - hitRect.t);
                        const weight = (type === "Toggle" || type === "Checkbox" || type === "Button" || type === "Text") ? 0.0001 : 1.0;
                        const weightedArea = area * weight;
                        if (rank < bestRank || (rank === bestRank && weightedArea < bestWeighted)) {
                          composeA11yHitConsoleInfo(
                            `[ComposeA11yHitDebug] scan improve uniqueIdScan=${id} nodeType=${type} rank=${rank} ` +
                            `focusId=${focusId} rect=LTRB(${hitRect.l},${hitRect.t},${hitRect.r},${hitRect.b}) wArea=${weightedArea}`
                          );
                          bestRank = rank;
                          bestWeighted = weightedArea;
                          bestFocusId = focusId;
                        }
                      }
                    }
                  }
                  nativeId = bestFocusId;
                  if (nativeId !== -1) {
                    nativeIdFromUniqueIdScan = true;
                  }
                  composeA11yHitConsoleInfo(`[ComposeA11yHitDebug] after scan nativeId=${nativeId} bestRank=${bestRank}`);
                }

                // findNodeIdAt=-1: when semantics are blank or only the root is suppressed, the
                // walk often leaves a full-screen CustomFrameNode (typeRank=20). pickBest
                // then lands on the XComponent shell id (for example 19), and the reader
                // focuses the root. A real native control must come from the uniqueId scan.
                if (nativeId !== -1 && !nativeIdFromUniqueIdScan && treePickCand !== undefined &&
                  this.shouldSuppressBlankSemanticsShellHandoff(treePickCand)) {
                  composeA11yHitConsoleInfo(
                    `ComposeA11y focus handoff suppressed: no Compose semantics + full-area shell ` +
                    `(typeRank=${treePickCand.typeRank} area=${treePickCand.area})`
                  );
                  this.host.msgService.messenger?.send('compose.ui:Accessibility.nativeFocusShift', 'false');
                  nativeId = -1;
                }

                if (nativeId !== -1) {
                  this.lastHandoffTime = Date.now();
                  // Lock CMP accessibility to prevent focus theft from native node
                  this.host.msgService.messenger?.send('compose.ui:Accessibility.nativeFocusShift', 'true');
                  composeA11yHitConsoleInfo(
                    `ComposeA11y focus handoff triggered: UID=${nativeId} idSpace=${this.composeA11yIdSpaceLabel(nativeId)}`
                  );
                  this.host.msgService.accessibilityStateManager?.requestFocusForAccessibility(nativeId);
                }
              } catch (e) {
                console.error(`ComposeA11y Search Error: ${(e as Error).message}`);
              }
            }

            if (!isHover && event.type === AccessibilityHoverType.HOVER_EXIT) {
              if (Date.now() - this.lastHandoffTime > 500) {
                this.host.msgService.messenger?.send('onAccessibilityBoundaryExit', '');
              } else {
                composeA11yHitConsoleInfo("ComposeA11y suppressing HOVER_EXIT due to handoff protection window");
              }
            }
          })
          .onDragEnter(e => { this.host.msgService.dragAndDropProxy?.handleDragEnter(e); })
          .onDragMove(e => { this.host.msgService.dragAndDropProxy?.handleDragMove(e); })
          .onDragLeave(e => { this.host.msgService.dragAndDropProxy?.handleDragLeave(e); })
          .onDrop(e => {
            this.host.msgService.dragAndDropProxy?.handleDropEvent(e, 'drop');
            this.host.msgService.dragAndDropProxy?.handleDragEnd(e);
          })
      }.backgroundColor(this.bgColor)
      .onTouch(e => {
        this.host.msgService.dragAndDropProxy?.updateTouchEvent(e);
        if (shouldSkipTouchDispatchForCompose(e)) {
          return;
        }
        this.requireController().dispatchTouchEvent(e, true);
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
  }

  private requireController(): InternalArkUIViewController {
    if (this.controller === undefined) {
      throw new Error('controller is undefined');
    }
    return this.controller as InternalArkUIViewController;
  }

  private requireLibraryName(): string {
    if (this.libraryName === undefined) {
      throw new Error('libraryName is undefined');
    }
    return this.libraryName;
  }

  /**
   * Register XComponent FrameNode as ExportTree Bind owner (composeId → NodeHandle).
   * Must run after XComponent attach; otherwise bindAccessibilityExportTree returns -10002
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

  /**
   * ArkUI FrameNode.hitTest, in window coordinates. Same rules as touch dispatch
   * (HitTestMode and stacking). It only adds a touch-chain candidate. It does not
   * choose the winner alone, so a hit on a parent Row does not drop a Checkbox
   * geometric candidate.
   */
  private tryGetFrameNodeFromHitTest(
    rootsFrontToBack: (FrameNode | null | undefined)[],
    targetX: number,
    targetY: number
  ): FrameNode | null {
    const globalPoint: Position = { x: targetX, y: targetY };
    for (const root of rootsFrontToBack) {
      if (!root) {
        continue;
      }
      const rootFn = root as InternalFrameNode;
      const hitTestFn = rootFn.hitTest;
      if (!hitTestFn) {
        continue;
      }
      let hit: FrameNode | null = null;
      try {
        hit = hitTestFn(globalPoint);
      } catch (_e) {
        continue;
      }
      if (hit) {
        const hfn = hit as InternalFrameNode;
        const hap = hfn.getAccessibilityProperty?.();
        if (!this.isAccessibilitySubtreeVisible(hap)) {
          continue;
        }
        if (!this.isAccessibilityPropertyVisibleToService(hap)) {
          continue;
        }
        const ht = hfn.getNodeType?.() || "";
        const hRect = this.frameNodeWindowHitRect(hfn);
        const idDesc = this.describeAccessibilityIdsForLog(hfn, hap);
        const hrStr = hRect
          ? `hitRect=LTRB(${hRect.l},${hRect.t},${hRect.r},${hRect.b})`
          : "hitRect=null";
        composeA11yHitConsoleInfo(
          `[ComposeA11yHitDebug] hitTest chain hit nodeType=${ht} ${idDesc} point=(${globalPoint.x},${globalPoint.y}) ${hrStr}`
        );
        return hit;
      }
    }
    return null;
  }

  /** The hitTest results are merged into the candidate pool, and pickBest is selected together with the collect results. */
  private appendHitTestBackedCandidate(hit: FrameNode, targetX: number, targetY: number, out: NativeHitCandidate[]): void {
    const ifn = hit as InternalFrameNode;
    const aprop = ifn.getAccessibilityProperty?.();
    if (!this.isAccessibilitySubtreeVisible(aprop)) {
      return;
    }
    if (!this.isAccessibilityPropertyVisibleToService(aprop)) {
      return;
    }
    const nodeTypeForHit = ifn.getNodeType?.() || "";
    if (!this.isNodeAccessibilitySelectable(aprop, nodeTypeForHit)) {
      return;
    }
    const hitRect = this.frameNodeWindowHitRect(ifn);
    if (!hitRect || !this.rectContainsPoint(hitRect, targetX, targetY)) {
      return;
    }
    const focusId = this.resolveAccessibilityFocusId(ifn, aprop);
    if (focusId <= 0) {
      return;
    }
    const area = (hitRect.r - hitRect.l) * (hitRect.b - hitRect.t);
    const typeRank = this.classifyArkUiNodeTypeRank(nodeTypeForHit);
    const depth = this.computeFrameNodeAncestorDepth(hit);
    const idDesc = this.describeAccessibilityIdsForLog(ifn, aprop);
    composeA11yHitConsoleInfo(
      `[ComposeA11yHitDebug] appendHitTestCandidate type=${nodeTypeForHit} ${idDesc} pickFocusId=${focusId} ` +
      `typeRank=${typeRank} rect=LTRB(${hitRect.l},${hitRect.t},${hitRect.r},${hitRect.b}) point=(${targetX},${targetY})`
    );
    out.push({ focusId: focusId, area: area, depth: depth, childIndex: 0, typeRank: typeRank });
  }

  private computeFrameNodeAncestorDepth(node: FrameNode): number {
    let depth = 0;
    let cur: FrameNode | null = node;
    const maxSteps = 256;
    while (cur !== null && depth < maxSteps) {
      depth++;
      cur = (cur as InternalFrameNode).getParent?.() ?? null;
    }
    return depth;
  }

  /**
   * When a "non-container" candidate has been hit (typeRank less than 40, aligned with Row/Column in classifyArkUiNodeTypeRank, etc. 40),
   * When a non-container candidate exists (typeRank below 40; Row and Column are 40),
   * drop pure layout containers so the pool does not fall through to the parent Row.
   * Inspector often shows that Row as id 45.
   */
  private pruneRedundantLayoutContainersFromHitCandidates(candidates: NativeHitCandidate[]): NativeHitCandidate[] {
    if (candidates.length === 0) {
      return candidates;
    }
    let hasNonContainer = false;
    for (let i = 0; i < candidates.length; i++) {
      if (candidates[i].typeRank < 40) {
        hasNonContainer = true;
        break;
      }
    }
    if (!hasNonContainer) {
      return candidates;
    }
    const out: NativeHitCandidate[] = [];
    for (let i = 0; i < candidates.length; i++) {
      const c = candidates[i];
      if (c.typeRank < 40) {
        out.push(c);
      }
    }
    return out.length > 0 ? out : candidates;
  }

  /**
   * When Kotlin findNodeIdAt is -1 and the best tree hit is only the default tier
   * plus a nearly full-screen shell, do not requestFocus. Otherwise focus lands on
   * the XComponent or CustomFrameNode (log id 19) and the reader treats the point as the root.
   */
  private shouldSuppressBlankSemanticsShellHandoff(cand: NativeHitCandidate): boolean {
    if (cand.typeRank !== 20) {
      return false;
    }
    const w = vp2px(this.xComponentWidth);
    const h = vp2px(this.xComponentHeight);
    if (w <= 0 || h <= 0) {
      return false;
    }
    const contentAreaPx = w * h;
    return cand.area >= contentAreaPx * 0.80;
  }

  /**
   * Accessibility hits: interactive components take precedence over Row/Column.
   * Ties in the same file use area, then depth, then child order.
   * When the same focusId has multiple duplicate roots, a better one is reserved.
   */
  private pickBestAccessibilityCandidate(candidates: NativeHitCandidate[]): NativeHitCandidate | undefined {
    if (candidates.length === 0) {
      return undefined;
    }
    const byId = new Map<number, NativeHitCandidate>();
    for (const c of candidates) {
      const prev = byId.get(c.focusId);
      if (!prev || c.typeRank < prev.typeRank ||
        (c.typeRank === prev.typeRank && c.area < prev.area) ||
        (c.typeRank === prev.typeRank && c.area === prev.area && c.depth > prev.depth)) {
        byId.set(c.focusId, c);
      }
    }
    const deduped: NativeHitCandidate[] = Array.from(byId.values());
    deduped.sort((a: NativeHitCandidate, b: NativeHitCandidate) => {
      if (a.typeRank !== b.typeRank) {
        return a.typeRank - b.typeRank;
      }
      if (a.area !== b.area) {
        return a.area - b.area;
      }
      if (a.depth !== b.depth) {
        return b.depth - a.depth;
      }
      return b.childIndex - a.childIndex;
    });
    return deduped[0];
  }

  private pickBestAccessibilityFocusId(candidates: NativeHitCandidate[]): number {
    const c = this.pickBestAccessibilityCandidate(candidates);
    return c !== undefined ? c.focusId : -1;
  }

  /**
   * Read GetAccessibilityId from the FrameNode host. Return -1 if it is missing or not positive.
   */
  private readFrameNodeHostAccessibilityId(ifn: InternalFrameNode): number {
    const fn = ifn.getAccessibilityId;
    if (typeof fn !== 'function') {
      return -1;
    }
    try {
      const v = fn();
      if (typeof v === 'number' && !Number.isNaN(v) && v > 0) {
        return v;
      }
    } catch (_e) {
    }
    return -1;
  }

  /**
   * Print every readable accessibility id source, to compare with the system log
   * (for example, whether a Checkbox is 46).
   */
  private describeAccessibilityIdsForLog(ifn: InternalFrameNode, aprop: InternalAccessibilityProperty | undefined): string {
    const uid = ifn.getUniqueId?.() ?? -1;
    const fnAid = this.readFrameNodeHostAccessibilityId(ifn);
    const fnStr = fnAid > 0 ? `fnAccId=${fnAid}` : 'fnAccId=na';
    if (!aprop) {
      const r = this.resolveAccessibilityFocusId(ifn, undefined);
      return `${fnStr} uniqueId=${uid} acc[field=na|get=na] resolveFocusId=${r} resolveSpace=${this.composeA11yIdSpaceLabel(r)} fieldSpace=na getSpace=na`;
    }
    const fieldVal = aprop.accessibilityId;
    const fieldStr = typeof fieldVal === 'number' && !Number.isNaN(fieldVal) ? `field=${fieldVal}` : `field=na(${typeof fieldVal})`;
    let getStr = 'get=na';
    let getNumForSpace = Number.NaN;
    const getter = aprop.getAccessibilityId;
    if (typeof getter === 'function') {
      try {
        const gv = getter();
        getStr = typeof gv === 'number' && !Number.isNaN(gv) ? `get=${gv}` : `get=na(${typeof gv})`;
        if (typeof gv === 'number' && !Number.isNaN(gv)) {
          getNumForSpace = gv;
        }
      } catch (_e) {
        getStr = 'get=err';
      }
    }
    const resolved = this.resolveAccessibilityFocusId(ifn, aprop);
    const fieldNum = typeof fieldVal === 'number' && !Number.isNaN(fieldVal) ? fieldVal as number : Number.NaN;
    const getSpaceStr = !Number.isNaN(getNumForSpace) ? `getSpace=${this.composeA11yIdSpaceLabel(getNumForSpace)}` : "getSpace=na";
    const fieldSpaceStr = !Number.isNaN(fieldNum) ? `fieldSpace=${this.composeA11yIdSpaceLabel(fieldNum)}` : "fieldSpace=na";
    return `${fnStr} uniqueId=${uid} acc[${fieldStr}|${getStr}] resolveFocusId=${resolved} resolveSpace=${this.composeA11yIdSpaceLabel(resolved)} ${fieldSpaceStr} ${getSpaceStr}`;
  }

  /**
   * SendAccessibilityEvent /System Accessibility Tree `accessibilityId` Alignment.
   * Order: FrameNode.getAccessibilityId(), then property.getAccessibilityId(),
   * then the property.accessibilityId field, then getUniqueId().
   */
  private resolveAccessibilityFocusId(ifn: InternalFrameNode, aprop: InternalAccessibilityProperty | undefined): number {
    const fromFrame = this.readFrameNodeHostAccessibilityId(ifn);
    if (fromFrame > 0) {
      return fromFrame;
    }
    if (aprop !== undefined && aprop !== null) {
      const propGetter = aprop.getAccessibilityId;
      if (typeof propGetter === 'function') {
        try {
          const gid = propGetter();
          if (typeof gid === 'number' && !Number.isNaN(gid) && gid > 0) {
            return gid;
          }
        } catch (_e) {
        }
      }
    }
    const aid = aprop?.accessibilityId;
    if (typeof aid === 'number' && aid > 0) {
      return aid;
    }
    return ifn.getUniqueId?.() ?? -1;
  }

  /**
   * Prefer accessibility getBounds. A child can have a useful accessibility rect
   * when layout measure is 0. Otherwise use position plus size.
   */
  private frameNodeWindowHitRect(ifn: InternalFrameNode): AxisAlignedWindowRect | null {
    const aprop = ifn.getAccessibilityProperty?.();
    const pos = ifn.getPositionToWindow?.();
    const size = ifn.getMeasuredSize?.();
    let layout: AxisAlignedWindowRect | null = null;
    if (pos && size) {
      const w = size.width as number;
      const h = size.height as number;
      if (w > 0 && h > 0) {
        const x = pos.x as number;
        const y = pos.y as number;
        const layoutRect: AxisAlignedWindowRect = { l: x, t: y, r: x + w, b: y + h };
        layout = layoutRect;
      }
    }
    const br = aprop?.getBounds?.();
    if (br !== undefined && br !== null) {
      const l = br.left as number;
      const t = br.top as number;
      const r = br.right as number;
      const b = br.bottom as number;
      if (r > l && b > t) {
        const boundsRect: AxisAlignedWindowRect = { l: l, t: t, r: r, b: b };
        if (!layout) {
          return boundsRect;
        }
        const la = (layout.r - layout.l) * (layout.b - layout.t);
        const ba = (r - l) * (b - t);
        if (la <= 1e-3 || ba < la * 0.85) {
          return boundsRect;
        }
      }
    }
    return layout;
  }

  private rectContainsPoint(r: AxisAlignedWindowRect, x: number, y: number): boolean {
    return x >= r.l && x <= r.r && y >= r.t && y <= r.b;
  }

  /** The smaller the value, the more accessible the focus target should be as a "direct operation" */
  private classifyArkUiNodeTypeRank(nodeType: string): number {
    const t = (nodeType || "").toLowerCase();
    if (t.includes("checkbox") || t.includes("toggle")) {
      return 0;
    }
    if (t.includes("radio")) {
      return 0;
    }
    if (t.includes("button")) {
      return 1;
    }
    if (t.includes("slider") || t.includes("stepper") || t.includes("rating") || t.includes("select")) {
      return 2;
    }
    if (t.includes("textinput") || t.includes("textarea") || t.includes("search")) {
      return 2;
    }
    if (t.includes("picker")) {
      return 3;
    }
    if (t === "text" || t.includes("marquee") || t.includes("span")) {
      return 5;
    }
    if (t.includes("image")) {
      return 8;
    }
    if (t.includes("row") || t.includes("column") || t.includes("stack") || t.includes("flex") ||
      t.includes("scroll") || t.includes("list") || t.includes("grid") || t.includes("swiper") ||
      t.includes("relative") || t.includes("blank") || t.includes("waterflow")) {
      return 40;
    }
    return 20;
  }

  private collectNativeAccessibilityHits(
    node: FrameNode,
    targetX: number,
    targetY: number,
    depth: number,
    childIndex: number,
    out: NativeHitCandidate[]
  ): void {
    if (!node) {
      return;
    }
    const ifn = node as InternalFrameNode;
    const aprop = ifn.getAccessibilityProperty?.();
    if (!this.isAccessibilitySubtreeVisible(aprop)) {
      return;
    }
    if (!this.isAccessibilityPropertyVisibleToService(aprop)) {
      return;
    }

    const isGroup = this.readAccessibilityGroup(aprop);
    const count = ifn.getChildrenCount?.() || 0;
    for (let i: number = 0; i < count; i++) {
      const child: FrameNode | null = ifn.getChild?.(i) ?? null;
      if (!child) {
        continue;
      }
      this.collectNativeAccessibilityHits(child, targetX, targetY, depth + 1, i, out);
    }

    // Child nodes participate in hits first (avoid a parent blocking a child when accessibilityGroup is included).
    // Leaves without position or size may still have only accessibility bounds, so they cannot be advanced;
    // in that case, fall back to accessibilityGroup.
    const hitRect = this.frameNodeWindowHitRect(ifn);
    const inside = hitRect !== null && this.rectContainsPoint(hitRect, targetX, targetY);
    const hitArea = hitRect ? (hitRect.r - hitRect.l) * (hitRect.b - hitRect.t) : 0;
    const nodeType = ifn.getNodeType?.() || "";
    const typeRank = this.classifyArkUiNodeTypeRank(nodeType);
    const idDesc = this.describeAccessibilityIdsForLog(ifn, aprop);
    const posProbe = ifn.getPositionToWindow?.();
    const sizeProbe = ifn.getMeasuredSize?.();
    const posStr = posProbe ? `posWin=(${posProbe.x},${posProbe.y})` : "posWin=null";
    const sizeStr = sizeProbe ? `meas=(${sizeProbe.width}x${sizeProbe.height})` : "meas=null";
    const rectStr = hitRect ? `hitRect=LTRB(${hitRect.l},${hitRect.t},${hitRect.r},${hitRect.b})` : "hitRect=null";
    const sel = this.isNodeAccessibilitySelectable(aprop, nodeType);
    let poolTag = "pool=skip";
    if (inside && isGroup && sel) {
      const fid = this.resolveAccessibilityFocusId(ifn, aprop);
      poolTag = fid > 0 ? `pool=group focusId=${fid}` : "pool=group_bad_focusId";
    } else if (inside && !isGroup && sel) {
      const fid = this.resolveAccessibilityFocusId(ifn, aprop);
      poolTag = fid > 0 ? `pool=flat focusId=${fid}` : "pool=flat_bad_focusId";
    } else if (inside && !sel) {
      poolTag = "pool=skip_not_selectable";
    } else if (!inside && hitRect !== null) {
      poolTag = "pool=skip_outside_rect";
    } else if (!inside) {
      poolTag = "pool=skip_no_rect";
    }
    this.composeA11yHitDebugLog(
      `[ComposeA11yHitDebug] probe type=${nodeType} depth=${depth} childIdx=${childIndex} ${idDesc} ` +
      `group=${isGroup} ${posStr} ${sizeStr} ${rectStr} inside=${inside} sel=${sel} ${poolTag} point=(${targetX},${targetY})`
    );

    if (inside && isGroup && this.isNodeAccessibilitySelectable(aprop, nodeType)) {
      const focusId = this.resolveAccessibilityFocusId(ifn, aprop);
      if (focusId > 0) {
        out.push({ focusId: focusId, area: hitArea, depth: depth, childIndex: childIndex, typeRank: typeRank });
      }
    } else if (inside && !isGroup && this.isNodeAccessibilitySelectable(aprop, nodeType)) {
      const focusId = this.resolveAccessibilityFocusId(ifn, aprop);
      if (focusId > 0) {
        out.push({ focusId: focusId, area: hitArea, depth: depth, childIndex: childIndex, typeRank: typeRank });
      }
    }
  }

  private readAccessibilityLevel(prop: InternalAccessibilityProperty | undefined): string {
    if (!prop) {
      return 'auto';
    }
    const fromGetter = prop.getAccessibilityLevel?.();
    if (typeof fromGetter === 'string' && fromGetter.length > 0) {
      return fromGetter.toLowerCase();
    }
    if (typeof prop.accessibilityLevel === 'string' && prop.accessibilityLevel.length > 0) {
      return prop.accessibilityLevel.toLowerCase();
    }
    return 'auto';
  }

  private readAccessibilityGroup(prop: InternalAccessibilityProperty | undefined): boolean {
    if (!prop) {
      return false;
    }
    const fromGetter = prop.getAccessibilityGroup?.();
    if (typeof fromGetter === 'boolean') {
      return fromGetter;
    }
    return prop.accessibilityGroup === true;
  }

  /** false: the whole subtree is excluded from accessibility hits (no-hide-descendants). */
  private isAccessibilitySubtreeVisible(prop: InternalAccessibilityProperty | undefined): boolean {
    const level = this.readAccessibilityLevel(prop);
    return level !== 'no-hide-descendants';
  }

  /**
   * Whether this node can be an accessibility hit on its own.
   * accessibilityLevel "no" normally means the hit passes through. Some SDK and mixed
   * layouts still mark Checkbox and similar controls as "no", which disagrees with
   * the system tree, so those control types stay in the handoff candidates.
   */
  private isNodeAccessibilitySelectable(prop: InternalAccessibilityProperty | undefined, nodeType: string): boolean {
    const level = this.readAccessibilityLevel(prop);
    if (level === 'no-hide-descendants') {
      return false;
    }
    if (level !== 'no') {
      return true;
    }
    return this.isInteractiveArkUiControlNodeType(nodeType);
  }

  /** Interactable native controls related to handoff (getNodeType string, case-insensitive) */
  private isInteractiveArkUiControlNodeType(nodeType: string): boolean {
    const t = (nodeType || "").toLowerCase();
    return t.includes("checkbox") || t.includes("toggle") || t.includes("switch") || t.includes("radio") ||
      t.includes("button") || t.includes("slider") || t.includes("stepper") || t.includes("rating") ||
      t.includes("textinput") || t.includes("textarea") || t.includes("search") || t.includes("select") ||
      t.includes("picker");
  }

  /**
   * Excluded if the accessibility attribute layer explicitly declares "invisible"; retained if not declared (FrameNode geometry/mount state is not treated as accessibility visibility).
   * Complementary to accessibilityLevel (no / no-hide-descendants); the latter does pruning first at the caller.
   */
  private isAccessibilityPropertyVisibleToService(aprop: InternalAccessibilityProperty | undefined): boolean {
    if (aprop !== undefined && aprop !== null) {
      if (aprop.isVisible === false) {
        return false;
      }
      const getVis = aprop.getVisible;
      if (typeof getVis === 'function') {
        try {
          if (!getVis()) {
            return false;
          }
        } catch (_e) {
        }
      }
    }
    return true;
  }

  private getUIAbilityContext(): common.UIAbilityContext {
    const hostContext = this.getUIContext()?.getHostContext?.();
    if (hostContext) {
      return hostContext as common.UIAbilityContext;
    }
    return getContext() as common.UIAbilityContext;
  }
}
