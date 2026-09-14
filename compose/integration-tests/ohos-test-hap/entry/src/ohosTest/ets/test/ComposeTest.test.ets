/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { describe, it, expect } from '@ohos/hypium'
import { getComputationTestCount, getComputationTestName, runComputationTest, getComputationTestError } from 'libentry.so'

export default function composeTestSuite() {
  describe('ComposeInAppTests', () => {
    const count = getComputationTestCount()

    for (let i = 0; i < count; i++) {
      const name = getComputationTestName(i)
      it(name, 0, () => {
        const result = runComputationTest(i)
        if (result !== 0) {
          const error = getComputationTestError()
          throw new Error(`Test failed: ${error}`)
        }
        expect(result).assertEqual(0)
      })
    }
  })
}
