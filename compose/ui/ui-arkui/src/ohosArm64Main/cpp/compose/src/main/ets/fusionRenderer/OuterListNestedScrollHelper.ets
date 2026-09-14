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

import { ArkUIViewController } from 'libcompose_arkui_utils.so';
import { NestedScrollFrameResult } from './ArkUIView';

/**
 * Nested-scroll bridge helper: outer ArkUI scrollable (List/Scroll/Grid) hosting an inner
 * independent Compose engine.
 *
 * Mirror of [ComposeNestedScrollHelper]:
 *   - ComposeNestedScrollHelper: outer Compose hosts inner ArkUI scrollable (S15)
 *   - OuterListNestedScrollHelper: outer ArkUI scrollable hosts inner Compose engine (S16)
 *
 * Data flow:
 * ```
 * ArkUI List.onScrollFrameBegin(offset, state)
 *   | only forwarded when an inner is active (activeController != null; finger landed in that inner's Compose area):
 *   activeController.consumeOuterScroll(offset, sourceInt)
 *   | Kotlin _ArkUIViewController_consumeOuterScroll
 *   | ArkUIChildScrollBridge.dispatchPreScroll
 *   | ScrollableState.dispatchRawDelta
 * returns consumedVp
 *   |
 * return { offsetRemain: offset - consumedVp }
 * ```
 *
 * **Touch-point tracking (multi-inner)**: same mechanism as S15 [ComposeNestedScrollHelper].
 * Callers attach [onComposeItemTouch] (passing that inner's own controller) on each inner Compose
 * area and [onOuterItemTouch] on outer items; TouchDown sets [activeController] to that inner (or
 * null for outer items). onScrollFrameBegin drives whichever inner is active. **Default is null**
 * (outer-exclusive) to avoid swallowing outer gestures.
 *
 * Fling: no special handling — ArkUI's own decay engine drives per-frame onScrollFrameBegin;
 * inner only does per-frame consumption. Consistent with the CAPI path's "intercept without
 * velocity handoff" approach.
 *
 * Usage (ETS side, outer List):
 * ```ets
 * private helper: OuterListNestedScrollHelper = new OuterListNestedScrollHelper()
 *
 * List({ scroller: outerScroller }) {
 *   ListItem() {
 *     Compose({ controller: innerComposeController, ... })
 *       // each inner passes its own controller (multi-inner)
 *       .onTouch((e) => this.helper.onComposeItemTouch(e, innerComposeController))
 *   }
 *   ListItem() {
 *     Text('outer item').onTouch((e) => this.helper.onOuterItemTouch(e))
 *   }
 * }
 * .onScrollFrameBegin((offset, state) =>
 *   this.helper.onScrollFrameBegin(offset, state))
 * ```
 *
 * Legacy single-inner callers (backward compatible with the pre-multi-inner signature) omit the
 * controller on touch and supply it per-frame instead:
 * ```ets
 *     Compose({ controller: innerComposeController, ... })
 *       .onTouch((e) => this.helper.onComposeItemTouch(e))                       // no controller
 * // ...
 * .onScrollFrameBegin((offset, state) =>
 *   this.helper.onScrollFrameBegin(offset, state, innerComposeController))       // controller here
 * ```
 */
export class OuterListNestedScrollHelper {
  /**
   * The inner Compose engine currently under the finger (set on its TouchDown), or null when the
   * finger landed on an outer-only area.
   *
   * **Multi-inner**: when an outer ArkUI List hosts several same-axis Compose inners, each inner
   * item's onTouch passes its own controller → DOWN sets active to that inner. ArkUI's native
   * hit-test reliably dispatches, so "which inner the finger is on" is given directly by ArkUI
   * (A->C structural advantage). onScrollFrameBegin drives the active one; null → outer scrolls.
   *
   * No epoch guard needed for cross-inner fling: A->C's fling belongs to the native List, and a new
   * touch-down is stopped by ArkUI StopScrollable → a stale fling can't drive the newly-touched
   * inner (unlike C->A where the Compose fling does not self-stop, hence C2AActiveInner.epoch).
   *
   * Toggled on TouchDown; stays stable during Move/Up to keep consistent dispatch throughout drag.
   */
  private activeController: ArkUIViewController | null = null

  /**
   * Legacy single-inner compat flag. Set when a caller invokes [onComposeItemTouch] WITHOUT a
   * controller (the pre-multi-inner signature). Such callers instead supply the inner controller
   * later, per-frame, via [onScrollFrameBegin]'s optional `innerController`. Mirrors the original
   * `scrollFromInnerCompose` boolean. Multi-inner callers never touch this (they set
   * [activeController] directly).
   */
  private innerActiveNoController: boolean = false

  /**
   * @param controller (optional) this inner item's own Compose engine controller. Multi-inner
   *   callers pass it so [onScrollFrameBegin] can drive the touched inner with no per-frame arg.
   *   Legacy single-inner callers omit it and pass `innerController` to [onScrollFrameBegin] instead
   *   (backward compatible with the pre-multi-inner signature).
   */
  onComposeItemTouch(e: TouchEvent, controller?: ArkUIViewController): void {
    if (e.type === TouchType.Down) {
      if (controller !== undefined) {
        this.activeController = controller
        this.innerActiveNoController = false
      } else {
        this.innerActiveNoController = true
        this.activeController = null
      }
    }
  }

  onOuterItemTouch(e: TouchEvent): void {
    if (e.type === TouchType.Down) {
      this.activeController = null
      this.innerActiveNoController = false
    }
  }

  /**
   * Sync hook; called by the outer ArkUI scrollable in onScrollFrameBegin.
   * Drives the inner currently under the finger (activeController).
   *
   * @param offset    this frame's planned offset (vp, sign matches ArkUI: positive = content pushed up)
   * @param state     ArkUI ScrollState (Idle/Scroll/Fling), mapped to NestedScrollSource
   * @param innerController (optional, legacy single-inner) the inner engine to drive when the caller
   *   did NOT pass a controller to [onComposeItemTouch]. Multi-inner callers omit it — the inner
   *   tracked at touch time ([activeController]) is used instead. Kept for backward compatibility
   *   with the pre-multi-inner signature.
   * @returns NestedScrollFrameResult containing offsetRemain (vp)
   */
  onScrollFrameBegin(
    offset: number,
    state: ScrollState,
    innerController?: ArkUIViewController
  ): NestedScrollFrameResult {
    // Prefer the inner tracked at touch time (multi-inner). Fall back to the per-frame
    // innerController only for legacy callers that flagged an active inner without a controller.
    let active: ArkUIViewController | null = this.activeController
    if (active === null && this.innerActiveNoController && innerController !== undefined) {
      active = innerController
    }
    if (active === null) {
      return { offsetRemain: offset }
    }
    // Guard: consumeOuterScroll may be absent when the native module has not been
    // recompiled with the unconditional binding. Fall back to blocking outer scroll
    // so the inner Compose view scrolls independently.
    if (typeof active.consumeOuterScroll !== 'function') {
      return { offsetRemain: 0 }
    }
    // ScrollState: Idle=0, Scroll=1, Fling=2
    // Kotlin sourceInt protocol: 1=UserInput (drag), 2=SideEffect (fling), other=UserInput
    const sourceInt: number = state === ScrollState.Fling ? 2 : 1;
    const consumed: number = active.consumeOuterScroll(offset, sourceInt);
    const remain: number = offset - consumed;
    return { offsetRemain: remain };
  }
}
