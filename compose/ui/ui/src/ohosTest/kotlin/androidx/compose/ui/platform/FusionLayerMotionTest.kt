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

package androidx.compose.ui.platform

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.SkiaGraphicsContext
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertSame

@OptIn(InternalComposeUiApi::class)
class FusionLayerMotionTest {
    @Test
    fun clearBeforeAnimationKeepsLayerReusable() {
        bootstrapStrategyRegistration()
        if (!isFusionRenderer()) return
        val motion = assertNotNull(activeLayerMotionStrategy())
        val context = SkiaGraphicsContext()
        try {
            val layer = context.createGraphicsLayer()
            try {
                motion.clear(layer, 12f, 24f)
            } finally {
                context.releaseGraphicsLayer(layer)
            }

            val next = context.createGraphicsLayer()
            try {
                assertSame(layer, next)
            } finally {
                context.releaseGraphicsLayer(next)
            }
        } finally {
            context.dispose()
        }
    }
}
