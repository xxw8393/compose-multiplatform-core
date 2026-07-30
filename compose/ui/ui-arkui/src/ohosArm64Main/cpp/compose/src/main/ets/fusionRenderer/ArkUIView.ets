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
import { ArkUIView } from '../compose/ArkUIView'
import { ArkUINode } from '../compose/ArkUINode'

const FULL_SIZE = '100%'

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
   * `handleHorizontalNestedScroll` method; see local-docs/嵌套滚动设计.md §7.
   *
   * Auto-detects viewport height from `Scroller.isAtEnd()` and frame-to-frame tracking
   * if [viewHeight] is not provided; passing the explicit value makes the first fling
   * to-edge precise from the start.
   */
  handleNestedScroll(scroller: Scroller, offsetY: number, viewHeight: number = -1): NestedScrollFrameResult {
    const currentY: number = scroller.currentOffset().yOffset
    const contentHeight: number = scroller.contentSize().height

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
    super.dispose()
    this.nativeBuilderNode.dispose()
  }
}

function mapTouchEventToFrameNodePos(
  e: TouchEvent, rootNodeId: number, extNodeId: number, mapFn: MapFrameNodePosFn
): void {
  // BuilderNode.postTouchEvent forwards the complete TouchEvent across the ArkTS/native
  // boundary. Keep touches and changedTouches in the same coordinate space so native
  // consumers such as Lynx receive a consistent action pointer and indexed pointer set
  // for hit testing.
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
