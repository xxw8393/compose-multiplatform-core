/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.scene.SinglePaneSceneStrategy

/**
 * Two-pane scene strategy for split mode.
 *
 * Returns [TwoPaneScene] when split mode is enabled, the window is wide enough,
 * the current form factor allows split rendering, and the navigation stack is
 * not empty. Otherwise returns null and lets the next strategy handle the scene.
 *
 * Home pages are resolved from [NavEntry.pageName], optional explicit config,
 * built-in whitelist/blacklist rules, and semantics complexity heuristics.
 * If multiple entries match, the first recognized home entry in stack order wins.
 *
 * @param T navigation key type
 * @param config split mode config
 * @param screenWidth current window width
 * @param screenHeight current window height
 */
@Immutable
public class TwoPaneSceneStrategy<T : Any> internal constructor(
    private val config: SplitModeConfig,
    private val screenWidth: Dp,
    private val screenHeight: Dp,
    private val treatAsSquareDevice: Boolean = false,
    private val forceSinglePane: Boolean = false,
    private val singlePaneBridgeState: SplitModeSinglePaneBridgeState? = null,
) : SceneStrategy<T> {
    public constructor(
        config: SplitModeConfig,
        screenWidth: Dp,
        screenHeight: Dp,
        treatAsSquareDevice: Boolean = false,
        forceSinglePane: Boolean = false,
    ) : this(
        config = config,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        treatAsSquareDevice = treatAsSquareDevice,
        forceSinglePane = forceSinglePane,
        singlePaneBridgeState = null,
    )

    // Created once per TwoPaneSceneStrategy instance so the lazy-computed fullScreenPageSet
    // is not discarded on every calculateScene call.
    private val fullScreenResolver = FullScreenPageResolver(config)

    override fun SceneStrategyScope<T>.calculateScene(
        entries: List<NavEntry<T>>
    ): Scene<T>? {
        if (entries.isEmpty()) {
            return null
        }

        val currentEntry = entries.last()
        val paneState = resolveTwoPaneState(entries, config)
        val homeEntry = paneState.leftEntry
        val isCurrentFullScreen = fullScreenResolver.isFullScreenEntry(currentEntry)
        // Shopping mode stays in TwoPane even when the right pane is null (placeholder),
        // to avoid SinglePane <-> TwoPane toggling causing nested AnimatedContent white screens.
        val canUseTwoPane = canNormalizeBackStack
        // Page-pairs mode keeps the TwoPaneScene even when unmatched (single-pane) so the
        // previous pane arrangement is remembered for the next matched transition.
        val keepSplitSceneForPagePairs =
            canNormalizeBackStack && config.effectivePagePairs.isNotEmpty()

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
                singlePaneBridgeState?.shouldRenderBridge(entries) == true

        if (layoutMode == SplitModeLayoutMode.SinglePane &&
            !useSplitSceneForSinglePane &&
            !keepSplitSceneForPagePairs
        ) {
            return null
        }

        val paneConfigurationKey =
            if (treatAsSquareDevice || evaluateSplitModeDecision(
                    config = config,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    treatAsSquareDevice = treatAsSquareDevice,
                    forceSinglePane = forceSinglePane,
                ).windowType == SplitModeWindowType.Square
            ) {
                SplitModeWindowType.Square
            } else {
                SplitModeWindowType.Wide
            }
        val paneOptions =
            if (paneConfigurationKey == SplitModeWindowType.Square) config.squareSplit else config.wideSplit

        return TwoPaneScene(
            homeEntry = homeEntry,
            detailEntry = paneState.rightEntry,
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

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as TwoPaneSceneStrategy<*>

        return config == other.config &&
            screenWidth == other.screenWidth &&
            screenHeight == other.screenHeight &&
            treatAsSquareDevice == other.treatAsSquareDevice &&
            forceSinglePane == other.forceSinglePane &&
            singlePaneBridgeState === other.singlePaneBridgeState
    }

    override fun hashCode(): Int {
        var result = config.hashCode()
        result = 31 * result + screenWidth.hashCode()
        result = 31 * result + screenHeight.hashCode()
        result = 31 * result + treatAsSquareDevice.hashCode()
        result = 31 * result + forceSinglePane.hashCode()
        result = 31 * result + (singlePaneBridgeState?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String {
        return buildString {
            append("TwoPaneSceneStrategy(")
            append("config=").append(config)
            append(", screenWidth=").append(screenWidth)
            append(", screenHeight=").append(screenHeight)
            append(", treatAsSquareDevice=").append(treatAsSquareDevice)
            append(", forceSinglePane=").append(forceSinglePane)
            append(", hasBridge=").append(singlePaneBridgeState != null)
            append(')')
        }
    }

    internal val canNormalizeBackStack: Boolean
        get() = canUseSplitModeTwoPane(
            config = config,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            treatAsSquareDevice = treatAsSquareDevice,
            forceSinglePane = forceSinglePane
        )
}

/**
 * Remembers a split mode scene strategy for the current window size.
 *
 * Combines [TwoPaneSceneStrategy] with [SinglePaneSceneStrategy] so that split
 * mode automatically falls back to single-pane rendering when conditions are not met.
 */
@Composable
public fun <T : Any> rememberSplitModeSceneStrategy(
    config: SplitModeConfig = SplitMode.config,
    screenWidth: Dp,
    screenHeight: Dp,
    treatAsSquareDevice: Boolean = false,
    forceSinglePane: Boolean = false,
): SceneStrategy<T> {
    val bridgeState = remember { SplitModeSinglePaneBridgeState() }
    val decision = evaluateSplitModeDecision(
        config = config,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        treatAsSquareDevice = treatAsSquareDevice,
        forceSinglePane = forceSinglePane
    )
    val canUseTwoPane = decision.canUseTwoPane
    val shouldBridgeToSinglePane = !canUseTwoPane && bridgeState.wasTwoPaneAvailable
    val hasActiveBridge = bridgeState.hasActiveBridge

    SideEffect {
        if (canUseTwoPane) {
            bridgeState.onTwoPaneAvailable()
        } else if (!hasActiveBridge) {
            bridgeState.onSinglePaneSettled()
        }
    }

    return remember(
        config,
        screenWidth,
        screenHeight,
        treatAsSquareDevice,
        forceSinglePane,
        shouldBridgeToSinglePane,
        hasActiveBridge,
        bridgeState
    ) {
        if (
            (config.enableWideWindowSplit || config.enableSquareWindowSplit) &&
                (canUseTwoPane || shouldBridgeToSinglePane || hasActiveBridge)
        ) {
            TwoPaneSceneStrategy<T>(
                config = config,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                treatAsSquareDevice = treatAsSquareDevice,
                forceSinglePane = forceSinglePane,
                singlePaneBridgeState = if (canUseTwoPane) null else bridgeState,
            )
        } else {
            SinglePaneSceneStrategy()
        }
    }
}

internal class SplitModeSinglePaneBridgeState {
    var wasTwoPaneAvailable: Boolean = false
        private set

    private var bridgeStackSignature: List<Any>? = null
    private var bridgeConsumed: Boolean = false

    val hasActiveBridge: Boolean
        get() = bridgeStackSignature != null

    fun onTwoPaneAvailable() {
        wasTwoPaneAvailable = true
        bridgeStackSignature = null
        bridgeConsumed = false
    }

    fun onSinglePaneSettled() {
        wasTwoPaneAvailable = false
    }

    fun <T : Any> shouldRenderBridge(entries: List<NavEntry<T>>): Boolean {
        val signature = entries.map { it.contentKey }
        val activeSignature = bridgeStackSignature
        if (activeSignature == null) {
            if (!wasTwoPaneAvailable) {
                return false
            }
            bridgeStackSignature = signature
            bridgeConsumed = true
            wasTwoPaneAvailable = false
            return true
        }

        if (activeSignature == signature) {
            if (!bridgeConsumed) {
                bridgeConsumed = true
                return true
            }
            bridgeStackSignature = null
            bridgeConsumed = false
            return false
        }

        if (signature.size < activeSignature.size &&
            activeSignature.take(signature.size) == signature
        ) {
            return false
        }

        bridgeStackSignature = null
        bridgeConsumed = false
        return false
    }
}

/** Remembers a split mode scene strategy using platform-specific window metrics. */
@Composable
public expect fun <T : Any> rememberSplitModeSceneStrategy(
    config: SplitModeConfig = SplitMode.config
): SceneStrategy<T>

internal enum class DetailNavigationMode {
    Replace,
    Stack,
}

@Immutable
internal data class SplitModeDecision(
    val canUseTwoPane: Boolean,
    val windowType: SplitModeWindowType,
    val isSplitEnabledByConfig: Boolean,
    val isWidthEligible: Boolean,
    val shouldEnableForWindowType: Boolean,
    val forceSinglePane: Boolean,
)

internal enum class SplitModeWindowType {
    Portrait,
    Square,
    Wide,
    Unknown,
}

internal fun evaluateSplitModeDecision(
    config: SplitModeConfig,
    screenWidth: Dp,
    screenHeight: Dp,
    treatAsSquareDevice: Boolean = false,
    forceSinglePane: Boolean = false,
): SplitModeDecision {
    val isSplitEnabledByConfig = config.enableWideWindowSplit || config.enableSquareWindowSplit
    val heightOverWidth = if (screenWidth.value > 0 && screenHeight.value > 0) {
        screenHeight.value / screenWidth.value
    } else {
        0f
    }
    val widthOverHeight = if (screenWidth.value > 0 && screenHeight.value > 0) {
        screenWidth.value / screenHeight.value
    } else {
        0f
    }

    val isPortrait = heightOverWidth > SplitModeConfig.ASPECT_RATIO_THRESHOLD
    val isSquareWindow = !isPortrait &&
        widthOverHeight <= SplitModeConfig.ASPECT_RATIO_THRESHOLD
    val isWideWindow = widthOverHeight > SplitModeConfig.ASPECT_RATIO_THRESHOLD
    val windowType = when {
        isPortrait -> SplitModeWindowType.Portrait
        isSquareWindow -> SplitModeWindowType.Square
        isWideWindow -> SplitModeWindowType.Wide
        else -> SplitModeWindowType.Unknown
    }

    val shouldEnableForWindowType = if (treatAsSquareDevice) {
        if (isPortrait) {
            false
        } else {
            config.enableSquareWindowSplit
        }
    } else {
        when {
            isPortrait -> false
            isSquareWindow -> config.enableSquareWindowSplit
            isWideWindow -> config.enableWideWindowSplit
            else -> false
        }
    }

    val isWidthEligible = screenWidth >= SplitModeConfig.WIDTH_THRESHOLD
    // Require minimum height to exclude folded-state landscape devices (typically < 400dp)
    // while allowing unfolded foldables and tablets (typically >= 600dp).
    val isHeightEligible = screenHeight >= SplitModeConfig.HEIGHT_THRESHOLD
    val canUseTwoPane = isSplitEnabledByConfig &&
        !forceSinglePane &&
        isWidthEligible &&
        isHeightEligible &&
        shouldEnableForWindowType

    return SplitModeDecision(
        canUseTwoPane = canUseTwoPane,
        windowType = windowType,
        isSplitEnabledByConfig = isSplitEnabledByConfig,
        isWidthEligible = isWidthEligible,
        shouldEnableForWindowType = shouldEnableForWindowType,
        forceSinglePane = forceSinglePane,
    )
}

internal fun canUseSplitModeTwoPane(
    config: SplitModeConfig,
    screenWidth: Dp,
    screenHeight: Dp,
    treatAsSquareDevice: Boolean = false,
    forceSinglePane: Boolean = false,
): Boolean {
    return evaluateSplitModeDecision(
        config = config,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        treatAsSquareDevice = treatAsSquareDevice,
        forceSinglePane = forceSinglePane
    ).canUseTwoPane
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
