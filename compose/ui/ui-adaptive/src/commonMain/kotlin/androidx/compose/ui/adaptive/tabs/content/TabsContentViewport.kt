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
/** Discrete animated content viewport for non-parallax tab switching. */

package androidx.compose.ui.adaptive.tabs.content

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.adaptive.tabs.TabItem
import androidx.compose.ui.adaptive.tabs.model.AnimationMode
import androidx.compose.ui.adaptive.tabs.model.EdgeEffect
import androidx.compose.ui.adaptive.tabs.model.PageFlipMode
import androidx.compose.ui.adaptive.tabs.model.TabsAnimationEvent
import androidx.compose.ui.adaptive.tabs.model.TabsCacheMode
import androidx.compose.ui.adaptive.tabs.model.TabsRecommendedMaxPreloadCount
import kotlinx.coroutines.delay

@Composable
internal fun TabsContentViewport(
    tabs: List<TabItem>,
    safeIndex: Int,
    vertical: Boolean,
    modifier: Modifier,
    scrollable: Boolean,
    animationMode: AnimationMode,
    animationDurationMs: Int,
    animationCurve: AnimationCurve,
    customTransition: (AnimatedContentTransitionScope<Int>.() -> ContentTransform)?,
    preloadRadius: Int,
    cachedCount: Int,
    cacheMode: TabsCacheMode,
    latestSwitchedIndices: List<Int>,
    edgeEffect: EdgeEffect,
    pageFlipMode: PageFlipMode,
    onRequestSelect: (Int) -> Boolean,
    onContentWillChange: ((fromIndex: Int, toIndex: Int) -> Boolean)?,
    onAnimationStart: ((fromIndex: Int, toIndex: Int) -> Unit)?,
    onAnimationEnd: ((index: Int) -> Unit)?,
    onAnimationEndEvent: ((index: Int, TabsAnimationEvent) -> Unit)?,
    onGestureSwipe: ((currentIndex: Int, offsetFraction: Float) -> Unit)?,
) {
    val clampedPreload = preloadRadius.coerceIn(0, TabsRecommendedMaxPreloadCount)
    if (scrollable && customTransition == null) {
        TabsParallaxViewport(
            tabs = tabs,
            selectedIndex = safeIndex,
            vertical = vertical,
            modifier = modifier,
            animationDurationMs = animationDurationMs,
            animationCurve = animationCurve,
            animationMode = animationMode,
            preloadRadius = clampedPreload,
            cachedCount = cachedCount,
            cacheMode = cacheMode,
            latestSwitchedIndices = latestSwitchedIndices,
            edgeEffect = edgeEffect,
            pageFlipMode = pageFlipMode,
            onRequestSelect = onRequestSelect,
            onContentWillChange = onContentWillChange,
            onAnimationStart = onAnimationStart,
            onAnimationEnd = onAnimationEnd,
            onAnimationEndEvent = onAnimationEndEvent,
            onGestureSwipe = onGestureSwipe,
        )
        return
    }

    val easing = animationCurve.toEasing()
    val defaultTransition: AnimatedContentTransitionScope<Int>.() -> ContentTransform = {
        if (animationMode == AnimationMode.NO_ANIMATION) {
            fadeIn(tween(0)) togetherWith fadeOut(tween(0))
        } else {
            fadeIn(tween(animationDurationMs, easing = easing)) togetherWith
                fadeOut(tween(animationDurationMs, easing = easing))
        }
    }
    val transitionSpec = customTransition ?: defaultTransition

    val composeRange =
        resolveTabsComposePageRange(
            focusIndex = safeIndex,
            selectedIndex = safeIndex,
            lastIndex = tabs.lastIndex,
            preloadRadius = clampedPreload,
            cachedCount = cachedCount,
            cacheMode = cacheMode,
            latestSwitchedIndices = latestSwitchedIndices,
        )

    LaunchedEffect(safeIndex, animationDurationMs, animationMode) {
        if (animationMode == AnimationMode.NO_ANIMATION) {
            onAnimationEnd?.invoke(safeIndex)
            onAnimationEndEvent?.invoke(
                safeIndex,
                TabsAnimationEvent(safeIndex, safeIndex, safeIndex.toFloat()),
            )
        } else {
            delay(animationDurationMs.toLong())
            onAnimationEnd?.invoke(safeIndex)
            onAnimationEndEvent?.invoke(
                safeIndex,
                TabsAnimationEvent(safeIndex, safeIndex, safeIndex.toFloat()),
            )
        }
    }

    AnimatedContent(
        targetState = safeIndex,
        modifier = modifier.fillMaxSize(),
        transitionSpec = {
            onAnimationStart?.invoke(initialState, targetState)
            transitionSpec()
        },
        label = "TabsContent",
    ) { page ->
        val shouldCompose =
            when {
                animationMode.deferTargetContentUntilAnimationEnds() -> page == safeIndex
                page in composeRange -> true
                else -> false
            }
        if (shouldCompose) {
            tabs[page].content()
        } else {
            Box(Modifier.fillMaxSize())
        }
    }
}
