/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.res.installOhosImageBitmapComposeBridge
import androidx.compose.ui.res.installOhosSessionBoundImageBitmapDrawResolver
import androidx.compose.ui.scene.SceneDrawStrategyRegistry

internal const val SKIA_BACKEND_ID: Int = 0
internal const val FUSION_RENDERER_BACKEND_ID: Int = 1

private object StrategyRegistrationBootstrap {
    init {
        installOhosImageBitmapComposeBridge()
        installOhosSessionBoundImageBitmapDrawResolver()
        registerConfiguredRendererStrategies()
        registerSceneDrawStrategyFactory()
    }
}

internal fun registerSceneDrawStrategyFactory() {
    SceneDrawStrategyRegistry.register { createSceneDrawStrategy() }
}

internal fun bootstrapStrategyRegistration() {
    StrategyRegistrationBootstrap
}

internal fun ensureStrategiesInitialized() = bootstrapStrategyRegistration()
