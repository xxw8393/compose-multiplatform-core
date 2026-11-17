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

import { BuilderNode, NodeContent, UIContext } from '@kit.ArkUI'
import { FrameNode, RenderNode } from '@ohos.arkui.node'
import { deviceInfo } from '@kit.BasicServicesKit'
import { ArkUIView } from '../compose/ArkUIView'
import { ArkUINode } from '../compose/ArkUINode'
import { getRendererBackendId, FUSION_BACKEND_ID } from '../compose/RendererBackendState'

const FULL_SIZE = '100%'

// [API17 compat] Nested scroll uses Scroller.contentSize() (@since 22). Below this API the feature
// is turned off so the HAR compiles on lower SDKs and low-end devices fall back to native ArkUI
// scrolling (= behaviour before the nested-scroll feature).
// Set to 23: although contentSize() is nominally @since 22, some early API 22 SDK builds ship
// without it, so 22 is not safe. 23 keeps the feature on for API 23+ (incl. current test devices)
// while guarding 22-and-below.
const MIN_NESTED_SCROLL_API: number = 23

// Runtime renderer backend id for fusion-renderer (see RendererBackendState). The nested-scroll
// driver (consumeOuterScroll / scroller.scrollBy) is fusion-only; under skia it is a NoOp.

/**
 * [API17 compat] Whether the fusion nested-scroll feature is enabled on this device. Single source
 * of truth for the gate on the ETS side — apps that must configure their own inner scrollable (e.g.
 * `enableScrollInteraction(false)` for C→A, a component attribute the core can't reach) should
 * consult this instead of hardcoding, so the inner keeps native scrolling when the feature is off.
 *
 * **Backend-aware**: the fusion nested-scroll driver is a NoOp under skia, so gating (disabling the
 * inner's native scroll interaction) only makes sense on the fusion backend. Under skia
 * (backendId === 0) or before the backend is known (-1, no Compose engine attached yet) this returns
 * false, so the inner ArkTS scrollable keeps its native scroll and is not frozen. Mirrors the Kotlin
 * `isNestedScrollEnabledByApi()` plus the runtime backend check.
 */
export function isFusionNestedScrollEnabledByApi(): boolean {
  return getRendererBackendId() === FUSION_BACKEND_ID && deviceInfo.sdkApiVersion >= MIN_NESTED_SCROLL_API
}

type MapFrameNodePosFn = (rootNodeId: number, extNodeId: number, x: number, y: number) => number[]

/**
 * Result type for [FusionInteropArkUIView.handleNestedScroll]. ArkTS strict-mode forbids
 * inline object literal types, hence the named interface.
 */
export interface NestedScrollFrameResult {
  offsetRemain: number
}

/**
 * Fusion-renderer interop variant: wraps base ArkUIView in an outer FrameNode so that
 * Compose's OHRenderNode tree can issue CLEAR_CHILDREN/APPEND_CHILD ops against the outer
 * node without tearing down the BuilderNode subtree managed by the base class.
 *
 * Also adds rootNodeId / extNodeId / mapFrameNodePos for cross-tree touch projection,
 * and nested-scroll bridging hooks (callbacks set by Kotlin via NAPI in [installFusionNestedScroll]).
 */
export class FusionInteropArkUIView extends ArkUIView {
  private outerFrameNode: FrameNode | null = null
  rootNodeId: number = -1
  extNodeId: number = -1
  mapFrameNodePos: MapFrameNodePosFn | null = null

  // Nested-scroll callbacks: registered by Kotlin (FusionNestedScrollSupport) via NAPI.
  // These are JS function properties on `jsArkUIViewRef`, declared here so ArkTS
  // strict-mode lets us call them from [handleNestedScroll].
  onNestedPreScroll?: (dy: number) => number
  onNestedPostScroll?: (dyConsumed: number, dyUnconsumed: number) => void
  // Auto-detected viewport height (used when caller doesn't provide an explicit value).
  private nestedScrollViewHeight: number = -1
  private nestedScrollExpectedY: number = -1

