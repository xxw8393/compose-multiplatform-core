/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

internal object StrategyRegistrationConfig {
    internal const val CONFIGURED_BACKEND_MODE: String = "fusion-renderer"
    internal const val DEFAULT_RENDER_BACKEND_ID: Int = 1
    internal val CONFIGURED_BACKEND_IDS: IntArray = intArrayOf(1)
    internal val CORE_SUPPORTED_BACKEND_IDS: IntArray = intArrayOf(1)

    private var initialized = false
    internal fun ensureInitialized() {
        if (initialized) return
        registerFusionRendererStrategies()
        initialized = true
    }
}
