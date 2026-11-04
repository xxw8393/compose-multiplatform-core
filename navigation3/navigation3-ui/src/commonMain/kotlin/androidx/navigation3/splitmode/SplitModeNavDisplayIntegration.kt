/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SinglePaneSceneStrategy

internal val LocalIsInsideSplitMode = compositionLocalOf { false }

@Composable
internal fun rememberLoadedSplitModeConfig(
    loader: () -> SplitModeConfig? = { SplitModeConfigLoader.loadFromFile() }
): SplitModeConfig = remember(loader) { SplitMode.ensureConfigLoaded(loader) }

@Composable
internal fun <T : Any> rememberNormalizedSplitModeBackStack(
    backStack: List<T>,
    config: SplitModeConfig,
    sceneStrategy: SceneStrategy<T>,
    entryProvider: (key: T) -> NavEntry<T>,
    isSplitModeEnabled: Boolean,
): List<T> {
    if (!isSplitModeEnabled) {
        return backStack
    }
    val splitModeStrategy = sceneStrategy as? TwoPaneSceneStrategy<T>
    if (splitModeStrategy?.canNormalizeBackStack != true) {
        return backStack
    }

    val currentBackStack = backStack.toList()
    var previousEffectiveBackStack by remember { mutableStateOf(currentBackStack) }

    // Related page key resolver for NavKey-based backStacks.
    val relatedKeyResolver = LocalRelatedPageKeyResolver.current

    // Page-flow pipeline: materialize -> inject -> override -> normalize.
    // Order matters: materialize related page before injection, then resolve
    // the detail mode override, then normalize.
    @Suppress("UNCHECKED_CAST")
    val typedResolver = relatedKeyResolver as? ((String) -> T?)
    val materialized = SplitModeRelatedPage.maybeMaterializeRelatedPage(
        previousSource = previousEffectiveBackStack,
        currentSource = currentBackStack,
        config = config,
        relatedKeyResolver = typedResolver,
    )
    val injected = SplitModeRelatedPage.maybeInjectRelatedPage(
        backStack = materialized,
        config = config,
        entryProvider = entryProvider,
        relatedKeyResolver = typedResolver,
    )
    val modeOverride = remember(injected, previousEffectiveBackStack, config) {
        resolveCurrentDetailModeOverride(
            previousBackStack = previousEffectiveBackStack,
            currentBackStack = injected,
            config = config,
            entryProvider = entryProvider
        )
    }

    val normalizedBackStack = normalizeBackStackForSplitMode(
        backStack = injected,
        config = config,
        entryProvider = entryProvider,
        currentDetailModeOverride = modeOverride
    )

    SideEffect {
        previousEffectiveBackStack = normalizedBackStack.toList()
    }

    return normalizedBackStack
}

@Composable
internal fun <T : Any> syncNormalizedBackStack(
    sourceBackStack: List<T>,
    effectiveBackStack: List<T>,
    isSplitModeEnabled: Boolean,
) {
    if (isSplitModeEnabled && sourceBackStack is MutableList<T> && effectiveBackStack != sourceBackStack) {
        // Display-only injection (source size 1, effective size 2) must NOT sync back
        // to the source stack; the related page is a framework display artifact.
        val isDisplayOnlyInjection = SplitModeRelatedPage.isDisplayOnlyRelatedInjection(
            source = sourceBackStack,
            effective = effectiveBackStack,
        )
        if (!isDisplayOnlyInjection) {
            SideEffect {
                sourceBackStack.replaceAllWithoutTransientEmpty(effectiveBackStack)
            }
        }
    }
}