  // [C→A driver] Registered inner ArkTS Scroller. The outer Compose LazyColumn drives it per-frame
  // via [driveInnerScroll] (called from the Kotlin NestedScrollConnection.onPreScroll). The inner
  // List must set enableScrollInteraction(false) so it neither self-scrolls nor edge-damps; the
  // outer Compose owns the gesture + fling and feeds the un-damped delta here.
  private nsDriverScroller: Scroller | null = null

  /** Register the inner ArkTS Scroller. viewHeight in vp (for canConsume edge math). */
  setNestedScrollDriver(scroller: Scroller, viewHeight: number): void {
    // [API17 compat] Feature off below MIN_NESTED_SCROLL_API: leave the driver unregistered so
    // driveInnerScroll never touches contentSize() (@since 22). Defensive — the outer connection is
    // also NoOp below the gate, so driveInnerScroll wouldn't be reached anyway.
    if (deviceInfo.sdkApiVersion < MIN_NESTED_SCROLL_API) return
    this.nsDriverScroller = scroller
    if (viewHeight >= 0) this.nestedScrollViewHeight = viewHeight
  }

  /**
   * Drive the inner scroller by [dyVp] (un-damped, from the outer Compose's onPreScroll), inner-first:
   * scroll only what the inner can consume in this direction, return that consumed amount (vp).
   * The outer LazyColumn scrolls the remainder (available − consumed).
   *
   * Sign convention: [composeDyVp] is in **Compose's onPreScroll convention** (positive = content
   * moves toward top / finger swipes down). ArkUI Scroller / handleNestedScroll use the OPPOSITE
   * (positive offset = content pushed up / finger up), so we negate at the boundary: convert in,
   * compute canConsume in ArkUI convention, scrollBy, and negate the consumed back to Compose
   * convention for the return value (so the connection's remainder math stays consistent).
   */
  driveInnerScroll(composeDyVp: number): number {
    const scroller = this.nsDriverScroller
    if (scroller == null) return 0
    const arkDy: number = -composeDyVp  // Compose → ArkUI offset convention
    const currentY: number = scroller.currentOffset().yOffset
    // contentSize() is @since 22; access via ESObject so the typed reference doesn't break ArkTS
    // compilation on < 22 SDKs (mirrors handleNestedScroll). driveInnerScroll is only reached when the
    // outer C2A connection is active, which itself is API-gated (>= MIN_NESTED_SCROLL_API), so this is
    // never invoked at runtime on a device below the gate.
    const dynScroller: ESObject = scroller
    const contentHeight: number = dynScroller.contentSize().height
    const vh: number = this.nestedScrollViewHeight
    let canConsume: number = arkDy
    if (arkDy > 0) {
      if (vh >= 0) {
        const maxScrollOffset: number = contentHeight - vh
        canConsume = Math.min(arkDy, Math.max(0, maxScrollOffset - currentY))
      }
    } else if (arkDy < 0) {
      canConsume = Math.max(arkDy, -currentY)
    }
    if (Math.abs(canConsume) > 0.001) {
      scroller.scrollBy(0, canConsume)
    }
    return -canConsume  // ArkUI → Compose convention for the onPreScroll return
  }

  constructor(context: UIContext, name: string, parameter: Object) {
    super(context, name, parameter)
    this.outerFrameNode = new FrameNode(context)
    this.outerFrameNode.appendChild(this)
  }

