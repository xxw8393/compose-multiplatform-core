/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

//region ohos
internal actual const val CONFIGURED_BACKEND_MODE: String = "both"
internal actual val CONFIGURED_BACKEND_IDS: List<Int> =
    listOf(FUSION_RENDERER_BACKEND_ID, SKIA_BACKEND_ID)

internal actual fun registerConfiguredRendererStrategies() {
    registerFusionRendererStrategies()
    registerSkiaStrategies()
}
//endregion
