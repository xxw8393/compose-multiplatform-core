/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 THL A29 Limited, a Tencent company. All rights reserved.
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

import { NestedScrollInterop, NestedScrollResult } from './NestedScrollInterop'

const ZERO: NestedScrollResult = { consumedX: 0, consumedY: 0 }
const MODE_SELF_ONLY = 0
const MODE_SELF_FIRST = 1
const MODE_PARENT_FIRST = 2
const MODE_PARALLEL = 3

export interface ScrollerNestedScrollOptions {
  parentVerticalScroller?: Scroller
  parentHorizontalScroller?: Scroller
  nestedScrollVertical?: NestedScrollOptions
  nestedScrollHorizontal?: NestedScrollOptions
}

export class ScrollerNestedScrollInterop implements NestedScrollInterop {
  private options: ScrollerNestedScrollOptions
  private selfAtBoundaryForwardX = false
  private selfAtBoundaryBackwardX = false
  private selfAtBoundaryForwardY = false
  private selfAtBoundaryBackwardY = false
  private scrolling = false

  constructor(options: ScrollerNestedScrollOptions) {
    this.options = options
  }

  onPreScroll(dx: number, dy: number): NestedScrollResult {
    if (!this.scrolling) {
      this.scrolling = true
      this.selfAtBoundaryForwardX = false
      this.selfAtBoundaryBackwardX = false
      this.selfAtBoundaryForwardY = false
      this.selfAtBoundaryBackwardY = false
    }
    return {
      consumedX: this.preScrollAxis(dx, true),
      consumedY: this.preScrollAxis(dy, false),
    }
  }

  onPostScroll(
    consumedX: number,
    consumedY: number,
    availableX: number,
    availableY: number,
  ): NestedScrollResult {
    if (!this.scrolling) {
      this.scrolling = true
    }
    this.updateBoundary(availableX, consumedX, true)
    this.updateBoundary(availableY, consumedY, false)
    return {
      consumedX: this.postScrollAxis(availableX, true),
      consumedY: this.postScrollAxis(availableY, false),
    }
  }

  onPreFling(_vx: number, _vy: number): NestedScrollResult {
    return ZERO
  }

  onPostFling(
    _consumedVx: number,
    _consumedVy: number,
    availableVx: number,
    availableVy: number,
  ): NestedScrollResult {
    this.scrolling = false
    return {
      consumedX: this.postFlingAxis(availableVx, true) ? availableVx : 0,
      consumedY: this.postFlingAxis(availableVy, false) ? availableVy : 0,
    }
  }

  private preScrollAxis(delta: number, isX: boolean): number {
    if (delta === 0) return 0
    const mode = this.getModeForDelta(delta, isX)
    if (mode === MODE_SELF_FIRST) {
      return this.selfAtBoundary(delta, isX) ? this.forwardToParent(delta, isX) : 0
    }
    if (mode === MODE_PARENT_FIRST) {
      return this.forwardToParent(delta, isX)
    }
    if (mode === MODE_PARALLEL) {
      this.forwardToParent(delta, isX)
    }
    return 0
  }

  private postScrollAxis(available: number, isX: boolean): number {
    if (available === 0 || this.getModeForDelta(available, isX) !== MODE_SELF_FIRST) return 0
    return this.forwardToParent(available, isX)
  }

  private postFlingAxis(velocity: number, isX: boolean): boolean {
    return velocity !== 0 && this.getModeForDelta(velocity, isX) !== MODE_SELF_ONLY
  }

  private getModeForDelta(delta: number, isX: boolean): number {
    if (isX) {
      const options = this.options.nestedScrollHorizontal ?? {
        scrollForward: NestedScrollMode.SELF_ONLY,
        scrollBackward: NestedScrollMode.SELF_ONLY,
      }
      return delta < 0 ? options.scrollForward as number : options.scrollBackward as number
    }
    const options = this.options.nestedScrollVertical ?? {
      scrollForward: NestedScrollMode.SELF_ONLY,
      scrollBackward: NestedScrollMode.SELF_ONLY,
    }
    return delta < 0 ? options.scrollForward as number : options.scrollBackward as number
  }

  private selfAtBoundary(delta: number, isX: boolean): boolean {
    if (isX) {
      return delta < 0 ? this.selfAtBoundaryForwardX : this.selfAtBoundaryBackwardX
    }
    return delta < 0 ? this.selfAtBoundaryForwardY : this.selfAtBoundaryBackwardY
  }

  private updateBoundary(available: number, consumed: number, isX: boolean): void {
    if (isX) {
      if (available < 0) this.selfAtBoundaryForwardX = true
      if (available > 0) this.selfAtBoundaryBackwardX = true
      if (consumed < 0) this.selfAtBoundaryForwardX = false
      if (consumed > 0) this.selfAtBoundaryBackwardX = false
      return
    }
    if (available < 0) this.selfAtBoundaryForwardY = true
    if (available > 0) this.selfAtBoundaryBackwardY = true
    if (consumed < 0) this.selfAtBoundaryForwardY = false
    if (consumed > 0) this.selfAtBoundaryBackwardY = false
  }

  private forwardToParent(delta: number, isX: boolean): number {
    if (delta === 0) return 0
    const parentDelta = -delta
    if (isX && this.options.parentHorizontalScroller) {
      return -this.scrollParentByX(parentDelta)
    }
    if (!isX && this.options.parentVerticalScroller) {
      return -this.scrollParentByY(parentDelta)
    }
    return 0
  }

  private scrollParentByY(dy: number): number {
    const scroller = this.options.parentVerticalScroller!
    const offset = scroller.currentOffset()
    if ((dy > 0 && scroller.isAtEnd()) || (dy < 0 && offset.yOffset <= 0)) return 0
    scroller.scrollBy(0, dy)
    return dy
  }

  private scrollParentByX(dx: number): number {
    const scroller = this.options.parentHorizontalScroller!
    const offset = scroller.currentOffset()
    if ((dx > 0 && scroller.isAtEnd()) || (dx < 0 && offset.xOffset <= 0)) return 0
    scroller.scrollBy(dx, 0)
    return dx
  }
}
