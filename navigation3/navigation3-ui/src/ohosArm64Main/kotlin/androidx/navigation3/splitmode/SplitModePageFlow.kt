/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.pageName

/**
 * Page flow selection and routing for split mode.
 *
 * This object holds the mode constants and the single entry point [resolveTwoPaneState]
 * that routes to either shopping or navigation selection by [SplitModeConfig.mode].
 *
 * Design rule: shopping and page-pairs must share the same [resolveTwoPaneState];
 * `mode` discriminates which branch runs, avoiding two implementations fighting
 * over the same function.
 */
internal object SplitModePageFlow {
    /** Shopping mode: left = previous page, right = latest; forward = right-push-left. */
    internal const val MODE_SHOPPING: Int = SplitModeConfig.MODE_SHOPPING

    /** Navigation mode (default): uses [SplitModeConfig.pagePairs] for paired split. */
    internal const val MODE_NAVIGATION: Int = SplitModeConfig.MODE_NAVIGATION
}

/** True when [SplitModeConfig.mode] is shopping (0). */
internal val SplitModeConfig.isShoppingMode: Boolean
    get() = mode == SplitModePageFlow.MODE_SHOPPING

/**
 * The effective related page, or null when:
 * - shopping mode is off, or
 * - [SplitModeConfig.relatedPage] is blank, or
 * - it contains unsupported params (`?` / `(` / `=`), or
 * - [SplitModeConfig.homePage] is missing.
 */
internal val SplitModeConfig.effectiveRelatedPage: String?
    get() {
        if (!isShoppingMode) return null
        val related = relatedPage ?: return null
        if (related.isBlank()) return null
        if (relatedPageHasUnsupportedParams(related)) return null
        if (homePage.isNullOrBlank()) return null
        return related
    }

/** Transition pages; empty unless in shopping mode. */
internal val SplitModeConfig.effectiveTransPages: List<String>
    get() = if (isShoppingMode) transPages else emptyList()

/** Page pairs; empty when in shopping mode (mode=0 ignores JSON pairs). */
internal val SplitModeConfig.effectivePagePairs: List<SplitModePagePair>
    get() = if (isShoppingMode) emptyList() else pagePairs

/** Normalizes a page name for matching: trim + lowercase. */
internal fun normalizeSplitPageName(value: String): String = value.trim().lowercase()

private fun relatedPageHasUnsupportedParams(value: String): Boolean =
    value.any { it == '?' || it == '(' || it == '=' }

/** Returns the runtime page name of the given entry. */
internal fun <T : Any> getPageName(entry: NavEntry<T>): String = entry.pageName()

/** True if [entry]'s page name matches [pageName] (trim + lowercase). */
internal fun <T : Any> pageNamesMatch(entry: NavEntry<T>, pageName: String): Boolean =
    normalizeSplitPageName(getPageName(entry)) == normalizeSplitPageName(pageName)

/** True if [entry] is a transition page per [SplitModeConfig.effectiveTransPages]. */
internal fun <T : Any> isTransPage(entry: NavEntry<T>, config: SplitModeConfig): Boolean =
    config.effectiveTransPages.any { pageNamesMatch(entry, it) }

// ---------------------------------------------------------------------------
// resolveTwoPaneState — single entry point routed by mode
// ---------------------------------------------------------------------------

/**
 * The resolved two-pane selection result.
 *
 * @property leftEntry entry to render in the left pane (may equal right when single)
 * @property rightEntry entry to render in the right pane, or null for placeholder
 * @property useTwoPane false when the current state should not split (e.g. page-pairs
 *   configured but unmatched). When false the strategy falls back to single-pane but
 *   may still keep the TwoPaneScene for memory of the previous pane arrangement.
 */
internal data class TwoPaneState<T : Any>(
    val leftEntry: NavEntry<T>,
    val rightEntry: NavEntry<T>?,
    val useTwoPane: Boolean = true,
)

/**
 * Resolves which entries go to the left and right panes.
 *
 * Shopping mode ([SplitModePageFlow.MODE_SHOPPING]) selects left = previous page,
 * right = latest; navigation mode ([SplitModePageFlow.MODE_NAVIGATION]) matches
 * [SplitModeConfig.effectivePagePairs] or falls back to the home anchor.
 */
internal fun <T : Any> resolveTwoPaneState(
    entries: List<NavEntry<T>>,
    config: SplitModeConfig,
): TwoPaneState<T> =
    if (config.isShoppingMode) {
        resolveShoppingTwoPaneState(entries, config)
    } else {
        resolveNavigationTwoPaneState(entries, config)
    }

