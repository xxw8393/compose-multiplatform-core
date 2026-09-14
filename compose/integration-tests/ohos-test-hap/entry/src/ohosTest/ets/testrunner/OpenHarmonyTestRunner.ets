/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { abilityDelegatorRegistry, TestRunner } from '@kit.TestKit'
import { hilog } from '@kit.PerformanceAnalysisKit'
import { Hypium } from '@ohos/hypium'
import { Want } from '@kit.AbilityKit'
import testsuite from '../test/List.test'
import { TestEnv } from '../../../main/ets/entryability/EntryAbility'

const DOMAIN = 0x0001
const TAG = 'ComposeTest'

function sleep(ms: number): Promise<void> {
  return new Promise<void>((resolve: () => void): void => { setTimeout(resolve, ms) })
}

export default class OpenHarmonyTestRunner implements TestRunner {
  onPrepare() {
    hilog.info(DOMAIN, TAG, 'OpenHarmonyTestRunner onPrepare')
  }

  async onRun() {
    hilog.info(DOMAIN, TAG, 'OpenHarmonyTestRunner onRun')
    const abilityDelegator = abilityDelegatorRegistry.getAbilityDelegator()
    const abilityDelegatorArguments = abilityDelegatorRegistry.getArguments()

    // Start EntryAbility so TestPage.aboutToAppear can populate TestEnv.uiContext.
    // PreCompose's main path needs a real UIContext (new FrameNode(uiContext) rejects
    // fakes); Hypium itself runs in the abilityDelegator context with no ability window.
    try {
      const want: Want = { bundleName: 'org.jetbrains.compose.testapp', abilityName: 'EntryAbility' }
      await abilityDelegator.startAbility(want)
    } catch (e) {
      hilog.error(DOMAIN, TAG, `startAbility failed: ${e}`)
    }
    // Wait for TestPage.aboutToAppear to set TestEnv.uiContext (Index delays pushUrl 500ms).
    for (let i = 0; i < 60; i++) {
      if (TestEnv.uiContext !== null) {
        hilog.info(DOMAIN, TAG, `TestEnv.uiContext ready after ${i * 100}ms`)
        break
      }
      await sleep(100)
    }

    Hypium.hypiumTest(abilityDelegator, abilityDelegatorArguments, testsuite)
  }
}
