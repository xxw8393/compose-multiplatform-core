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

import { NestedScrollFrameResult } from './ArkUIView'

export class ComposeNestedScrollHelper {
  private scrollFromCompose: boolean = false

  onComposeItemTouch(e: TouchEvent): void {
    if (e.type === TouchType.Down) {
      this.scrollFromCompose = true
    }
  }

  onNativeItemTouch(e: TouchEvent): void {
    if (e.type === TouchType.Down) {
      this.scrollFromCompose = false
    }
  }

  onScrollFrameBegin(offset: number, _state: ScrollState): NestedScrollFrameResult {
    if (this.scrollFromCompose) {
      return { offsetRemain: 0 }
    }
    return { offsetRemain: offset }
  }
}
