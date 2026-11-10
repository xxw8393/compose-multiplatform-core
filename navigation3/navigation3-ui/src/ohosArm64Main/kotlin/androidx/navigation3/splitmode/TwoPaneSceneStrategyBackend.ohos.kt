/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import kotlin.concurrent.AtomicReference

/**
 * HarmonyOS implementation of the [SplitModeSceneBackend] seam.
 *
 * Carries the scene calculation that used to live inside
 * [TwoPaneSceneStrategy.calculateScene] (commonMain shell), plus the internal
 * home/detail resolution helpers used by the normalization pipeline. All referenced
 * types ([TwoPaneScene], [SplitModePageFlow], [FullScreenPageResolver],
 * [SplitModePageComplexityRegistry], [SplitModeMetadata]) live in this source set.
 */
internal object OhosSplitModeSceneBackend : SplitModeSceneBackend<Any> {

    // FullScreenPageResolver is cached per config so the lazy-computed fullScreenPageSet
    // is not discarded on every calculateScene call.
    //
    // Multi-window (App Multiplier) runs scene calculation on per-window composition
    // threads, so this singleton cache must be thread-safe: an immutable map swapped
    // via CAS. Losing a race only duplicates resolver creation — the resolver is a
    // deterministic function of config, so duplicate instances are equivalent.
    private val fullScreenResolvers =
        AtomicReference<Map<SplitModeConfig, FullScreenPageResolver>>(emptyMap())

    private fun resolverFor(config: SplitModeConfig): FullScreenPageResolver {
        fullScreenResolvers.value[config]?.let { return it }
        val created = FullScreenPageResolver(config)
        while (true) {
            val current = fullScreenResolvers.value
            val existing = current[config]
            if (existing != null) return existing
            if (fullScreenResolvers.compareAndSet(current, current + (config to created))) {
                return created
            }
        }
    }

    override fun calculateScene(
        strategy: TwoPaneSceneStrategy<Any>,
        entries: List<NavEntry<Any>>,
    ): Scene<Any>? {
        if (entries.isEmpty()) {
            return null
        }

        val config = strategy.config
        val currentEntry = entries.last()
        val paneState = resolveTwoPaneState(entries, config)
        val homeEntry = paneState.leftEntry
        val fullScreenResolver = resolverFor(config)
        val isCurrentFullScreen = fullScreenResolver.isFullScreenEntry(currentEntry)
        // Shopping mode stays in TwoPane even when the right pane is null (placeholder),
        // to avoid SinglePane <-> TwoPane toggling causing nested AnimatedContent white screens.
        val canUseTwoPane = strategy.canNormalizeBackStack
        // Page-pairs mode keeps the TwoPaneScene even when unmatched (single-pane) so the
        // previous pane arrangement is remembered for the next matched transition.
        val keepSplitSceneForPagePairs =
            canUseTwoPane && config.effectivePagePairs.isNotEmpty()

        val layoutMode =
            when {
                isCurrentFullScreen && canUseTwoPane && paneState.useTwoPane ->
                    SplitModeLayoutMode.DetailFullScreen
                canUseTwoPane && paneState.useTwoPane -> SplitModeLayoutMode.TwoPane
                // Shopping mode with null right pane still enters TwoPane to keep the scene stable.
                canUseTwoPane && config.isShoppingMode -> SplitModeLayoutMode.TwoPane
                else -> SplitModeLayoutMode.SinglePane
            }

        val useSplitSceneForSinglePane =
            layoutMode == SplitModeLayoutMode.SinglePane &&
                strategy.singlePaneBridgeState?.shouldRenderBridge(entries) == true

        if (layoutMode == SplitModeLayoutMode.SinglePane &&
            !useSplitSceneForSinglePane &&
            !keepSplitSceneForPagePairs
        ) {
            return null
        }

        val paneConfigurationKey =
            if (strategy.treatAsSquareDevice || evaluateSplitModeDecision(
                    config = config,
                    screenWidth = strategy.screenWidth,
                    screenHeight = strategy.screenHeight,
                    treatAsSquareDevice = strategy.treatAsSquareDevice,
                    forceSinglePane = strategy.forceSinglePane,
                ).windowType == SplitModeWindowType.Square
            ) {
                SplitModeWindowType.Square
            } else {
                SplitModeWindowType.Wide
            }
        val paneOptions =
            if (paneConfigurationKey == SplitModeWindowType.Square) config.squareSplit else config.wideSplit

        @Suppress("UNCHECKED_CAST")
        return TwoPaneScene(
            homeEntry = homeEntry as NavEntry<Any>,
            detailEntry = paneState.rightEntry as NavEntry<Any>?,
            currentEntry = currentEntry,
            layoutMode = layoutMode,
            allEntries = entries,
            config = config,
            paneOptions = paneOptions,
            paneConfigurationKey = paneConfigurationKey,
            useStableSceneKey = canUseTwoPane || useSplitSceneForSinglePane || keepSplitSceneForPagePairs,
            disableSceneTransitions = canUseTwoPane || useSplitSceneForSinglePane || keepSplitSceneForPagePairs,
        )
    }
}

/** HarmonyOS: full split-mode scene calculation. */
internal actual fun <T : Any> splitModeSceneBackend(): SplitModeSceneBackend<T> {
    @Suppress("UNCHECKED_CAST")
    return OhosSplitModeSceneBackend as SplitModeSceneBackend<T>
}

