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
/** Root responsive tabs composable combining tab strip and content viewport. */

package androidx.compose.ui.adaptive.tabs

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.adaptive.tabs.bar.TabBarParams
import androidx.compose.ui.adaptive.tabs.bar.TabBarPosition
import androidx.compose.ui.adaptive.tabs.bar.TabStrip
import androidx.compose.ui.adaptive.tabs.bar.resolveLayoutBarPosition
import androidx.compose.ui.adaptive.tabs.bar.resolveTabBarParams
import androidx.compose.ui.adaptive.tabs.content.AnimationCurve
import androidx.compose.ui.adaptive.tabs.content.TabsContentViewport
import androidx.compose.ui.adaptive.tabs.content.TabsSelectionLifecycle
import androidx.compose.ui.adaptive.tabs.model.AnimationMode
import androidx.compose.ui.adaptive.tabs.model.EdgeEffect
import androidx.compose.ui.adaptive.tabs.model.PageFlipMode
import androidx.compose.ui.adaptive.tabs.model.TabsAnimationEvent
import androidx.compose.ui.adaptive.tabs.model.TabsCacheMode
import androidx.compose.ui.adaptive.tabs.model.TabsDefaultAnimationDurationMs
import androidx.compose.ui.adaptive.tabs.model.TabsDefaultPreloadRadius
import androidx.compose.ui.zIndex

/**
 * Responsive tabs container: [TabStrip] plus content viewport.
 *
 * When `scrollable=true` without a custom discrete transition, uses [TabsParallaxViewport];
 * otherwise uses [AnimatedContent] or [discreteContentTransitionSpec].
 */
@Composable
fun Tabs(
    modifier: Modifier = Modifier,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    tabs: List<TabItem>,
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
) {
    if (tabs.isEmpty()) {
        Box(modifier = modifier)
        return
    }

    val resolved = resolveTabBarParams(vertical, barParams)
    val layoutBarPosition = resolveLayoutBarPosition(vertical, resolved.barPosition)
    val safeIndex = selectedIndex.coerceIn(0, tabs.lastIndex)
    val safeTabCount by rememberUpdatedState(tabs.count())
    val latestSelectedIndex = rememberUpdatedState(selectedIndex)
    val latestSwitched = remember { mutableStateListOf<Int>() }

    fun requestSelect(index: Int): Boolean {
        val currentIndex = latestSelectedIndex.value.coerceIn(0, safeTabCount - 1)
        if (index == currentIndex) return true
        if (onContentWillChange?.invoke(currentIndex, index) == false) return false
        latestSwitched.remove(index)
        latestSwitched.add(0, currentIndex)
        if (latestSwitched.size > 10) {
            latestSwitched.removeAt(latestSwitched.lastIndex)
        }
        onSelectedIndexChange(index)
        return true
    }

    TabsSelectionLifecycle(tabs = tabs, selectedIndex = safeIndex)

    @Composable
    fun tabStrip() {
        TabStrip(
            tabs = tabs,
            selectedIndex = safeIndex,
            vertical = vertical,
            resolved = resolved,
            fadingEdge = fadingEdge,
            modifier = modifierBar,
            onTabBarClick = onTabBarClick,
            onTabSelected = { index -> requestSelect(index) },
        )
    }

    @Composable
    fun pageContent() {
        TabsContentViewport(
            tabs = tabs,
            safeIndex = safeIndex,
            vertical = vertical,
            modifier = modifierContent,
            scrollable = scrollable,
            animationMode = animationMode,
            animationDurationMs = animationDuration,
            animationCurve = animationCurve,
            customTransition = discreteContentTransitionSpec,
            preloadRadius = preloadRadius,
            cachedCount = cachedCount,
            cacheMode = cacheMode,
            latestSwitchedIndices = latestSwitched.toList(),
            edgeEffect = edgeEffect,
            pageFlipMode = pageFlipMode,
            onRequestSelect = ::requestSelect,
            onContentWillChange = onContentWillChange,
            onAnimationStart = onAnimationStart,
            onAnimationEnd = onAnimationEnd,
            onAnimationEndEvent = onAnimationEndEvent,
            onGestureSwipe = onGestureSwipe,
        )
    }

    @Composable
    fun tabsBody() {
        if (resolved.barOverlap) {
            Box(modifier.fillMaxSize()) {
                pageContent()
                val barAlign =
                    when {
                        !vertical && layoutBarPosition == TabBarPosition.Top ->
                            Alignment.TopCenter
                        !vertical && layoutBarPosition == TabBarPosition.Bottom ->
                            Alignment.BottomCenter
                        vertical && layoutBarPosition == TabBarPosition.Start ->
                            Alignment.CenterStart
                        vertical && layoutBarPosition == TabBarPosition.End ->
                            Alignment.CenterEnd
                        else -> Alignment.TopCenter
                    }
                Box(Modifier.align(barAlign).zIndex(1f)) { tabStrip() }
            }
            return
        }

        when {
            !vertical && layoutBarPosition == TabBarPosition.Top -> {
                Column(modifier.fillMaxSize()) {
                    tabStrip()
                    Box(Modifier.weight(1f).fillMaxWidth()) { pageContent() }
                }
            }
            !vertical && layoutBarPosition == TabBarPosition.Bottom -> {
                Column(modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { pageContent() }
                    tabStrip()
                }
            }
            vertical && layoutBarPosition == TabBarPosition.Start -> {
                Row(modifier.fillMaxSize(), verticalAlignment = Alignment.Top) {
                    tabStrip()
                    Box(Modifier.weight(1f).fillMaxHeight()) { pageContent() }
                }
            }
            vertical && layoutBarPosition == TabBarPosition.End -> {
                Row(modifier.fillMaxSize(), verticalAlignment = Alignment.Top) {
                    Box(Modifier.weight(1f).fillMaxHeight()) { pageContent() }
                    tabStrip()
                }
            }
            else -> {
                Column(modifier.fillMaxSize()) {
                    tabStrip()
                    Box(Modifier.weight(1f).fillMaxWidth()) { pageContent() }
                }
            }
        }
    }

    tabsBody()
}
