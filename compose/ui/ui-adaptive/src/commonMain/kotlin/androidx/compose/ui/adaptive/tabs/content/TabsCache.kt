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
/** Resolves which tab pages should remain composed based on cache settings. */

package androidx.compose.ui.adaptive.tabs.content

import androidx.compose.ui.adaptive.tabs.model.TabsCacheMode

/**
 * Computes the page index range to keep composed for [cachedCount] and [cacheMode].
 *
 * @param cachedCount -1 caches all pages; ≥0 is the mode-specific window radius or count cap.
 * @param latestSwitchedIndices Recently switched pages (newest first); used by [TabsCacheMode.CACHE_LATEST_SWITCHED].
 */
internal fun resolveTabsCachedPageRange(
    selectedIndex: Int,
    lastIndex: Int,
    cachedCount: Int,
    cacheMode: TabsCacheMode,
    latestSwitchedIndices: List<Int> = emptyList(),
): IntRange {
    if (lastIndex < 0) return 0..0
    val center = selectedIndex.coerceIn(0, lastIndex)
    if (cachedCount < 0) return 0..lastIndex

    return when (cacheMode) {
        TabsCacheMode.CACHE_BOTH_SIDE -> {
            val n = cachedCount.coerceAtLeast(0)
            (center - n).coerceAtLeast(0)..(center + n).coerceAtMost(lastIndex)
        }
        TabsCacheMode.CACHE_LATEST_SWITCHED -> {
            val indices = linkedSetOf(center)
            latestSwitchedIndices
                .take(cachedCount.coerceAtLeast(0))
                .forEach { idx ->
                    if (idx in 0..lastIndex) indices.add(idx)
                }
            val sorted = indices.sorted()
            sorted.first()..sorted.last()
        }
    }
}

/** Union of preload window (centered on [focusIndex]) and cache window (centered on [selectedIndex]). */
internal fun resolveTabsComposePageRange(
    focusIndex: Int,
    selectedIndex: Int,
    lastIndex: Int,
    preloadRadius: Int,
    cachedCount: Int,
    cacheMode: TabsCacheMode,
    latestSwitchedIndices: List<Int> = emptyList(),
): IntRange {
    if (lastIndex < 0) return 0..0
    val preload = parallaxVisiblePageRange(focusIndex, lastIndex, preloadRadius)
    val cache =
        resolveTabsCachedPageRange(
            selectedIndex,
            lastIndex,
            cachedCount,
            cacheMode,
            latestSwitchedIndices,
        )
    return minOf(preload.first, cache.first)..maxOf(preload.last, cache.last)
}
