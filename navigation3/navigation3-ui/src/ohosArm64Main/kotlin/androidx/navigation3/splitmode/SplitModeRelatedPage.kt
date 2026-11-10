/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.runtime.NavEntry

/**
 * Related-page display injection and materialization for shopping mode.
 *
 * The related page is shown alongside the home page on cold start (display-only
 * injection) without writing back to the source back stack. It is materialized
 * into the real back stack only when the user advances from the right pane,
 * ensuring it does not stay pinned on the left after drilling into sub-pages.
 */
internal object SplitModeRelatedPage {

    /**
     * Injects the related page into the effective back stack for display when the
     * source stack has only the home page. Does NOT write back to the source stack;
     * the caller decides whether to sync via [isDisplayOnlyRelatedInjection].
     *
     * Returns the input back stack unchanged when:
     * - not in shopping mode, or
     * - no effective related page, or
     * - the stack size is not exactly 1 (already has detail pages), or
     * - the single entry is not an eligible home page.
     */
    fun <T : Any> maybeInjectRelatedPage(
        backStack: List<T>,
        config: SplitModeConfig,
        entryProvider: (key: T) -> NavEntry<T>,
        relatedKeyResolver: ((String) -> T?)? = null,
    ): List<T> {
        val related = config.effectiveRelatedPage ?: return backStack
        if (!config.isShoppingMode) return backStack
        if (backStack.size != 1) return backStack
        val homeKey = backStack[0]
        val homeEntry = entryProvider(homeKey)
        if (!isEligibleSplitHomePage(homeEntry, config)) return backStack
        val relatedKey = resolveRelatedKey<T>(related, homeKey, relatedKeyResolver)
            ?: return backStack
        return listOf(homeKey, relatedKey)
    }

    /**
     * Materializes the related page into the real back stack when the user advances
     * from the right pane. When [previousSource] had only the home page and
     * [currentSource] grew to two pages with a right-pane interaction, the related
     * page is inserted between home and the new page so subsequent selection shows
     * `left = related, right = next`.
     *
     * Left-pane or unknown-pane navigation does not materialize, keeping the stack
     * as `[Home, next]`.
     */
    fun <T : Any> maybeMaterializeRelatedPage(
        previousSource: List<T>,
        currentSource: List<T>,
        config: SplitModeConfig,
        relatedKeyResolver: ((String) -> T?)? = null,
    ): List<T> {
        val related = config.effectiveRelatedPage ?: return currentSource
        if (!config.isShoppingMode) return currentSource
        if (currentSource.size != 2) return currentSource

        val homeKey: T = when {
            previousSource.size == 1 -> previousSource[0]
            previousSource.size == 2 -> {
                val relatedKey = resolveRelatedKey<T>(related, previousSource[0], relatedKeyResolver)
                if (relatedKey != null && previousSource[1] == relatedKey) {
                    previousSource[0]
                } else {
                    return currentSource
                }
            }
            else -> return currentSource
        }

        if (currentSource[0] != homeKey) {
            return currentSource
        }

        val nextKey = currentSource.last()
        val relatedKey = resolveRelatedKey<T>(related, homeKey, relatedKeyResolver)
            ?: return currentSource

        // Guard: the "next" page is the related page itself. This covers two cases:
        // 1. The user navigated directly to the related page — materializing would
        //    produce [home, related, related], composing the same contentKey in both
        //    panes and crashing SaveableStateProvider ("Key ... was used multiple times").
        // 2. A stable landing pair re-run (previousSource == currentSource == [home,
        //    related]) — the pipeline recomposes without navigation; appending another
        //    related instance duplicates the key the same way.
        if (nextKey == relatedKey) {
            return currentSource
        }

        // Only skip materialization when left pane is confirmed.
        // null (unknown/expired) still materializes — needed when tracker
        // doesn't capture input on certain platforms.
        if (SplitModePaneNavigationTracker.peekRecentInteractionPane() == SplitPane.Left) {
            return currentSource
        }
        return listOf(homeKey, relatedKey, nextKey)
    }

    /** True when [effective] is a display-only injection of [source] (size 1 -> 2). */
    fun <T : Any> isDisplayOnlyRelatedInjection(
        source: List<T>,
        effective: List<T>,
    ): Boolean =
        source.size == 1 && effective.size == 2 && source[0] == effective[0]

    /**
     * True when the pop should be forwarded to the host (system back) rather than
     * an in-app pop. This happens when the effective stack is the home | related
     * landing pair: popping here should exit, not leave a blank two-pane.
     */
    fun <T : Any> shouldIgnoreSplitModePop(
        effectiveBackStack: List<T>,
        config: SplitModeConfig,
        entryProvider: (key: T) -> NavEntry<T>,
    ): Boolean {
        if (!config.isShoppingMode) return false
        if (effectiveBackStack.size != 2) return false
        val homeEntry = entryProvider(effectiveBackStack[0])
        if (!isEligibleSplitHomePage(homeEntry, config)) return false
        val related = config.effectiveRelatedPage ?: return false
        return pageNamesMatch(entryProvider(effectiveBackStack[1]), related)
    }

    /**
     * True when [previous] is the shopping home | related landing pair
     * (home on left, related on right) used to detect "landing then push"
     * Replace folding.
     */
    fun <T : Any> isShoppingHomeRelatedRoot(
        previous: List<T>,
        config: SplitModeConfig,
        entryProvider: (key: T) -> NavEntry<T>,
    ): Boolean {
        if (!config.isShoppingMode) return false
        if (previous.size != 2) return false
        val homeEntry = entryProvider(previous[0])
        if (!isEligibleSplitHomePage(homeEntry, config)) return false
        val related = config.effectiveRelatedPage ?: return false
        return pageNamesMatch(entryProvider(previous[1]), related)
    }
}

/**
 * Resolves a related page name string to a backStack key.
 *
 * - String backStacks: the name IS the key (legacy support).
 * - NavKey backStacks: uses [relatedKeyResolver] if provided, otherwise skips.
 */
private fun <T : Any> resolveRelatedKey(
    relatedPageName: String,
    sampleKey: T,
    relatedKeyResolver: ((String) -> T?)?,
): T? {
    // String-based backStack: use the name directly.
    if (sampleKey is String) {
        @Suppress("UNCHECKED_CAST")
        return relatedPageName as T
    }
    // NavKey-based backStack: delegate to the resolver.
    return relatedKeyResolver?.invoke(relatedPageName)
}