  /**
   * Nested-scroll handler. ArkUI scrollables (List/Scroll/Grid) call this from
   * `onScrollFrameBegin` to delegate the unconsumed portion of the frame's scroll
   * delta to the outer Compose container via [onNestedPostScroll].
   *
   * **Vertical-only.** [offsetY] is the y-axis scroll delta in vp; horizontal nested
   * scroll is not supported yet (the current Compose ↔ ArkUI nested-scroll plumbing
   * — `ArkUIParentScrollBridge.scrollByVp(0, dy)`, ArkTS `Scroller` shape, the
   * `(dyConsumed, dyUnconsumed)` callback signature — is single-axis). Horizontal
   * support would require either an `axis` parameter or a parallel
   * `handleHorizontalNestedScroll` method; see local-docs/nested-scroll-design.md §7.
   *
   * Auto-detects viewport height from `Scroller.isAtEnd()` and frame-to-frame tracking
   * if [viewHeight] is not provided; passing the explicit value makes the first fling
   * to-edge precise from the start.
   */
  handleNestedScroll(scroller: Scroller, offsetY: number, viewHeight: number = -1): NestedScrollFrameResult {
    // [API17 compat] Feature off below MIN_NESTED_SCROLL_API: pass the whole frame to the outer
    // scrollable (native scroll), and never reach contentSize() (@since 22) at runtime.
    if (deviceInfo.sdkApiVersion < MIN_NESTED_SCROLL_API) {
      return { offsetRemain: offsetY }
    }
    const currentY: number = scroller.currentOffset().yOffset
    // contentSize() is @since 22; access via ESObject so the typed reference doesn't break ArkTS
    // compilation on SDKs whose Scroller.d.ts predates it (the gate above guards the runtime call).
    const dynScroller: ESObject = scroller
    const contentHeight: number = dynScroller.contentSize().height

    if (viewHeight >= 0) {
      this.nestedScrollViewHeight = viewHeight
    }
    if (this.nestedScrollViewHeight < 0 && scroller.isAtEnd()) {
      this.nestedScrollViewHeight = contentHeight - currentY
    }
    if (this.nestedScrollViewHeight < 0 && this.nestedScrollExpectedY > 0 &&
      currentY < this.nestedScrollExpectedY - 0.5) {
      this.nestedScrollViewHeight = contentHeight - currentY
    }

    let canConsume: number = offsetY
    if (offsetY > 0) {
      if (this.nestedScrollViewHeight >= 0) {
        const maxScrollOffset: number = contentHeight - this.nestedScrollViewHeight
        canConsume = Math.min(offsetY, Math.max(0, maxScrollOffset - currentY))
      }
    } else if (offsetY < 0) {
      canConsume = Math.max(offsetY, -currentY)
    }

    this.nestedScrollExpectedY = offsetY > 0 ? currentY + canConsume : -1

    const unconsumed: number = offsetY - canConsume
    if (Math.abs(unconsumed) > 0.5 && this.onNestedPostScroll) {
      this.onNestedPostScroll(-vp2px(canConsume), -vp2px(unconsumed))
    }

    return { offsetRemain: canConsume }
  }

  setStopPropagation() {
    this.commonAttribute.onTouch(e => {
      e.stopPropagation()
    })
  }

  onTouchEvent(e: TouchEvent): boolean {
    if (this.mapFrameNodePos == null) return false
    mapTouchEventToFrameNodePos(e, this.rootNodeId, this.extNodeId, this.mapFrameNodePos)
    return this.builderNode.postTouchEvent(e)
  }

  getRenderNode(): RenderNode | null {
    return this.outerFrameNode?.getRenderNode() ?? super.getRenderNode()
  }

  getFrameNode(): FrameNode {
    return this.outerFrameNode ?? this
  }

  /**
   * Fusion wraps the base ArkUIView in [outerFrameNode] (see constructor). The base class only
   * knows how to tear down itself + its BuilderNode; it never touches this wrapper. Without this
   * override the `outerFrameNode -> this` edge (and `this.outerFrameNode` field) keeps the whole
   * ArkUIView -> builderNode -> @Component subtree alive after dispose(), so the embedded
   * @Component's aboutToDisappear only fires on a later GC (seconds after onRelease).
   *
   * Detach this from the wrapper and drop fusion-specific NAPI callbacks first, then run the base
   * teardown (which cuts the @Component reference cycles and disposes the BuilderNode), so the
   * @Component is reclaimed synchronously here instead of "much later".
   */
  dispose() {
    this.outerFrameNode?.removeChild(this)

    // NAPI callbacks registered by Kotlin (FusionNestedScrollSupport / touch projection). Clearing
    // them removes any closure that could keep this instance reachable.
    this.mapFrameNodePos = null
    this.onNestedPreScroll = undefined
    this.onNestedPostScroll = undefined
    this.nsDriverScroller = null

    super.dispose()

    this.outerFrameNode = null
  }
}

