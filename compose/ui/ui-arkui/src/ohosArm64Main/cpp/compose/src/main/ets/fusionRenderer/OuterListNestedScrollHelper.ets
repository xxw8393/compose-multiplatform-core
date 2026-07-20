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
 *   | only forwarded when scrollFromInnerCompose is true (finger landed in Compose area):
 *   innerController.consumeOuterScroll(offset, sourceInt)
 *   | Kotlin _ArkUIViewController_consumeOuterScroll
 *   | ArkUIChildScrollBridge.dispatchPreScroll
 *   | ScrollableState.dispatchRawDelta
 * returns consumedVp
 *   |
 * return { offsetRemain: offset - consumedVp }
 * ```
 *
 * **Touch-point tracking**: same mechanism as S15 [ComposeNestedScrollHelper]. Callers
 * attach [onComposeItemTouch] on the inner Compose area and [onOuterItemTouch] on outer
 * items; TouchDown toggles internal state. onScrollFrameBegin uses this to decide whether
 * to query the inner engine. **Default is false** (outer-exclusive) to avoid swallowing
 * outer gestures.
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
 *       .onTouch((e) => this.helper.onComposeItemTouch(e))
 *   }
 *   ListItem() {
 *     Text('outer item').onTouch((e) => this.helper.onOuterItemTouch(e))
 *   }
 * }
 * .onScrollFrameBegin((offset, state) =>
 *   this.helper.onScrollFrameBegin(offset, state, innerComposeController))
 * ```
 */
export class OuterListNestedScrollHelper {
  /**
   * Whether TouchDown landed in the inner Compose area.
   *
   * - true: onScrollFrameBegin delegates this frame's offset to the inner engine for negotiation.
   * - false (default): onScrollFrameBegin passes the offset through to the outer ArkUI List
   *   without querying the inner engine, preventing outer-only operations from dragging
   *   the inner along.
   *
   * Toggled on TouchDown; stays stable during Move/Up to keep consistent dispatch throughout drag.
   */
  private scrollFromInnerCompose: boolean = false

  onComposeItemTouch(e: TouchEvent): void {
    if (e.type === TouchType.Down) {
      this.scrollFromInnerCompose = true
    }
  }

  onOuterItemTouch(e: TouchEvent): void {
    if (e.type === TouchType.Down) {
      this.scrollFromInnerCompose = false
    }
  }

  /**
   * Sync hook; called by the outer ArkUI scrollable in onScrollFrameBegin.
   *
   * @param offset    this frame's planned offset (vp, sign matches ArkUI: positive = content pushed up)
   * @param state     ArkUI ScrollState (Idle/Scroll/Fling), mapped to NestedScrollSource
   * @param innerController the inner Compose engine's ArkUIViewController
   * @returns NestedScrollFrameResult containing offsetRemain (vp)
   */
  onScrollFrameBegin(
    offset: number,
    state: ScrollState,
    innerController: ArkUIViewController
  ): NestedScrollFrameResult {
    if (!this.scrollFromInnerCompose) {
      return { offsetRemain: offset }
    }
    // Guard: consumeOuterScroll may be absent when the native module has not been
    // recompiled with the unconditional binding. Fall back to blocking outer scroll
    // so the inner Compose view scrolls independently.
    if (typeof innerController.consumeOuterScroll !== 'function') {
      return { offsetRemain: 0 }
    }
    // ScrollState: Idle=0, Scroll=1, Fling=2
    // Kotlin sourceInt protocol: 1=UserInput (drag), 2=SideEffect (fling), other=UserInput
    const sourceInt: number = state === ScrollState.Fling ? 2 : 1;
    const consumed: number = innerController.consumeOuterScroll(offset, sourceInt);
    const remain: number = offset - consumed;
    return { offsetRemain: remain };
  }
}
