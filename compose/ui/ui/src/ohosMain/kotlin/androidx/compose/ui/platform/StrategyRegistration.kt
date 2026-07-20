/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

private object StrategyRegistrationBootstrap {
    init {
        StrategyRegistrationConfig.ensureInitialized()
    }
}

internal fun bootstrapStrategyRegistration() {
    StrategyRegistrationBootstrap
}

internal fun ensureStrategiesInitialized() {
    bootstrapStrategyRegistration()
}

internal fun configuredBackendIds(): List<Int> = StrategyRegistrationConfig.CONFIGURED_BACKEND_IDS.toList()

internal fun coreSupportedBackendIds(): List<Int> = StrategyRegistrationConfig.CORE_SUPPORTED_BACKEND_IDS.toList()

internal fun configuredBackendMode(): String = StrategyRegistrationConfig.CONFIGURED_BACKEND_MODE

internal fun defaultConfiguredBackendId(): Int = StrategyRegistrationConfig.DEFAULT_RENDER_BACKEND_ID