/**
 * Fusion-renderer native CAPI variant: the embedded view is a CAPI ArkUI_NodeHandle
 * mounted via NodeContent. Lives outside the ArkUIView interop builder pipeline, so
 * extends [ArkUINode] directly instead of [ArkUIView].
 */
export class FusionNativeArkUIView extends ArkUINode {
  nodeContent: NodeContent = new NodeContent()
  private nativeBuilderNode: BuilderNode<[FullSizeContentBuilderArgs]>
  private outerFrameNode: FrameNode

  rootNodeId: number = -1
  extNodeId: number = -1
  mapFrameNodePos: MapFrameNodePosFn | null = null

  // Disallow-intercept reverse channel: NAPI lambda set by Kotlin
  // (PointerInteropFilterFusion). When the inner BuilderNode's PanGestureDetector
  // recognises a pan, [requestDisallowInterceptTouchEvent] routes through this callback
  // to flip filter.disallowIntercept on the Compose side.
  onRequestDisallowInterceptTouchEvent?: (disallowIntercept: boolean) => void

  constructor(context: UIContext) {
    super(context)
    this.nativeBuilderNode = new BuilderNode(context)
    // Pass a callback closure instead of `this` — capturing `this` inside the builder
    // args object would form Holder→builderNode→args.holder→Holder, which leaks the
    // native FrameNode (BuilderNode's child) past its expected lifetime in cases where
    // the ArkTS container detaches without calling [dispose].
    this.nativeBuilderNode.build(wrapBuilder(FullSizeContentBuilder), {
      rootSlot: this.nodeContent,
      onRequestDisallowIntercept: (disallow: boolean): void => this.requestDisallowInterceptTouchEvent(disallow),
    })
    const nativeFrameNode = this.nativeBuilderNode.getFrameNode()
    if (nativeFrameNode == null) {
      throw new Error('FusionNativeArkUIView nativeBuilderNode.getFrameNode() returned null')
    }
    nativeFrameNode.commonAttribute.width(FULL_SIZE).height(FULL_SIZE)
    this.appendChild(nativeFrameNode)
    this.outerFrameNode = new FrameNode(context)
    this.outerFrameNode.commonAttribute.width(FULL_SIZE).height(FULL_SIZE)
    this.outerFrameNode.appendChild(this)
  }

  setStopPropagation() {
    this.commonAttribute.onTouch(e => {
      e.stopPropagation()
    })
  }

  onTouchEvent(e: TouchEvent): boolean {
    if (this.mapFrameNodePos == null) return false
    mapTouchEventToFrameNodePos(e, this.rootNodeId, this.extNodeId, this.mapFrameNodePos)
    return this.nativeBuilderNode.postTouchEvent(e)
  }

  /**
   * Mirrors [ArkUIView.requestDisallowInterceptTouchEvent]: invoked from ArkTS-side
   * PanGestureDetector inside FullSizeContentBuilder when a pan is recognised. Routes to
   * the NAPI callback set by Kotlin, which in turn flips Compose-filter disallowIntercept.
   */
  requestDisallowInterceptTouchEvent(disallowIntercept: boolean) {
    this.onRequestDisallowInterceptTouchEvent?.(disallowIntercept)
  }

  getRenderNode(): RenderNode | null {
    return this.outerFrameNode.getRenderNode()
  }

  getFrameNode(): FrameNode {
    return this.outerFrameNode
  }

  dispose() {
    this.outerFrameNode?.removeChild(this)
    super.dispose()
    this.nativeBuilderNode.dispose()
  }
}