internal fun <T : Any> popBackStackForSplitMode(
    sourceBackStack: List<T>,
    effectiveBackStack: List<T>,
    config: SplitModeConfig,
    isSplitModeEnabled: Boolean,
    entryProvider: (key: T) -> NavEntry<T>,
    fallbackOnBack: () -> Unit,
) {
    if (!isSplitModeEnabled || sourceBackStack !is MutableList<T> || effectiveBackStack.isEmpty()) {
        fallbackOnBack()
        return
    }

    // Home | related landing pair: forward to host (system back / exit).
    if (SplitModeRelatedPage.shouldIgnoreSplitModePop(effectiveBackStack, config, entryProvider)) {
        fallbackOnBack()
        return
    }

    val targetBackStack = effectiveBackStack.dropLast(1)
    sourceBackStack.replaceAllWithoutTransientEmpty(targetBackStack)
}

private fun <T> MutableList<T>.replaceAllWithoutTransientEmpty(target: List<T>) {
    if (target.isEmpty()) {
        clear()
        return
    }

    if (isEmpty()) {
        addAll(target)
        return
    }

    val overlapCount = minOf(size, target.size)
    for (index in 0 until overlapCount) {
        this[index] = target[index]
    }

    while (size > target.size) {
        removeAt(lastIndex)
    }

    for (index in overlapCount until target.size) {
        add(target[index])
    }
}

@Composable
internal fun <T : Any> rememberSplitModeSceneStrategyOrDefault(
    fallbackSceneStrategy: SceneStrategy<T>,
    config: SplitModeConfig,
    isSplitModeEnabled: Boolean,
): SceneStrategy<T> {
    val isInsideSplitMode = LocalIsInsideSplitMode.current
    val baseStrategy = if (
        fallbackSceneStrategy is SinglePaneSceneStrategy<*> &&
            isSplitModeEnabled &&
            !isInsideSplitMode
    ) {
        rememberSplitModeSceneStrategy<T>(config)
    } else {
        fallbackSceneStrategy
    }

    return baseStrategy
}

internal fun <T : Any> normalizeBackStackForSplitMode(
    backStack: List<T>,
    config: SplitModeConfig,
    entryProvider: (key: T) -> NavEntry<T>,
    currentDetailModeOverride: DetailNavigationMode? = null,
): List<T> {
    if (backStack.isEmpty()) return backStack

    // Shopping mode has its own normalization (left-pane replace folding,
    // transition page no-fold). Page-pairs mode does not fold by home anchor.
    if (config.isShoppingMode) {
        return normalizeShoppingBackStack(
            backStack = backStack,
            config = config,
            entryProvider = entryProvider,
            currentDetailModeOverride = currentDetailModeOverride,
        )
    }
    if (config.effectivePagePairs.isNotEmpty()) {
        // Page pairs do not collapse by home anchor.
        return backStack
    }

    // Default: home anchor folding (existing behavior).
    val entries = backStack.map(entryProvider)
    val anchorIndex = entries.indexOfFirst { isEligibleSplitHomePage(it, config) }
    if (anchorIndex < 0) {
        return backStack
    }
    if (anchorIndex == entries.lastIndex) {
        return backStack
    }
    if (currentDetailModeOverride == null) {
        return backStack
    }

    val currentDetailIndex = entries.lastIndex
    if (
        currentDetailModeOverride == DetailNavigationMode.Replace &&
            anchorIndex + 1 < currentDetailIndex
    ) {
        return backStack.subList(0, anchorIndex + 1) + backStack[currentDetailIndex]
    }
    return backStack
}

/**
 * Shopping normalization: only folds on Replace with stack depth > 2.
 * When the previous page is a transition page, does NOT fold (keeps the
 * transition page in the stack so selection can exclude it from the left pane).
 */
private fun <T : Any> normalizeShoppingBackStack(
    backStack: List<T>,
    config: SplitModeConfig,
    entryProvider: (key: T) -> NavEntry<T>,
    currentDetailModeOverride: DetailNavigationMode?,
): List<T> {
    if (backStack.size <= 2) return backStack
    if (currentDetailModeOverride != DetailNavigationMode.Replace) return backStack
    val entries = backStack.map(entryProvider)
    // Previous page is a transition page: do not fold (keep it for right-replace).
    if (isTransPage(entries[entries.lastIndex - 1], config)) return backStack
    // Left-pane peer replace: drop the replaced right page.
    return backStack.dropLast(2) + backStack.last()
}

