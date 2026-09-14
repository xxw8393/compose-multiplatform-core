/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

// Shared OHOS code reads the configuration selected for each native leaf.
// Renderer implementations stay in leaf compilations because Skiko exposes
// the Fusion overlay only through architecture-specific artifacts.
internal expect val CONFIGURED_BACKEND_MODE: String
internal expect val CONFIGURED_BACKEND_IDS: List<Int>
internal expect fun registerConfiguredRendererStrategies()
