/*
 * Copyright 2026 Eazytec Co., Ltd.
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
/** Tab bar divider composable. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.adaptive.tabs.model.DividerStyle
import androidx.compose.ui.unit.dp

@Composable
internal fun TabsBarDivider(
    style: DividerStyle,
    vertical: Boolean,
    modifier: Modifier = Modifier,
) {
    if (vertical) {
        Box(
            modifier =
                modifier
                    .fillMaxHeight()
                    .padding(top = style.startMargin, bottom = style.endMargin)
                    .width(style.strokeWidth)
                    .background(style.color),
        )
    } else {
        Box(
            modifier =
                modifier
                    .fillMaxWidth()
                    .padding(start = style.startMargin, end = style.endMargin)
                    .height(style.strokeWidth)
                    .background(style.color),
        )
    }
}
