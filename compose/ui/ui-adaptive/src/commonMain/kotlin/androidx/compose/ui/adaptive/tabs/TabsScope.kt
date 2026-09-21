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
/** DSL scope for declaring tabs inside [Tabs]. */

package androidx.compose.ui.adaptive.tabs

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.adaptive.tabs.bar.TabBarParams
import androidx.compose.ui.adaptive.tabs.bar.TabBarStyle
import androidx.compose.ui.adaptive.tabs.content.AnimationCurve
import androidx.compose.ui.adaptive.tabs.model.AnimationMode
import androidx.compose.ui.adaptive.tabs.model.EdgeEffect
import androidx.compose.ui.adaptive.tabs.model.PageFlipMode
import androidx.compose.ui.adaptive.tabs.model.TabsAnimationEvent
import androidx.compose.ui.adaptive.tabs.model.TabsCacheMode
import androidx.compose.ui.adaptive.tabs.model.TabsDefaultAnimationDurationMs
import androidx.compose.ui.adaptive.tabs.model.TabsDefaultPreloadRadius

class TabsScope {
    private val items = mutableListOf<TabItem>()

    fun tab(
        key: Any = Unit,
        tabBar: TabBarStyle,
        onWillShow: (() -> Unit)? = null,
        onWillHide: (() -> Unit)? = null,
        content: @Composable () -> Unit,
    ) {
        items +=
            TabItem(
                key = key,
                tabBar = tabBar,
                content = content,
                onWillShow = onWillShow,
                onWillHide = onWillHide,
            )
    }

    internal fun build(): List<TabItem> = items.toList()
}

@Composable
fun Tabs(
    modifier: Modifier = Modifier,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    vertical: Boolean = false,
    barParams: TabBarParams = TabBarParams(),
    scrollable: Boolean = true,
    animationDuration: Int = TabsDefaultAnimationDurationMs,
    animationCurve: AnimationCurve = AnimationCurve.FastOutSlowIn,
    animationMode: AnimationMode = AnimationMode.CONTENT_FIRST,
    fadingEdge: Boolean = false,
    preloadRadius: Int = TabsDefaultPreloadRadius,
    cachedCount: Int = -1,
    cacheMode: TabsCacheMode = TabsCacheMode.CACHE_BOTH_SIDE,
    edgeEffect: EdgeEffect = EdgeEffect.Spring,
    pageFlipMode: PageFlipMode = PageFlipMode.SINGLE,
    discreteContentTransitionSpec: (AnimatedContentTransitionScope<Int>.() -> ContentTransform)? = null,
    onTabBarClick: ((Int) -> Unit)? = null,
    onContentWillChange: ((fromIndex: Int, toIndex: Int) -> Boolean)? = null,
    onAnimationStart: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
    onAnimationEnd: ((index: Int) -> Unit)? = null,
    onAnimationEndEvent: ((index: Int, event: TabsAnimationEvent) -> Unit)? = null,
    onGestureSwipe: ((currentIndex: Int, offsetFraction: Float) -> Unit)? = null,
    modifierBar: Modifier = Modifier,
    modifierContent: Modifier = Modifier,
    content: TabsScope.() -> Unit,
) {
    val scope = TabsScope()
    scope.content()
    Tabs(
        modifier = modifier,
        selectedIndex = selectedIndex,
        onSelectedIndexChange = onSelectedIndexChange,
        tabs = scope.build(),
        vertical = vertical,
        barParams = barParams,
        scrollable = scrollable,
        animationDuration = animationDuration,
        animationCurve = animationCurve,
        animationMode = animationMode,
        fadingEdge = fadingEdge,
        preloadRadius = preloadRadius,
        cachedCount = cachedCount,
        cacheMode = cacheMode,
        edgeEffect = edgeEffect,
        pageFlipMode = pageFlipMode,
        discreteContentTransitionSpec = discreteContentTransitionSpec,
        onTabBarClick = onTabBarClick,
        onContentWillChange = onContentWillChange,
        onAnimationStart = onAnimationStart,
        onAnimationEnd = onAnimationEnd,
        onAnimationEndEvent = onAnimationEndEvent,
        onGestureSwipe = onGestureSwipe,
        modifierBar = modifierBar,
        modifierContent = modifierContent,
    )
}
