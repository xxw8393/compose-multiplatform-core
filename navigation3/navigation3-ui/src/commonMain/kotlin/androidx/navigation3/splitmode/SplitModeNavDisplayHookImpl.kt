/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.graphics.kLog
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.SaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SinglePaneSceneStrategy

/**
 * Split mode implementation of [NavDisplaySplitModeHook].
 *
 * Encapsulates all split mode logic that was previously embedded directly in NavDisplay.kt:
 * - backStack normalization
 * - sceneStrategy replacement
 * - complexity decorator injection
 * - replacement instance handling (replace/stack mode switching)
 * - onBack wrapping
 * - current page name logging (replaces the original println, now uses kLog.d)
 *
 * NavDisplay.kt retains only two call sites and has no knowledge of split mode internals,
 * minimizing conflicts when rebasing against the JB upstream.
 */
internal object SplitModeNavDisplayHookImpl : NavDisplaySplitModeHook {

    @Composable
    override fun <T : Any> rememberBackStackHookResult(
        backStack: List<T>,
        sceneStrategies: List<SceneStrategy<T>>,
        entryDecorators: List<NavEntryDecorator<T>>,
        entryProvider: (key: T) -> NavEntry<T>,
        onBack: () -> Unit,
    ): BackStackHookResult<T> {
        val loadedSplitModeConfig = rememberLoadedSplitModeConfig()
        val navDisplayId = LocalNavDisplayId.current
        val homeNavId = loadedSplitModeConfig.homeNavigationId
        val configuredId = homeNavId?.trim()?.takeIf { it.isNotEmpty() }
        val suppressSplitMode =
            if (configuredId == null) {
                isNestedSplitModeSuppressed()
            } else {
                navDisplayId != configuredId || isNestedSplitModeSuppressed()
            }
        val splitModeConfig =
            if (suppressSplitMode) SplitModeConfig.Disabled else loadedSplitModeConfig
        val isSplitModeEnabled = SplitMode.isEnabled && !suppressSplitMode
        val fallbackStrategy = remember { SinglePaneSceneStrategy<T>() }
        val strategiesWithFallback =
            if (
                sceneStrategies.any {
                    it is SinglePaneSceneStrategy<*> || it is TwoPaneSceneStrategy<*>
                }
            ) {
                sceneStrategies
            } else {
                sceneStrategies + fallbackStrategy
            }
        val effectiveSceneStrategies =
            strategiesWithFallback.map { strategy ->
                rememberSplitModeSceneStrategyOrDefault(
                    fallbackSceneStrategy = strategy,
                    config = splitModeConfig,
                    isSplitModeEnabled = isSplitModeEnabled,
                )
            }
        // Leave custom strategy chains to SceneState without rewriting their stack or callbacks.
        val normalizationStrategy = effectiveSceneStrategies.firstOrNull() ?: fallbackStrategy
        val handlesSplitBackStack =
            isSplitModeEnabled && normalizationStrategy is TwoPaneSceneStrategy<*>
        val effectiveBackStack =
            rememberNormalizedSplitModeBackStack(
                backStack = backStack,
                config = splitModeConfig,
                sceneStrategy = normalizationStrategy,
                entryProvider = entryProvider,
                isSplitModeEnabled = handlesSplitBackStack,
            )
        val complexityDecorator = rememberSplitModePageComplexityNavEntryDecorator<T>()

        // Replace the default SaveableStateHolderNavEntryDecorator with a split-mode-aware version
        // that protects saveable state from being cleared when a key is temporarily removed from
        // effectiveBackStack due to normalize collapsing (but still present in the source backStack).
        // rememberSaveableStateHolder() must be called at Composable scope (not inside remember{}).
        val delegateSaveableStateHolder = rememberSaveableStateHolder()
        val protectedSaveableStateHolder = remember(delegateSaveableStateHolder) {
            SplitModeProtectedSaveableStateHolder(delegate = delegateSaveableStateHolder)
        }
        // Update the protection predicate on every recomposition so it always sees the latest
        // backStack and entryProvider without recreating the holder (which would lose saved state).
        protectedSaveableStateHolder.isKeyProtected = { contentKey ->
            backStack.any { k -> entryProvider(k).contentKey == contentKey }
        }
        val protectedSaveableDecorator = rememberSaveableStateHolderNavEntryDecorator<T>(
            saveableStateHolder = protectedSaveableStateHolder
        )

        // Replace any SaveableStateHolderNavEntryDecorator in the incoming list with our protected
        // version. If none is present (caller provided a custom list without it), prepend ours.
        val decoratorsWithProtection: List<NavEntryDecorator<T>> = run {
            val hasExisting = entryDecorators.any { it is SaveableStateHolderNavEntryDecorator<*> }
            if (hasExisting) {
                entryDecorators.map { decorator ->
                    if (decorator is SaveableStateHolderNavEntryDecorator<*>) {
                        @Suppress("UNCHECKED_CAST")
                        protectedSaveableDecorator as NavEntryDecorator<T>
                    } else {
                        decorator
                    }
                }
            } else {
                listOf(protectedSaveableDecorator) + entryDecorators
            }
        }

        val effectiveEntryDecorators: List<NavEntryDecorator<T>> =
            if (isSplitModeEnabled && complexityDecorator != null) {
                listOf(complexityDecorator) + decoratorsWithProtection
            } else {
                decoratorsWithProtection
            }

        syncNormalizedBackStack(
            sourceBackStack = backStack,
            effectiveBackStack = effectiveBackStack,
            isSplitModeEnabled = handlesSplitBackStack,
        )

        val replacementInstance = rememberSplitModeReplacementInstance(
            sourceBackStack = backStack,
            effectiveBackStack = effectiveBackStack,
            isSplitModeEnabled = handlesSplitBackStack,
        )

        // Wrap replacement-instance handling inside the entryProvider so that
        // NavDisplay.kt does not need to know about buildSplitModeAwareNavEntries.
        val effectiveEntryProvider: (key: T) -> NavEntry<T> = remember(
            effectiveBackStack.toList(),
            replacementInstance,
            handlesSplitBackStack,
            entryProvider,
        ) {
            buildSplitModeAwareEntryProvider(
                backStack = effectiveBackStack,
                isSplitModeEnabled = handlesSplitBackStack,
                replacementInstance = replacementInstance,
                entryProvider = entryProvider,
            )
        }

        return BackStackHookResult(
            effectiveSceneStrategies = effectiveSceneStrategies,
            effectiveBackStack = effectiveBackStack,
            effectiveEntryDecorators = effectiveEntryDecorators,
            effectiveOnBack =
                if (handlesSplitBackStack) {
                    {
                        popBackStackForSplitMode(
                            sourceBackStack = backStack,
                            effectiveBackStack = effectiveBackStack,
                            config = splitModeConfig,
                            isSplitModeEnabled = true,
                            entryProvider = entryProvider,
                            fallbackOnBack = onBack,
                        )
                    }
                } else {
                    onBack
                },
            effectiveEntryProvider = effectiveEntryProvider,
        )
    }

