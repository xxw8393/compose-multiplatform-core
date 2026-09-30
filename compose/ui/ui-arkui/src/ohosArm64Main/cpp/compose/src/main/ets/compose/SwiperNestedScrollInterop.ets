/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { NestedScrollInterop, NestedScrollResult } from './NestedScrollInterop'

const ZERO: NestedScrollResult = { consumedX: 0, consumedY: 0 }
const AXIS_PENDING = 0
const AXIS_HORIZONTAL = 1
const AXIS_VERTICAL = 2

/**
 * Fake-drag surface used by [SwiperNestedScrollInterop].
 *
 * HarmonyOS ships these on [SwiperController] from API 23+. Compile SDKs that do not yet
 * declare them would fail if this file referenced [SwiperController] directly, so hosts
 * pass an adapter (or the real controller when their SDK types include FakeDrag).
 */
export interface SwiperFakeDragController {
  startFakeDrag(): boolean
  fakeDragBy(offset: number): boolean
  stopFakeDrag(): boolean
}

export interface SwiperNestedScrollOptions {
  parentSwiperController: SwiperFakeDragController
  currentIndex: () => number
  pageCount: number
  loop?: boolean
  touchSlopVp?: number
  horizontalLockRatio?: number
}

/**
 * Transfers a pan that starts on a Compose page to its parent ArkUI Swiper.
 *
 * Fake drag is available since API 23. The host application must therefore use an API 23+
 * runtime when this interop is enabled.
 */
export class SwiperNestedScrollInterop implements NestedScrollInterop {
  private options: SwiperNestedScrollOptions
  private axis: number = AXIS_PENDING
  private lastOffsetX: number = 0
  private fakeDragging: boolean = false

  constructor(options: SwiperNestedScrollOptions) {
    this.options = options
  }

  onPreScroll(_dx: number, _dy: number): NestedScrollResult {
    return ZERO
  }

  onPostScroll(
    _consumedX: number,
    _consumedY: number,
    _availableX: number,
    _availableY: number,
  ): NestedScrollResult {
    return ZERO
  }

  onPreFling(_vx: number, _vy: number): NestedScrollResult {
    return ZERO
  }

  onPostFling(
    _consumedVx: number,
    _consumedVy: number,
    _availableVx: number,
    _availableVy: number,
  ): NestedScrollResult {
    return ZERO
  }

  onHostPanStart(): void {
    this.finishFakeDrag('restart')
    this.axis = AXIS_PENDING
    this.lastOffsetX = 0
  }

  onHostPanUpdate(offsetX: number, offsetY: number): NestedScrollResult {
    const deltaX = offsetX - this.lastOffsetX
    this.lastOffsetX = offsetX

    if (this.axis === AXIS_PENDING) {
      this.axis = this.resolveAxis(offsetX, offsetY)
      if (this.axis === AXIS_PENDING) return ZERO
      console.log(`ComposeOHOS SwiperNestedScrollInterop axis=${this.axis === AXIS_HORIZONTAL ? 'horizontal' : 'vertical'}`)
    }

    if (this.axis !== AXIS_HORIZONTAL || deltaX === 0 || !this.canDrag(deltaX)) return ZERO

    if (!this.fakeDragging) {
      this.fakeDragging = this.options.parentSwiperController.startFakeDrag()
      console.log(`ComposeOHOS SwiperNestedScrollInterop startFakeDrag success=${this.fakeDragging}`)
      if (!this.fakeDragging) return ZERO
    }

    const consumed: boolean = this.options.parentSwiperController.fakeDragBy(deltaX)
    return consumed ? { consumedX: deltaX, consumedY: 0 } : ZERO
  }

  onHostPanEnd(_velocityX: number, _velocityY: number): void {
    this.finishFakeDrag('end')
  }

  onHostPanCancel(): void {
    this.finishFakeDrag('cancel')
  }

  private resolveAxis(offsetX: number, offsetY: number): number {
    const absX = Math.abs(offsetX)
    const absY = Math.abs(offsetY)
    const touchSlop = this.options.touchSlopVp ?? 6
    if (Math.max(absX, absY) < touchSlop) return AXIS_PENDING

    const lockRatio = this.options.horizontalLockRatio ?? 1.15
    return absX >= absY * lockRatio ? AXIS_HORIZONTAL : AXIS_VERTICAL
  }

  private canDrag(deltaX: number): boolean {
    if (this.options.loop === true) return true
    const pageCount = Math.max(0, this.options.pageCount)
    const currentIndex = this.options.currentIndex()
    if (deltaX > 0) return currentIndex > 0
    return currentIndex < pageCount - 1
  }

  private finishFakeDrag(reason: string): void {
    if (!this.fakeDragging) return
    const stopped: boolean = this.options.parentSwiperController.stopFakeDrag()
    console.log(`ComposeOHOS SwiperNestedScrollInterop stopFakeDrag reason=${reason} success=${stopped}`)
    this.fakeDragging = false
  }
}
