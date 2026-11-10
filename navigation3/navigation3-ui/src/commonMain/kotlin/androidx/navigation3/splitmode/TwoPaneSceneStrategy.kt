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
 * Returns the split-mode scene when split mode is enabled, the window is wide enough,
 * the current form factor allows split rendering, and the navigation stack is
 * not empty. Otherwise returns null and lets the next strategy handle the scene.
 *
 * Home pages are resolved from NavEntry page names, optional explicit config,
 * built-in whitelist/blacklist rules, and semantics complexity heuristics.
 * If multiple entries match, the first recognized home entry in stack order wins.
 *
 * The scene calculation itself is delegated to the platform backend
 * ([SplitModeSceneBackend]): the full two-pane implementation is provided by the
 * HarmonyOS source set; other platforms fall back to single-pane rendering, matching
 * the product scope that split mode only takes effect on HarmonyOS.
 *
 * @param T navigation key type
 * @param config split mode config
 * @param screenWidth current window width
 * @param screenHeight current window height
 */
@Immutable
public class TwoPaneSceneStrategy<T : Any> internal constructor(
    internal val config: SplitModeConfig,
    internal val screenWidth: Dp,
    internal val screenHeight: Dp,
    internal val treatAsSquareDevice: Boolean = false,
    internal val forceSinglePane: Boolean = false,
    internal val singlePaneBridgeState: SplitModeSinglePaneBridgeState? = null,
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

    override fun SceneStrategyScope<T>.calculateScene(
        entries: List<NavEntry<T>>
    ): Scene<T>? =
        splitModeSceneBackend<T>().calculateScene(
            strategy = this@TwoPaneSceneStrategy,
            entries = entries,
        )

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
