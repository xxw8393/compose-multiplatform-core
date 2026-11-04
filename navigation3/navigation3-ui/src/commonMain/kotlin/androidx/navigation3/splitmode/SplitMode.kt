/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavKey

/**
 * Loads split mode config from the platform-specific source.
 * OHOS reads from cmp_assets/multi_device_config.json; other platforms return null.
 */
internal expect fun loadSplitModeConfigFromPlatform(): SplitModeConfig?

/**
 * Global runtime configuration holder for split mode.
 *
 * Notes:
 * - Split ratio can be configured independently for wide and square windows
 *   via wideSplit / squareSplit in the runtime config.
 * - The width threshold is fixed at 600dp.
 * - Split mode falls back to disabled when no config asset is available.
 * - The config is loaded once and then treated as stable for the lifetime of the process.
 */
public object SplitMode {
    private var isConfigInitialized: Boolean = false
    internal var loadedConfig: SplitModeConfig = SplitModeConfig.Disabled
        set(value) {
            field = value
            isConfigInitialized = true
        }

    internal fun ensureConfigLoaded(
        loader: () -> SplitModeConfig? = { loadSplitModeConfigFromPlatform() }
    ): SplitModeConfig {
        // First-frame null does not pin Disabled forever: subsequent compositions
        // retry the loader until the asset context is ready (design 4.1.2.1).
        if (!isConfigInitialized) {
            val loaded = loader()
            if (loaded != null) {
                loadedConfig = loaded
            }
        }
        return if (isConfigInitialized) loadedConfig else SplitModeConfig.Disabled
    }

    internal fun resetLoadedConfigForTests() {
        loadedConfig = SplitModeConfig.Disabled
        isConfigInitialized = false
    }

    /** Current split mode config. */
    public val config: SplitModeConfig
        get() = ensureConfigLoaded()

    /** Whether split mode is enabled for any supported window type. */
    public val isEnabled: Boolean
        get() = config.enableWideWindowSplit || config.enableSquareWindowSplit
}

/**
 * Resolver for creating [NavKey] instances from related page name strings.
 *
 * When the backStack uses NavKey-based keys (not String), the framework cannot
 * cast the `relatedPage` config string to a NavKey. The app provides this resolver
 * so the framework can inject the related page without manual backStack changes.
 *
 * Usage:
 * ```
 * CompositionLocalProvider(LocalRelatedPageKeyResolver provides { pageName ->
 *     when (pageName) {
 *         "CategoryPage" -> CategoryPage()
 *         "EditProfilePage" -> EditProfilePage()
 *         else -> null
 *     }
 * }) { NavDisplay(...) }
 * ```
 */
public val LocalRelatedPageKeyResolver: ProvidableCompositionLocal<((String) -> NavKey?)?> =
    staticCompositionLocalOf { null }
