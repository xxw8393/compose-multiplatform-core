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
import { AccessibilityStateManager } from '../compose/accessibility/AccessibilityStateManager';
import { MediaQueryProxy } from '../compose/mediaquery/MediaQueryProxy';
import { ComposeComponentHost, ComposeLifecycleMode } from '../compose/ComposeComponentHost';
import { RenderFrameManager } from '../compose/ComposeNode';
import { displaySync } from '@kit.ArkGraphics2D';
import { FoldDisplayHandler } from '../compose/window/FoldDisplayHandler';
import { dispatchAxisToCompose } from '../compose/input/InputFallbackDispatcher';
import { buildComposeMouseDispatchPayload, shouldSkipTouchDispatchForCompose } from '../compose/input/MouseEventBridge';
import { cacheRendererBackendId } from '../compose/RendererBackendState';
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

/** 窗口坐标系下的轴对齐命中矩形（ArkTS 要求显式接口，禁止匿名对象类型） */
interface AxisAlignedWindowRect {
  l: number;
  t: number;
  r: number;
  b: number;
}

interface InternalAccessibilityProperty {
  /** 运行时可能未赋值；与 getAccessibilityId 并存时以日志同时打出便于对照系统 a11y 树 */
  accessibilityId?: number;
  getBounds?(): InternalRect;
  /** 部分 SDK 仅通过 getter 暴露无障碍 element id */
  getAccessibilityId?(): number;
  /** 与声明式 .accessibilityLevel() 对齐；不同 SDK 可能仅暴露其一 */
  accessibilityLevel?: string;
  /** 若运行时以 getter 形式提供 */
  getAccessibilityLevel?(): string;
  accessibilityGroup?: boolean;
  getAccessibilityGroup?(): boolean;
  /** 若无障碍属性层单独暴露可见性（与布局 visibility 互补） */
  isVisible?: boolean;
  getVisible?(): boolean;
}

interface NativeHitCandidate {
  /** 传给 requestFocusForAccessibility：优先 accessibilityId，否则 uniqueId */
  focusId: number;
  area: number;
  depth: number;
  childIndex: number;
  /** 越小越优先（交互控件优先于 Row/Column 等容器） */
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
   * 与 ace_engine `FrameNode::GetAccessibilityId()` 对齐（无障碍 element id）；部分 SDK 类型声明未列出但运行期可能存在。
   * 优先于 `getAccessibilityProperty().accessibilityId` / `getUniqueId()` 用于 `requestFocusForAccessibility`。
   */
  getAccessibilityId?(): number;
  /**
   * ArkUI 在窗口坐标下按与触摸派发一致的规则解析命中节点（HitTestMode、叠放/z-order 等）。
   * 部分版本未在类型上导出；运行期若不存在则走几何遍历兜底。
   */
  hitTest?(globalPoint: Position): FrameNode | null;
}

interface InternalUIContext {
  getFrameNodeByUniqueId(id: number): FrameNode | null;
  /** ExportTree Bind owner：XComponent attach 后解析其 FrameNode（API 视 SDK 而定） */
  getAttachedFrameNodeById?(id: string): FrameNode | null | undefined;
  getFrameNodeById?(id: string): FrameNode | null | undefined;
}

/**
 * 无障碍命中 / handoff 相关调试输出总开关（本文件内 ComposeA11yHitDebug、handoff、hitTest 等）。
 * - 实现为 `console.info`，未直接 import `@ohos.hilog`；在 HarmonyOS 上一般由运行时转发到 HiLog。
 * - 设为 false 可一次性关闭上述输出；`ComposeA11y Search Error` 仍走 `console.error`，不受此项影响。
 */
const COMPOSE_A11Y_HIT_DEBUG_ENABLED = false;

/**
 * 为 true：开启 Compose 无障碍命中测试向原生 ArkUI 节点的“移交（Handoff）”逻辑。
 * 适用于 Compose 与原生 ArkUI 混排的“三明治”布局。
 * 为 false：仅支持 Compose 内部节点的无障碍探索，不向底层原生节点穿透。
 */