private data class SplitModeDetailContext<T : Any>(
    val anchorIndex: Int,
    val anchorKey: T,
    val detailKeys: List<T>,
)

private fun <T : Any> resolveSplitModeDetailContext(
    backStack: List<T>,
    config: SplitModeConfig,
    entryProvider: (key: T) -> NavEntry<T>,
): SplitModeDetailContext<T>? {
    if (backStack.isEmpty()) return null

    val entries = backStack.map(entryProvider)
    val anchorIndex = findSplitHomeEntry(entries, config)
    if (anchorIndex < 0) {
        return null
    }

    if (anchorIndex == entries.lastIndex) {
        return null
    }

    return SplitModeDetailContext(
        anchorIndex = anchorIndex,
        anchorKey = backStack[anchorIndex],
        detailKeys = backStack.subList(anchorIndex + 1, backStack.size),
    )
}

private fun <T> List<T>.startsWithPrefix(prefix: List<T>): Boolean {
    if (prefix.size > size) return false
    for (index in prefix.indices) {
        if (this[index] != prefix[index]) return false
    }
    return true
}

private fun <T : Any> resolveCurrentDetailModeOverride(
    previousBackStack: List<T>,
    currentBackStack: List<T>,
    config: SplitModeConfig,
    entryProvider: (key: T) -> NavEntry<T>,
): DetailNavigationMode? {
    if (currentBackStack.size <= previousBackStack.size) {
        return null
    }
    if (!currentBackStack.startsWithPrefix(previousBackStack)) {
        return null
    }

    val previousContext =
        resolveSplitModeDetailContext(
            backStack = previousBackStack,
            config = config,
            entryProvider = entryProvider,
        )
    val currentContext =
        resolveSplitModeDetailContext(
            backStack = currentBackStack,
            config = config,
            entryProvider = entryProvider,
        )
    if (currentContext == null) {
        return null
    }
    if (previousContext == null) {
        return DetailNavigationMode.Replace
    }
    if (previousContext.anchorKey != currentContext.anchorKey) {
        return null
    }

    val previousDetailKeys = previousContext.detailKeys
    val currentDetailKeys = currentContext.detailKeys
    if (currentDetailKeys.size <= previousDetailKeys.size) {
        return null
    }
    if (!currentDetailKeys.startsWithPrefix(previousDetailKeys)) {
        return DetailNavigationMode.Replace
    }

    val paneMode = resolveDetailModeFromInteractionPane()
    if (paneMode != null) {
        return paneMode
    }

    // Shopping: landing (home|related) then push with unknown pane defaults to Stack,
    // so a forward push from the right pane keeps the previous page on the left
    // (right-push-left). Left-pane peer switches are still handled above via the
    // explicit SplitPane.Left -> Replace interaction signal.
    if (config.isShoppingMode &&
        SplitModeRelatedPage.isShoppingHomeRelatedRoot(previousBackStack, config, entryProvider) &&
        currentBackStack.size == previousBackStack.size + 1
    ) {
        return DetailNavigationMode.Stack
    }

    // If the visible detail chain was extended from the same split-mode home anchor and there is
    // no contrary interaction signal, prefer preserving the existing detail stack. This avoids
    // collapsing rememberSaveable state when a right-pane navigation happens before the pane
    // interaction tracker has reliable input.
    return DetailNavigationMode.Stack
}

private fun resolveDetailModeFromInteractionPane(): DetailNavigationMode? {
    return when (SplitModePaneNavigationTracker.peekRecentInteractionPane()) {
        SplitPane.Left -> DetailNavigationMode.Replace
        SplitPane.Right -> DetailNavigationMode.Stack
        null -> null
    }
}
