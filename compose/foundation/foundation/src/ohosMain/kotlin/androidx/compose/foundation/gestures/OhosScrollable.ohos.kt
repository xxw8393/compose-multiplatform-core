/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

@file:Suppress("DEPRECATION")

package androidx.compose.foundation.gestures

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastFold

internal actual fun CompositionLocalConsumerModifierNode.platformScrollConfig(): ScrollConfig =
    OHOSScrollConfig

@ExperimentalFoundationApi
fun optOutOfCupertinoOverscroll() {
    OHOSScrollConfig.isRubberBandingOverscrollEnabled = false
}

internal object OHOSScrollConfig : ScrollConfig {
    var isRubberBandingOverscrollEnabled: Boolean = true

    // OHOS axis values are converted from logical units to pixels by ComposeSceneMediator.
    // Applying Android's 64dp line factor here would scale wheel input twice.
    override fun Density.calculateMouseWheelScroll(event: PointerEvent, bounds: IntSize): Offset =
        event.changes.fastFold(Offset.Zero) { acc, c -> acc + c.scrollDelta } * -1f
}