// ---------------------------------------------------------------------------
// Home / detail resolution helpers (migrated from TwoPaneSceneStrategy.kt)
// ---------------------------------------------------------------------------

internal enum class DetailNavigationMode {
    Replace,
    Stack,
}

private val DEFAULT_HOME_PAGE_WHITELIST = listOf("main", "home", "index", "root")
private val DEFAULT_HOME_PAGE_BLACKLIST = listOf("guide", "load", "splash", "login", "privacy")
private val DEFAULT_HOME_PAGE_WHITELIST_NORMALIZED = DEFAULT_HOME_PAGE_WHITELIST.map(::normalizePageName)
private val DEFAULT_HOME_PAGE_BLACKLIST_NORMALIZED = DEFAULT_HOME_PAGE_BLACKLIST.map(::normalizePageName)

internal fun <T : Any> isHomePage(entry: NavEntry<T>, config: SplitModeConfig): Boolean {
    val pageName = getPageName(entry)
    val normalizedPageName = normalizePageName(pageName)
    val pageId = splitModePageId(entry)

    val configuredHomePage = config.homePage
    if (configuredHomePage != null && normalizedPageName == normalizePageName(configuredHomePage)) {
        return true
    }

    val whitelistHit = DEFAULT_HOME_PAGE_WHITELIST_NORMALIZED.firstOrNull { keyword ->
        keyword.isNotEmpty() && normalizedPageName.contains(keyword)
    }
    if (whitelistHit != null) {
        return true
    }

    val blacklistHit = DEFAULT_HOME_PAGE_BLACKLIST_NORMALIZED.firstOrNull { keyword ->
        keyword.isNotEmpty() && normalizedPageName.contains(keyword)
    }
    if (blacklistHit != null) {
        return false
    }

    val pageComplexity = SplitModePageComplexityRegistry.get(pageId)
    if (
        pageComplexity != null &&
            pageComplexity.nodeCount > HOME_PAGE_NODE_COUNT_THRESHOLD &&
            pageComplexity.depth > HOME_PAGE_DEPTH_THRESHOLD
    ) {
        return true
    }

    return false
}

internal fun <T : Any> isEligibleSplitHomePage(
    entry: NavEntry<T>,
    config: SplitModeConfig
): Boolean {
    val configuredHomePage = config.homePage
    if (configuredHomePage != null) {
        if (normalizePageName(getPageName(entry)) == normalizePageName(configuredHomePage)) {
            return true
        }
    }
    return isHomePage(entry, config)
}

internal fun <T : Any> findSplitHomeEntry(
    entries: List<NavEntry<T>>,
    config: SplitModeConfig
): Int {
    val configuredHomePage = config.homePage
    if (configuredHomePage != null) {
        val configMatchIndex = entries.indexOfFirst {
            normalizePageName(getPageName(it)) == normalizePageName(configuredHomePage)
        }
        if (configMatchIndex >= 0) return configMatchIndex
    }
    return entries.indexOfFirst { isHomePage(it, config) }
}

internal fun <T : Any> isExplicitDetailEntry(
    entry: NavEntry<T>,
    config: SplitModeConfig
): Boolean {
    if (entry.metadata[SplitModeMetadata.DETAIL_NAVIGATION_MODE] is String) {
        return true
    }

    when (entry.metadata[SplitModeMetadata.NODE_ROLE] as? String) {
        SplitModeMetadata.NODE_ROLE_DETAIL_CHILD,
        SplitModeMetadata.NODE_ROLE_DETAIL_ROOT -> return true
    }

    return false
}

internal fun <T : Any> isDetailEntry(
    entry: NavEntry<T>,
    config: SplitModeConfig
): Boolean {
    if (isEligibleSplitHomePage(entry, config)) {
        return false
    }
    if (isExplicitDetailEntry(entry, config)) {
        return true
    }
    return true
}


internal fun <T : Any> findFirstHomeEntry(
    entries: List<NavEntry<T>>,
    config: SplitModeConfig
): NavEntry<T> {
    val index = findSplitHomeEntry(entries, config)
    return if (index >= 0) entries[index] else entries.last()
}

internal fun <T : Any> resolveDetailNavigationMode(
    entry: NavEntry<T>,
    config: SplitModeConfig
): DetailNavigationMode {
    when (entry.metadata[SplitModeMetadata.DETAIL_NAVIGATION_MODE] as? String) {
        SplitModeMetadata.DETAIL_MODE_STACK -> return DetailNavigationMode.Stack
        SplitModeMetadata.DETAIL_MODE_REPLACE -> return DetailNavigationMode.Replace
    }

    when (entry.metadata[SplitModeMetadata.NODE_ROLE] as? String) {
        SplitModeMetadata.NODE_ROLE_DETAIL_CHILD -> return DetailNavigationMode.Stack
        SplitModeMetadata.NODE_ROLE_DETAIL_ROOT -> return DetailNavigationMode.Replace
    }

    // Default to Replace: in split mode, navigating from the home panel replaces the
    // right panel content rather than stacking, matching HarmonyOS native behavior.
    // Stack mode is reserved for detail-chain drill-down from the right panel.
    return DetailNavigationMode.Replace
}

private fun normalizePageName(value: String): String {
    return value.trim().lowercase()
}
