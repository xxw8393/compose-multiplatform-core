/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.LocalNavEntryMaxLifecycleOverrides
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay

/**
 * Scene used for split mode.
 *
 * Shows the home entry on the left and the detail entry on the right. When no
 * detail entry exists, the right pane renders a placeholder.
 */
internal class TwoPaneScene<T : Any>(
    val homeEntry: NavEntry<T>,
    val detailEntry: NavEntry<T>?,
    private val currentEntry: NavEntry<T>,
    private val layoutMode: SplitModeLayoutMode,
    private val allEntries: List<NavEntry<T>>,
    private val config: SplitModeConfig,
    private val paneOptions: SplitPaneOptions,
    private val paneConfigurationKey: SplitModeWindowType,
    private val useStableSceneKey: Boolean,
    private val disableSceneTransitions: Boolean,
) : Scene<T> {
    /** True when left and right panes are both visible ([SplitModeLayoutMode.TwoPane]). */
    internal val showsTwoPanes: Boolean
        get() = layoutMode == SplitModeLayoutMode.TwoPane

    /**
     * Scene identity is based on the home key only so detail changes do not
     * recreate the whole scene and flash the home pane.
     *
     * Shopping mode anchors to the configured homePage name (or a constant)
     * so detail changes do not rebuild the scene. Page-pairs mode anchors to
     * [PAGE_PAIRS_SCENE_ANCHOR] so unmatched/matched transitions keep the same
     * scene and the previous pane arrangement is remembered.
     */
    override val key: Any =
        if (useStableSceneKey) {
            when {
                config.isShoppingMode -> {
                    val anchor = config.homePage?.let { normalizeSplitPageName(it) }
                        ?: SHOPPING_SCENE_ANCHOR
                    SplitModeSceneKey(
                        mode = SplitModeLayoutMode.TwoPane,
                        homeKey = anchor,
                        currentKey = anchor,
                        detailKey = null
                    )
                }
                config.effectivePagePairs.isNotEmpty() -> {
                    SplitModeSceneKey(
                        mode = SplitModeLayoutMode.TwoPane,
                        homeKey = PAGE_PAIRS_SCENE_ANCHOR,
                        currentKey = PAGE_PAIRS_SCENE_ANCHOR,
                        detailKey = null
                    )
                }
                else -> {
                    SplitModeSceneKey(
                        mode = SplitModeLayoutMode.TwoPane,
                        homeKey = homeEntry.contentKey,
                        currentKey = homeEntry.contentKey,
                        detailKey = null
                    )
                }
            }
        } else {
            SplitModeSceneKey(
                mode = layoutMode,
                homeKey = homeEntry.contentKey,
                currentKey = currentEntry.contentKey,
                detailKey = detailEntry?.contentKey
            )
        }

    /** Entries rendered by this scene. */
    override val entries: List<NavEntry<T>> =
        when (layoutMode) {
            SplitModeLayoutMode.TwoPane ->
                if (detailEntry != null) listOf(homeEntry, detailEntry) else listOf(homeEntry)
            SplitModeLayoutMode.DetailFullScreen ->
                if (homeEntry.contentKey == currentEntry.contentKey) {
                    listOf(currentEntry)
                } else {
                    listOf(homeEntry, currentEntry)
                }
            SplitModeLayoutMode.SinglePane -> listOf(currentEntry)
        }

    /** Entries that should become visible after a back action. */
    override val previousEntries: List<NavEntry<T>> =
        if (allEntries.size > 1) {
            allEntries.dropLast(1)
        } else {
            emptyList()
        }

    override val content: @Composable () -> Unit = {
        // Lifecycle clamping:
        // - DetailFullScreen with hidden home: home -> CREATED (existing behavior)
        // - Shopping TwoPane with both panes visible: home -> STARTED (visible but not RESUMED)
        // - Otherwise: no override (right pane stays RESUMED)
        val bothPanesVisible = layoutMode == SplitModeLayoutMode.TwoPane &&
            detailEntry != null &&
            homeEntry.contentKey != currentEntry.contentKey
        val lifecycleOverrides =
            when {
                layoutMode == SplitModeLayoutMode.DetailFullScreen &&
                    homeEntry.contentKey != currentEntry.contentKey ->
                    mapOf(homeEntry.contentKey to Lifecycle.State.CREATED)
                layoutMode == SplitModeLayoutMode.TwoPane &&
                    config.isShoppingMode && bothPanesVisible ->
                    mapOf(homeEntry.contentKey to Lifecycle.State.STARTED)
                else -> emptyMap()
            }
        CompositionLocalProvider(
            LocalIsInsideSplitMode provides true,
            LocalNavEntryMaxLifecycleOverrides provides lifecycleOverrides
        ) {
            provideForceSinglePane {
                NotifySplitModeActive()
                TwoPaneLayout(
                    homeEntry = homeEntry,
                    detailEntry = detailEntry,
                    currentEntry = currentEntry,
                    layoutMode = layoutMode,
                    placeholder = if (config.disablePlaceholder) ({}) else ({ DefaultPlaceholder() }),
                    paneOptions = paneOptions,
                    paneConfigurationKey = paneConfigurationKey,
                    config = config
                )
            }
        }
    }

    /** Scene-level transitions are disabled only when pane animation is handled inside [TwoPaneLayout]. */
    override val metadata: Map<String, Any> = buildMap {
        put(SplitPaneRootInsetsKey, true)
        put(SplitPaneVisibleKey, showsTwoPanes)
        if (disableSceneTransitions) {
            val noAnimationSpec: AnimatedContentTransitionScope<Scene<*>>.() -> ContentTransform = {
                ContentTransform(
                    targetContentEnter = EnterTransition.None,
                    initialContentExit = ExitTransition.None
                )
            }
            putAll(NavDisplay.transitionSpec(noAnimationSpec))
            putAll(NavDisplay.popTransitionSpec(noAnimationSpec))
            putAll(NavDisplay.predictivePopTransitionSpec { _ ->
                ContentTransform(
                    targetContentEnter = EnterTransition.None,
                    initialContentExit = ExitTransition.None
                )
            })
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false
        other as TwoPaneScene<*>

        return key == other.key &&
            layoutMode == other.layoutMode &&
            paneOptions == other.paneOptions &&
            paneConfigurationKey == other.paneConfigurationKey &&
            detailEntry?.contentKey == other.detailEntry?.contentKey &&
            currentEntry.contentKey == other.currentEntry.contentKey
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + layoutMode.hashCode()
        result = 31 * result + paneOptions.hashCode()
        result = 31 * result + paneConfigurationKey.hashCode()
        result = 31 * result + (detailEntry?.contentKey?.hashCode() ?: 0)
        result = 31 * result + currentEntry.contentKey.hashCode()
        return result
    }

    override fun toString(): String =
        "TwoPaneScene(mode=$layoutMode, home=${homeEntry.contentKey}, current=${currentEntry.contentKey}, detail=${detailEntry?.contentKey})"
}

/** Stable scene key anchored to the home pane only. */
internal data class SplitModeSceneKey(
    val mode: SplitModeLayoutMode,
    val homeKey: Any,
    val currentKey: Any,
    val detailKey: Any?,
)

internal enum class SplitModeLayoutMode {
    SinglePane,
    TwoPane,
    DetailFullScreen,
}

// Metadata survives scene decorators that delegate the wrapped scene's metadata.
private const val SplitPaneRootInsetsKey = "androidx.navigation3.splitmode.RootInsets"
private const val SplitPaneVisibleKey = "androidx.navigation3.splitmode.TwoPaneVisible"

internal val Scene<*>.usesSplitPaneRootInsets: Boolean
    get() = metadata[SplitPaneRootInsetsKey] == true

internal val Scene<*>.showsSplitPanes: Boolean
    get() = metadata[SplitPaneVisibleKey] == true
