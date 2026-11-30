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
import { ArkUIViewController, Compose } from '@cpf-kmp-cmp/compose'
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so'
import { LtpoDemoArkUIViewController, getRenderBackendName } from 'libentry.so'
import { LtpoVoteStatusPanel } from './LtpoVoteStatusPanel'

@Entry
@Component
struct LtpoDemoPage {
  private controller: ArkUIViewController = LtpoDemoArkUIViewController() as ArkUIViewController

  build() {
    Column() {
      LtpoVoteStatusPanel({
        controllerId: (this.controller as InternalArkUIViewController).getId(),
        backend: getRenderBackendName()
      })
      Compose({ controller: this.controller, libraryName: 'entry' })
        .width('100%')
        .layoutWeight(1)
    }
    .width('100%')
    .height('100%')
    .backgroundColor(Color.White)
  }
}
