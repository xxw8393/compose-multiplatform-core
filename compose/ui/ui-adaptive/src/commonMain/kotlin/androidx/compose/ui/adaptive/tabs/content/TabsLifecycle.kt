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
/** Dispatches [TabItem] lifecycle callbacks on selection changes. */

package androidx.compose.ui.adaptive.tabs.content

import androidx.compose.ui.adaptive.tabs.TabItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

/** Dispatches [TabItem.onWillHide] / [onWillShow] when [selectedIndex] changes. */
@Composable
internal fun TabsSelectionLifecycle(
    tabs: List<TabItem>,
    selectedIndex: Int,
) {
    if (tabs.isEmpty()) return

    val safeIndex = selectedIndex.coerceIn(0, tabs.lastIndex)
    val tabsState = rememberUpdatedState(tabs)
    var lastIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(safeIndex, tabs.size) {
        val items = tabsState.value
        val prev = lastIndex
        when {
            prev == -1 -> items.getOrNull(safeIndex)?.onWillShow?.invoke()
            prev != safeIndex -> {
                items.getOrNull(prev)?.onWillHide?.invoke()
                items.getOrNull(safeIndex)?.onWillShow?.invoke()
            }
        }
        lastIndex = safeIndex
    }
}