// ---------------------------------------------------------------------------
// Shopping selection
// ---------------------------------------------------------------------------

/**
 * Shopping selection: left = previous page (skipping transition pages),
 * right = latest page. Single-entry stacks keep the entry on the left with a null
 * right (placeholder). Same left/right content key clears the right to avoid
 * double composition.
 */
internal fun <T : Any> resolveShoppingTwoPaneState(
    entries: List<NavEntry<T>>,
    config: SplitModeConfig,
): TwoPaneState<T> {
    if (entries.isEmpty()) {
        error("resolveShoppingTwoPaneState requires at least one entry")
    }
    if (entries.size == 1) {
        return TwoPaneState(leftEntry = entries.last(), rightEntry = null)
    }
    val leftIndex = resolveShoppingLeftIndex(entries, config)
    val left = entries[leftIndex]
    val right = entries.last()
    if (left.contentKey == right.contentKey) {
        return TwoPaneState(leftEntry = left, rightEntry = null)
    }
    return TwoPaneState(leftEntry = left, rightEntry = right)
}

/**
 * Picks the left-pane index for shopping mode. Defaults to `lastIndex - 1`
 * (previous page) and skips transition pages so they stay on the right and
 * trigger a right-replace instead of becoming the left pane.
 */
internal fun <T : Any> resolveShoppingLeftIndex(
    entries: List<NavEntry<T>>,
    config: SplitModeConfig,
): Int {
    var left = entries.lastIndex - 1
    while (left >= 0 && isTransPage(entries[left], config)) left--
    return left.coerceAtLeast(0)
}

// ---------------------------------------------------------------------------
// Navigation (page pairs) selection
// ---------------------------------------------------------------------------

/**
 * Navigation selection: when [SplitModeConfig.effectivePagePairs] is non-empty,
 * the direct predecessor -> current pair must match a configured `from -> to`
 * to split. Unmatched pairs yield single-pane but keep the TwoPaneScene so the
 * previous pane arrangement is remembered. When no pairs are configured, the
 * home anchor behavior (left = home, right = latest) is preserved.
 */
internal fun <T : Any> resolveNavigationTwoPaneState(
    entries: List<NavEntry<T>>,
    config: SplitModeConfig,
): TwoPaneState<T> {
    val pairs = config.effectivePagePairs
    if (pairs.isNotEmpty()) {
        if (entries.size < 2) {
            return TwoPaneState(leftEntry = entries.last(), rightEntry = null, useTwoPane = false)
        }
        val from = entries[entries.lastIndex - 1]
        val to = entries.last()
        return if (matchesPagePair(from, to, pairs)) {
            TwoPaneState(leftEntry = from, rightEntry = to)
        } else {
            TwoPaneState(leftEntry = to, rightEntry = null, useTwoPane = false)
        }
    }
    // No pairs configured: home anchor (existing behavior).
    return resolveHomeAnchorTwoPaneState(entries, config)
}

/** Home anchor selection: left = home, right = latest (or null when only home). */
internal fun <T : Any> resolveHomeAnchorTwoPaneState(
    entries: List<NavEntry<T>>,
    config: SplitModeConfig,
): TwoPaneState<T> {
    val currentEntry = entries.last()
    val anchorIndex = entries.indexOfFirst { isEligibleSplitHomePage(it, config) }
    if (anchorIndex >= 0) {
        if (anchorIndex == entries.lastIndex) {
            return TwoPaneState(leftEntry = entries[anchorIndex], rightEntry = null)
        }
        return TwoPaneState(leftEntry = entries[anchorIndex], rightEntry = currentEntry)
    }
    return TwoPaneState(leftEntry = currentEntry, rightEntry = null)
}

/**
 * Matches whether the direct predecessor [fromEntry] -> [toEntry] corresponds to
 * any configured pair. `to: "*"` matches any direct target of `from`.
 */
internal fun <T : Any> matchesPagePair(
    fromEntry: NavEntry<T>,
    toEntry: NavEntry<T>,
    pairs: List<SplitModePagePair>,
): Boolean = pairs.any { pair ->
    pageNamesMatch(fromEntry, pair.from) && (
        normalizeSplitPageName(pair.to) == normalizeSplitPageName(SplitModePagePair.WILDCARD) ||
            pageNamesMatch(toEntry, pair.to)
        )
}

/** Scene key anchor for page-pairs mode, kept stable across unmatched/matched transitions. */
internal const val PAGE_PAIRS_SCENE_ANCHOR: String = "split-mode-page-pairs"

/** Scene key anchor for shopping mode. */
internal const val SHOPPING_SCENE_ANCHOR: String = "split-mode-shopping"