    /**
     * Logs the current page name to help developers configure homePage / fullScreenPages.
     *
     * Replaces the original `println` in NavDisplay.kt with kLog.d, and only emits
     * when split mode is enabled to avoid polluting production logs.
     */
    @Composable
    override fun <T : Any> ObserveCurrentEntry(entries: List<NavEntry<T>>) {
        val homeNavId = SplitMode.config.homeNavigationId
        val configuredId = homeNavId?.trim()?.takeIf { it.isNotEmpty() }
        if (configuredId == null) {
            if (isNestedSplitModeSuppressed()) return
        } else {
            if (LocalNavDisplayId.current != configuredId || isNestedSplitModeSuppressed()) return
        }
        if (!SplitMode.isEnabled) return
        val currentEntry = entries.last()
        val config = SplitMode.config
        val modeLabel = if (config.isShoppingMode) "shopping" else "navigation"
        LaunchedEffect(currentEntry.contentKey) {
            kLog.d("[NavDisplay] currentPageName=${currentEntry.pageName()} mode=$modeLabel")
        }
    }
}

/**
 * Builds an entryProvider that applies split mode replacement-instance key rewriting.
 *
 * The original buildSplitModeAwareNavEntries processed the entire backStack at once.
 * This version returns a per-key provider that is compatible with NavDisplay's call pattern.
 */
private fun <T : Any> buildSplitModeAwareEntryProvider(
    backStack: List<T>,
    isSplitModeEnabled: Boolean,
    replacementInstance: SplitModeReplacementInstance<T>?,
    entryProvider: (key: T) -> NavEntry<T>,
): (key: T) -> NavEntry<T> {
    if (!isSplitModeEnabled) return entryProvider

    // Pre-compute occurrence counts and effective contentKeys for the entire backStack.
    val contentKeyOccurrences = mutableMapOf<Any, Int>()
    val lastIndex = backStack.lastIndex
    val contentKeyMap = backStack.mapIndexed { index, key ->
        val entry = entryProvider(key)
        val occurrence = (contentKeyOccurrences[entry.contentKey] ?: 0) + 1
        contentKeyOccurrences[entry.contentKey] = occurrence

        val replacementSerial =
            if (index == lastIndex && replacementInstance?.key == key) {
                replacementInstance.serial
            } else {
                null
            }
        val effectiveContentKey = when {
            replacementSerial != null ->
                splitModeInstanceContentKey(entry.contentKey, "replace", replacementSerial)
            occurrence > 1 ->
                splitModeInstanceContentKey(entry.contentKey, "stack", occurrence)
            else -> entry.contentKey
        }
        key to effectiveContentKey
    }.toMap()

    return { key ->
        val entry = entryProvider(key)
        val effectiveContentKey = contentKeyMap[key] ?: entry.contentKey
        if (effectiveContentKey == entry.contentKey) {
            entry
        } else {
            NavEntry(
                key = key,
                contentKey = effectiveContentKey,
                metadata = entry.metadata,
            ) {
                entry.Content()
            }
        }
    }
}

