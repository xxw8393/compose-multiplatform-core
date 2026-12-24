/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

import { ArkUIView } from './ArkUIView'

/**
 * Detachable build-arg for BuilderNode.
 *
 * BuilderNode retains its build() parameter object. Passing ArkUIView directly
 * forms ArkUIView → builderNode → params(=ArkUIView), which prevents @Component
 * destruction (aboutToDisappear never / delayed until GC). clear() breaks that
 * edge before dispose(), matching HarmonyOS BuilderNode circular-ref guidance.
 */
export class ArkUIViewBinding {
  private view: ArkUIView | null

  /** Set before builderNode.update() in dispose() so the holder renders empty and the
   *  @BuilderParam child is unmounted (its aboutToDisappear runs -> nested XComponent Detach)
   *  before BuilderNode.dispose() drops the tree. */
  disposed: boolean = false

  constructor(view: ArkUIView) {
    this.view = view
  }

  /** Non-null while mounted; used by holderBuilder / Provide. */
  get attachedView(): ArkUIView {
    const view = this.view
    if (view == null) {
      console.error('[ArkUIViewBinding] accessed after clear()')
      throw new Error('ArkUIViewBinding has been cleared')
    }
    return view
  }

  get builder(): (args: object) => void {
    return this.attachedView.builder
  }

  get parameter(): Object {
    return this.attachedView.parameter
  }

  clear(): void {
    this.view = null
  }
}

export type Holder = ArkUIViewBinding

@Builder
export function holderBuilder(binding: Holder) {
  ArkUIHolder({
    holder: binding.attachedView,
    builder: binding.builder,
    state: binding.parameter,
    disposed: binding.disposed
  })
}

const EmptyObject: object = new Object()

@Component
export struct ArkUIHolder {
  @Require @Provide("compose_arkui_view") holder!: ArkUIView
  @Require @Provide("compose_args") @Watch("stateWatcher") state: object = EmptyObject
  @BuilderParam builder: (param: object) => void
  @Prop disposed: boolean = false

  stateWatcher(name: string) {
    this.holder.updateComposeParameter(this.state)
  }

  aboutToAppear(): void {
    this.holder.arkUIParameterUpdater = parameter => {
      this.state = parameter
    }
  }

  aboutToDisappear(): void {
    this.holder.arkUIParameterUpdater = null
  }

  build() {
    if (this.disposed) {
      // Empty Stack keeps onMeasureSize's children[0] valid while unmounting the
      // @BuilderParam child so its aboutToDisappear (and nested XComponent
      // OnSurfaceDestroyedCB) runs before BuilderNode.dispose() drops the tree.
      Stack() {
      }
    } else {
      Stack() {
        this.builder(this.state)
      }
      .gestureModifier(new PanGestureDetector(disallow => {
        this.holder.requestDisallowInterceptTouchEvent(disallow)
      }))
    }
  }

  onMeasureSize(selfLayoutInfo: GeometryInfo, children: Measurable[], constraint: ConstraintSizeOptions): SizeResult {
      return children[0].measure(constraint)
  }
}

type RequestDisallowInterceptTouchEvent = (disallow: boolean) => void

class PanGestureDetector implements GestureModifier {
  private onRequestDisallowInterceptTouchEvent: RequestDisallowInterceptTouchEvent

  constructor(onRequestDisallowInterceptTouchEvent: RequestDisallowInterceptTouchEvent) {
    this.onRequestDisallowInterceptTouchEvent = onRequestDisallowInterceptTouchEvent
  }

  applyGesture(event: UIGestureEvent): void {
    this.applyPanGestureDetector(event, PanDirection.Horizontal)
    this.applyPanGestureDetector(event, PanDirection.Vertical)
  }

  // There are two gesture detectors, one low priority and one parallel.
  // When a child gesture detector recognizes successfully, the low priority one won't be triggered but
  // In that case, request parent to dispatch the subsequent touch event to us in the initial pass.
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