function mapTouchEventToFrameNodePos(
  e: TouchEvent, rootNodeId: number, extNodeId: number, mapFn: MapFrameNodePosFn
): void {
  // BuilderNode.postTouchEvent rebuilds the native ArkUI_UIInputEvent from the full
  // touches array, while some ArkUI recognizers consume changedTouches. Mapping only
  // changedTouches therefore gives those two consumers different coordinate spaces:
  // ordinary ArkUI controls can still click, but native consumers such as Lynx perform
  // hit testing with the unprojected touches coordinates and never acquire a target.
  //
  // A TouchObject can be shared by both arrays, so track object identity to avoid
  // projecting the same point twice.
  const mappedTouches: TouchObject[] = []
  mapTouchObjectsToFrameNodePos(e.touches, rootNodeId, extNodeId, mapFn, mappedTouches)
  mapTouchObjectsToFrameNodePos(e.changedTouches, rootNodeId, extNodeId, mapFn, mappedTouches)
}

function mapTouchObjectsToFrameNodePos(
  touches: TouchObject[],
  rootNodeId: number,
  extNodeId: number,
  mapFn: MapFrameNodePosFn,
  mappedTouches: TouchObject[]
): void {
  for (let i = 0; i < touches.length; i++) {
    const touch = touches[i]
    if (mappedTouches.includes(touch)) {
      continue
    }
    mappedTouches.push(touch)
    const x = vp2px(touch.x)
    const y = vp2px(touch.y)
    const pos = mapFn(rootNodeId, extNodeId, x, y)
    touch.x = pos[0]
    touch.y = pos[1]
  }
}

/**
 * Args bundle for [FullSizeContentBuilder]. The builder needs a way to flip Compose-filter
 * disallow-intercept when its inner Stack's PanGestureDetector recognises a pan; we pass a
 * callback closure instead of the FusionNativeArkUIView instance to avoid forming a
 * Holder ↔ builderNode reference cycle (which would prevent the native FrameNode from
 * being released when the ArkTS container detaches without an explicit dispose).
 * ArkTS strict-mode forbids passing multiple positional args to a @Builder, hence the bundle.
 */
export interface FullSizeContentBuilderArgs {
  rootSlot: NodeContent
  onRequestDisallowIntercept: (disallow: boolean) => void
}

@Builder
export function FullSizeContentBuilder(args: FullSizeContentBuilderArgs) {
  Stack() {
    ContentSlot(args.rootSlot)
  }
  .height(FULL_SIZE)
  .width(FULL_SIZE)
  .gestureModifier(new CApiPanGestureDetector(disallow => {
    args.onRequestDisallowIntercept(disallow)
  }))
}

type RequestDisallowInterceptTouchEvent = (disallow: boolean) => void

/**
 * Local copy of the PanGestureDetector logic from compose/ArkUIHolder.ets, kept inside the
 * fusion source set so the public ArkUIHolder.ets stays unaware of CAPI specifics. When this
 * detector recognises a pan in parallel with the embedded CAPI scrollable's own gesture, it
 * calls [onRequestDisallowInterceptTouchEvent] which routes back to Compose-filter
 * disallowIntercept via [FusionNativeArkUIView.onRequestDisallowInterceptTouchEvent].
 */
class CApiPanGestureDetector implements GestureModifier {
  private onRequestDisallowInterceptTouchEvent: RequestDisallowInterceptTouchEvent

  constructor(onRequestDisallowInterceptTouchEvent: RequestDisallowInterceptTouchEvent) {
    this.onRequestDisallowInterceptTouchEvent = onRequestDisallowInterceptTouchEvent
  }

  applyGesture(event: UIGestureEvent): void {
    this.applyPanGestureDetector(event, PanDirection.Horizontal)
    this.applyPanGestureDetector(event, PanDirection.Vertical)
  }

  // Same dual-recognizer pattern as compose/ArkUIHolder.PanGestureDetector: a low-priority
  // primary handler that fires when no child claims the pan, and a parallel handler that
  // requests disallow-intercept when a child (the embedded CAPI scrollable) does claim it.
  applyPanGestureDetector(event: UIGestureEvent, direction: PanDirection): void {
    let detected = false
    event.addGesture(new PanGestureHandler({ direction: direction }).onActionStart(_ => {
      detected = true
    }))
    event.addParallelGesture(new PanGestureHandler({ direction: direction }).onActionStart(_ => {
      if (!detected) {
        this.onRequestDisallowInterceptTouchEvent(true)
      }
      detected = false
    }))
  }
}
