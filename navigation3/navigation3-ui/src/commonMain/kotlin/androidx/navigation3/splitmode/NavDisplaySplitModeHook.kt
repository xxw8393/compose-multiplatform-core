/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.scene.SceneStrategy

/**
 * Decoupling interface between NavDisplay and split mode logic.
 *
 * NavDisplay.kt is a JB upstream file. To keep the conflict surface minimal during future
 * upstream rebases, all split mode logic is injected through this interface. NavDisplay only
 * retains three fixed call sites:
 *   1. [rememberBackStackHookResult] — called at the entry of the backStack-based NavDisplay
 *   2. [ObserveCurrentEntry] — called inside NavDisplayContent
 *   3. [ProvideNavigationEventDispatcherOwnerIfNeeded] — wraps the entries-based NavDisplay body
 *
 * Non-split-mode platforms (Android / iOS) use [NoOpNavDisplaySplitModeHook], which is a
 * zero-overhead pass-through. The HarmonyOS platform injects its hook
 * via [LocalNavDisplaySplitModeHook].
 */
internal interface NavDisplaySplitModeHook {

    /**
     * Called at the entry of the backStack-based NavDisplay overload.
     *
     * Responsibilities:
     * - Load split mode config
     * - Replace single-pane fallbacks with TwoPaneSceneStrategy when applicable
     * - Normalize the backStack for split mode
     * - Inject the complexity NavEntryDecorator
     * - Sync the normalized backStack back to the caller
     * - Wrap onBack with split mode pop semantics
     * - Handle replacement instances (replace/stack mode switching)
     *
     * @return [BackStackHookResult] containing all hook-replaced effective parameters
     */
    @Composable
    fun <T : Any> rememberBackStackHookResult(
        backStack: List<T>,
        sceneStrategies: List<SceneStrategy<T>>,
        entryDecorators: List<NavEntryDecorator<T>>,
        entryProvider: (key: T) -> NavEntry<T>,
        onBack: () -> Unit,
    ): BackStackHookResult<T>

    /**
     * Called inside NavDisplayContent after sceneState is established.
     *
     * Replaces the original `println("NavDisplay: currentPageName=...")` block.
     * Logs via kLog.d only when split mode is enabled, helping developers configure
     * the homePage / fullScreenPages fields without polluting production logs.
     */
    @Composable
    fun <T : Any> ObserveCurrentEntry(entries: List<NavEntry<T>>)

    /**
     * Wraps the body of the entries-based NavDisplay overload, before any
     * [androidx.navigationevent.compose.NavigationEventHandler] is composed.
     *
     * Platforms whose host does not provide a root NavigationEventDispatcherOwner
     * (HarmonyOS) override this to inject one when absent, so that
     * NavigationEventHandler's checkNotNull does not crash. Other platforms use the
     * default pass-through, matching upstream behavior.
     */
    @Composable
    fun ProvideNavigationEventDispatcherOwnerIfNeeded(content: @Composable () -> Unit) {
        content()
    }
}

/**
 * Return value of [NavDisplaySplitModeHook.rememberBackStackHookResult].
 *
 * Contains all hook-processed parameters that NavDisplay uses directly for rendering.
 */
internal data class BackStackHookResult<T : Any>(
    /** The ordered scene strategies after split mode substitution. */
    val effectiveSceneStrategies: List<SceneStrategy<T>>,
    /** The backStack after split mode normalization. */
    val effectiveBackStack: List<T>,
    /** The entryDecorators after injecting the complexity decorator. */
    val effectiveEntryDecorators: List<NavEntryDecorator<T>>,
    /** The onBack callback wrapped with split mode pop semantics. */
    val effectiveOnBack: () -> Unit,
    /** The entryProvider after handling replacement instances. */
    val effectiveEntryProvider: (key: T) -> NavEntry<T>,
)

/**
 * No-op implementation used when split mode is not active (Android / iOS).
 * All parameters are passed through unchanged with zero overhead.
 */
internal object NoOpNavDisplaySplitModeHook : NavDisplaySplitModeHook {

    @Composable
    override fun <T : Any> rememberBackStackHookResult(
        backStack: List<T>,
        sceneStrategies: List<SceneStrategy<T>>,
        entryDecorators: List<NavEntryDecorator<T>>,
        entryProvider: (key: T) -> NavEntry<T>,
        onBack: () -> Unit,
    ): BackStackHookResult<T> = BackStackHookResult(
        effectiveSceneStrategies = sceneStrategies,
        effectiveBackStack = backStack,
        effectiveEntryDecorators = entryDecorators,
        effectiveOnBack = onBack,
        effectiveEntryProvider = entryProvider,
    )

    @Composable
    override fun <T : Any> ObserveCurrentEntry(entries: List<NavEntry<T>>) = Unit
}

/**
 * Returns the platform-specific default [NavDisplaySplitModeHook].
 *
 * - HarmonyOS: returns [SplitModeNavDisplayHookImpl] (full split mode support)
 * - Android / iOS / other: returns [NoOpNavDisplaySplitModeHook] (pass-through, zero overhead)
 */
internal expect fun defaultNavDisplaySplitModeHook(): NavDisplaySplitModeHook

/**
 * CompositionLocal that provides the active [NavDisplaySplitModeHook].
 *
 * The default value is platform-specific via [defaultNavDisplaySplitModeHook]:
 * - HarmonyOS injects [SplitModeNavDisplayHookImpl] automatically.
 * - Android / iOS use [NoOpNavDisplaySplitModeHook] (no-op pass-through).
 *
 * No external injection via ComposeArkUIViewContainer is needed.
 */
internal val LocalNavDisplaySplitModeHook =
    staticCompositionLocalOf<NavDisplaySplitModeHook> { defaultNavDisplaySplitModeHook() }
