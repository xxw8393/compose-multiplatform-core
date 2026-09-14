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
    val modeOverride = remember(currentBackStack, previousEffectiveBackStack, config) {
        resolveCurrentDetailModeOverride(
            previousBackStack = previousEffectiveBackStack,
            currentBackStack = currentBackStack,
            config = config,
            entryProvider = entryProvider
        )
    }

    val normalizedBackStack = normalizeBackStackForSplitMode(
        backStack = currentBackStack,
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
        SideEffect {
            sourceBackStack.replaceAllWithoutTransientEmpty(effectiveBackStack)
        }
    }
}

internal fun <T : Any> popBackStackForSplitMode(
    sourceBackStack: List<T>,
    effectiveBackStack: List<T>,
    isSplitModeEnabled: Boolean,
    fallbackOnBack: () -> Unit,
) {
    if (!isSplitModeEnabled || sourceBackStack !is MutableList<T> || effectiveBackStack.isEmpty()) {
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
    val anchorIndex = entries.indexOfFirst { isEligibleSplitHomePage(it, config) }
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

