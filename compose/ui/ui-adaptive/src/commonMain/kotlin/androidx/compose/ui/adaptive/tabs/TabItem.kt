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
/** Single tab: bar style, content, lifecycle callbacks, and edge-effect colors. */

package androidx.compose.ui.adaptive.tabs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.adaptive.tabs.bar.TabBarStyle
import androidx.compose.ui.adaptive.tabs.bar.TitleTabBarStyle
import androidx.compose.ui.adaptive.tabs.model.EdgeEffect
import androidx.compose.ui.graphics.Color

/**
 * A single tab with bar style, content, and optional lifecycle callbacks.
 *
 * @param key Stable identifier for state saving and diffing.
 * @param tabBar Bar cell style ([SubTabBarStyle] / [BottomTabBarStyle]).
 * @param content Content shown when the tab is selected.
 * @param onWillShow Invoked before this tab becomes visible.
 * @param onWillHide Invoked before this tab is hidden.
 * @param contentEdgeGlowColor [EdgeEffect.Fade] edge arc shadow base color.
 * @param contentEdgeFadePageColor [EdgeEffect.Fade] concave arc page fill color; derived from glow when unset.
 */
@Immutable
data class TabItem(
    val key: Any = Unit,
    val tabBar: TabBarStyle,
    val content: @Composable () -> Unit,
    val onWillShow: (() -> Unit)? = null,
    val onWillHide: (() -> Unit)? = null,
    val contentEdgeGlowColor: Color? = null,
    val contentEdgeFadePageColor: Color? = null,
) {
    /** Legacy constructor using a raw Composable title; prefer [tabBar]. */
    @Deprecated(
        message = "Use TabItem(key, tabBar, content) with SubTabBarStyle / BottomTabBarStyle",
        replaceWith =
            ReplaceWith(
                "TabItem(tabBar = SubTabBar(label = { /* title */ }), content = content)",
                "androidx.compose.ui.adaptive.tabs.bar.SubTabBar",
            ),
    )
    constructor(
        title: @Composable () -> Unit,
        content: @Composable () -> Unit,
    ) : this(
        tabBar = TitleTabBarStyle(title),
        content = content,
    )
}