const COMPOSE_A11Y_ENABLE_HYBRID_HANDOFF = false;

/** 单次无障碍 hover 命中调试：FrameNode 与悬停点坐标对照（日志条数上限，避免刷屏；仅当 COMPOSE_A11Y_HIT_DEBUG_ENABLED 为 true 时生效） */
const COMPOSE_A11Y_HIT_DEBUG_MAX_LINES = 800;

function composeA11yHitConsoleInfo(message: string): void {
  if (!COMPOSE_A11Y_HIT_DEBUG_ENABLED) {
    return;
  }
  console.info(message);
}

/** 与 Kotlin notifyPageChanged rf 偏移（1e9）一致：≥ 视为 CMP 编码 id，否则为原生/FrameNode 小整数空间 */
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
  private accessibilityStateManager: AccessibilityStateManager | null = null;
  private mediaQueryProxy: MediaQueryProxy | null = null;
  private lastHandoffTime: number = 0;
  private a11yHitDebugLogRemaining: number = 0;
  private lastHoverX: number = -1;
  private lastHoverY: number = -1;
  private lastFullScanTime: number = 0;
  private hostInitialized: boolean = false;
  /** 已知有效的原生节点 ID 缓存，用于加速 Fallback 扫描 */
  private knownNativeIds: Set<number> = new Set();
  /** ExportTree Bind owner（XComponent FrameNode）是否已写入 g_nodeHandles */
  private accessibilityOwnerFrameNodeRegistered: boolean = false;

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

  /** 区分宿主原生无障碍 id 与 CMP 虚拟节点编码（大数），与 Kotlin 侧日志对齐 */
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

    this.accessibilityStateManager = new AccessibilityStateManager(this.host.msgService.messenger, this.host.lifecycle, abilityCtx.abilityInfo.bundleName);
    this.mediaQueryProxy = new MediaQueryProxy(this.host.msgService.messenger);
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
    this.frameMgr?.onDispose();
    this.frameMgr = undefined;
    ctrl.aboutToDisappear();
    // SkiaRender-specific cleanup
    this.host.msgService.clearDragBuilders();
    this.composeSizeProxy?.unregisterSizeChange();
    this.foldDisplayHandler?.destroy();
    this.host.unregisterScreenChange(this);
    this.accessibilityStateManager?.aboutToDisappear();
    this.host.onDisappear();
    this.composeSizeProxy = null;
    this.foldDisplayHandler = null;
    this.accessibilityStateManager = null;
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
            // ExportTree Bind needs owner in g_nodeHandles; Skia Provider 走 XComponent 直取，
            // 但 BindExportTree 仍依赖 composeId → FrameNode 登记，否则恒 -10002 进不了 OS。
            this.registerAccessibilityOwnerFrameNode('onAttach');
          })
          .onAreaChange((oldArea: Area, newArea: Area) => {
            // Synchronize global window offset to CMP for correct accessibility bounds mapping.
            // This is critical for mixed "sandwich" layouts where XComponent is not at (0,0).
            this.componentGlobalX = newArea.globalPosition.x as number;
            this.componentGlobalY = newArea.globalPosition.y as number;
            this.host.reportCoordinateOffsets(this.componentId);

            this.host.msgService.messenger.send("compose.ui:WindowInsets.refreshAll", "");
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
              // 优化 1：跳动过滤 (Movement Threshold)
              // 如果位移非常微小（< 3vp），认为目标未变，跳过此次重算。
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
                /** 为 true 表示 [nativeId] 来自 uniqueId 扫描，而非树遍历 pickBest（抑制逻辑仅针对后者） */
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

                  // 优化 2：优先扫描已知 ID (Cache Scan)
                  this.knownNativeIds.forEach((id) => {
                    const node = ctx.getFrameNodeByUniqueId(id);
                    if (!node) {
                      this.knownNativeIds.delete(id); // 失效清理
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

                  // 优化 3：限频全量扫描 (Throttled Fallback Scan)
                  // 仅在缓存未命中的情况下，且距离上次全量扫描超过 1s 时才执行 3.1 万次轮询。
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

                        // 发现新有效节点，存入缓存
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

                // findNodeIdAt=-1：语义空白/仅根被抑制时，树遍历常只剩全屏 CustomFrameNode（typeRank=20），
                // pickBest 会落到 XComponent 壳 id（如 19）→ 读屏表现为 root 抢焦；真·原生控件应走 uniqueId 扫描分支。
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
   * ArkUI FrameNode.hitTest（窗口坐标）：与触摸派发链一致（HitTestMode、叠放等）。
   * 仅用于向候选池追加一条「触摸链」参考，不单独定终选，避免命中父 Row 时跳过 Checkbox 等几何候选。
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

  /** 将 hitTest 结果并入候选池，与 collect 结果一起经 pickBest 择优 */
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
   * 当已命中「非容器」候选（typeRank 小于 40，与 classifyArkUiNodeTypeRank 中 Row/Column 等 40 对齐）时，
   * 去掉纯布局容器（typeRank 大于等于 40），避免与 Row（Inspector 常见 id=45）同池竞争时仍落到父容器。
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
   * 当 Compose 语义未命中（Kotlin findNodeIdAt=-1）且树遍历最优解仅为「默认档 + 接近整屏」的壳节点时，
   * 不向系统 requestFocus：否则会聚焦 XComponent/CustomFrameNode（日志里常见 id=19），读屏像点在 root。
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
   * 无障碍命中：交互类组件优先于 Row/Column 等容器；同档再按面积、深度、子序打破平局。
   * 同一 focusId 多根重复时保留更优一条。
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
   * 从 FrameNode 宿主读取无障碍 element id（`GetAccessibilityId`）；不存在或非正数时返回 -1。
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
   * 打印当前节点无障碍 id 的所有可读来源，用于对照系统日志里的 accessibilityId（例如 Checkbox 是否为 46）。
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
   * 与 SendAccessibilityEvent / 系统无障碍树 `accessibilityId` 对齐。
   * 顺序：FrameNode.getAccessibilityId() → property.getAccessibilityId() → property.accessibilityId 字段 → getUniqueId()。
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
   * 命中矩形：优先无障碍 getBounds（部分子控件布局测量为 0 时仍可有有效无障碍区域），否则 position+size。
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

  /** 数值越小越应作为「直接操作」的无障碍焦点目标 */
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

    // 子节点先参与命中（含 accessibilityGroup 时避免父挡子）。无 position/size 的叶子仍可能仅有无障碍 bounds，不可提前 return。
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

  /** false：整棵子树不参与无障碍命中（no-hide-descendants） */
  private isAccessibilitySubtreeVisible(prop: InternalAccessibilityProperty | undefined): boolean {
    const level = this.readAccessibilityLevel(prop);
    return level !== 'no-hide-descendants';
  }

  /**
   * 当前节点是否可作为独立无障碍命中目标。
   * accessibilityLevel 为 no 时默认穿透；但部分 SDK/混排下 Checkbox 等交互控件仍会被标为 no，
   * 与系统无障碍树不一致，故对典型控件类型仍允许参与 handoff 候选。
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

  /** 与 handoff 相关的可交互原生控件（getNodeType 字符串，大小写不敏感） */
  private isInteractiveArkUiControlNodeType(nodeType: string): boolean {
    const t = (nodeType || "").toLowerCase();
    return t.includes("checkbox") || t.includes("toggle") || t.includes("switch") || t.includes("radio") ||
      t.includes("button") || t.includes("slider") || t.includes("stepper") || t.includes("rating") ||
      t.includes("textinput") || t.includes("textarea") || t.includes("search") || t.includes("select") ||
      t.includes("picker");
  }

  /**
   * 无障碍属性层显式声明「不可见」时排除；未声明则保留（不把 FrameNode 几何/挂载状态当无障碍可见性）。
   * 与 accessibilityLevel（no / no-hide-descendants）互补；后者在调用方先做整枝裁剪。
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