private fun splitModeInstanceContentKey(
    originalContentKey: Any,
    mode: String,
    serial: Int,
): String = "$originalContentKey(splitModeInstance=$mode-$serial)"

// ---------------------------------------------------------------------------
// SplitModeReplacementInstance — migrated from NavDisplay.kt
// ---------------------------------------------------------------------------

@Composable
internal fun <T : Any> rememberSplitModeReplacementInstance(
    sourceBackStack: List<T>,
    effectiveBackStack: List<T>,
    isSplitModeEnabled: Boolean,
): SplitModeReplacementInstance<T>? {
    val tracker = remember { SplitModeReplacementInstanceTracker<T>() }
    return tracker.update(
        sourceBackStack = sourceBackStack,
        effectiveBackStack = effectiveBackStack,
        isSplitModeEnabled = isSplitModeEnabled,
    )
}

internal class SplitModeReplacementInstanceTracker<T : Any> {
    private var lastSourceBackStack: List<T> = emptyList()
    private var serial: Int = 0
    private var currentInstance: SplitModeReplacementInstance<T>? = null

    fun update(
        sourceBackStack: List<T>,
        effectiveBackStack: List<T>,
        isSplitModeEnabled: Boolean,
    ): SplitModeReplacementInstance<T>? {
        if (!isSplitModeEnabled || sourceBackStack.isEmpty() || effectiveBackStack.isEmpty()) {
            lastSourceBackStack = sourceBackStack.toList()
            currentInstance = null
            return null
        }

        val sourceSnapshot = sourceBackStack.toList()
        val effectiveSnapshot = effectiveBackStack.toList()
        if (sourceSnapshot != lastSourceBackStack) {
            val collapsedReplacement =
                sourceSnapshot.size > effectiveSnapshot.size &&
                    sourceSnapshot.last() == effectiveSnapshot.last()
            if (collapsedReplacement) {
                serial += 1
                currentInstance = SplitModeReplacementInstance(
                    key = effectiveSnapshot.last(),
                    serial = serial,
                )
            } else if (currentInstance?.key != effectiveSnapshot.lastOrNull()) {
                currentInstance = null
            }
            lastSourceBackStack = sourceSnapshot
        }

        return currentInstance?.takeIf { it.key == effectiveSnapshot.lastOrNull() }
    }
}

internal data class SplitModeReplacementInstance<T : Any>(
    val key: T,
    val serial: Int,
)

// ---------------------------------------------------------------------------
// SplitModeProtectedSaveableStateHolder
// ---------------------------------------------------------------------------

/**
 * A [SaveableStateHolder] wrapper that protects saveable state from being prematurely cleared
 * during split mode backStack normalization.
 *
 * When split mode normalizes (collapses) the backStack, entries that are temporarily removed from
 * [effectiveBackStack] but still present in the source backStack would normally have their
 * [rememberSaveable] state cleared by [SaveableStateHolderNavEntryDecorator.onPop]. This wrapper
 * intercepts [removeState] and skips the removal if the key is still protected (i.e. the
 * corresponding entry still exists in the source backStack).
 *
 * [isKeyProtected] is a mutable var so it can be updated on every recomposition to always reflect
 * the latest source backStack without recreating the holder (which would lose saved state).
 *
 * @param delegate the underlying [SaveableStateHolder] to delegate all operations to
 */
internal class SplitModeProtectedSaveableStateHolder(
    private val delegate: SaveableStateHolder,
) : SaveableStateHolder by delegate {

    /**
     * Returns true if the given contentKey should be protected from removal.
     * Updated on every recomposition by [SplitModeNavDisplayHookImpl].
     */
    var isKeyProtected: (contentKey: Any) -> Boolean = { false }

    override fun removeState(key: Any) {
        if (isKeyProtected(key)) {
            // The entry is still in the source backStack (just temporarily collapsed by normalize).
            // Skip removal to preserve rememberSaveable state for when the entry comes back.
            return
        }
        delegate.removeState(key)
    }
}
