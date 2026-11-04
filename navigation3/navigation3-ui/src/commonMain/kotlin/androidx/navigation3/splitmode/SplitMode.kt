/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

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
        if (!isConfigInitialized) {
            loadedConfig = loader() ?: SplitModeConfig.Disabled
        }
        return loadedConfig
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
