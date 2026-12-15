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

package androidx.compose.ui.res

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class OhosImageLoadConfigSwitchTest {
    @Test
    fun developerDecodeSwitchesKeepDefaultsUntilSet() {
        val visible = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault
        val cap = OhosImageLoadConfig.autoTargetIntrinsicCapPx
        val skip = OhosImageLoadConfig.skipNativeDmaForSmallIntrinsic
        val tighterCap = cap shr 1
        try {
            assertFalse(visible)
            assertFalse(skip)
            assertEquals(cap, OhosImageLoadConfig.autoTargetIntrinsicCapPx)

            OhosImageLoadConfig.setDecodeOnlyWhenVisibleDefault(!visible)
            OhosImageLoadConfig.setAutoTargetIntrinsicCapPx(tighterCap)
            OhosImageLoadConfig.setSkipNativeDmaForSmallIntrinsic(!skip)
            assertEquals(!visible, OhosImageLoadConfig.decodeOnlyWhenVisibleDefault)
            assertEquals(tighterCap, OhosImageLoadConfig.autoTargetIntrinsicCapPx)
            assertEquals(!skip, OhosImageLoadConfig.skipNativeDmaForSmallIntrinsic)

            OhosImageLoadConfig.setSkipNativeDmaForSmallIntrinsic(skip)
            assertFalse(
                shouldSkipNativeDmaForSmallIntrinsic(
                    bytes = ByteArray(0),
                    rawFilePath = null,
                    controllerId = null,
                    useRawFile = false,
                    sourceKey = "switch-default",
                    scaleKey = "none",
                    targetReady = true,
                ),
            )
        } finally {
            OhosImageLoadConfig.setDecodeOnlyWhenVisibleDefault(visible)
            OhosImageLoadConfig.setAutoTargetIntrinsicCapPx(cap)
            OhosImageLoadConfig.setSkipNativeDmaForSmallIntrinsic(skip)
        }
    }
}
