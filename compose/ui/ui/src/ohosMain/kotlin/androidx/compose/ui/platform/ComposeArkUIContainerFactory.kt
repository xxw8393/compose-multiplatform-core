/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.window.ComposeArkUIViewContainer

/**
 * Factory registration point for FusionRendererBackend.
 *
 * The fusion renderer strategy source set registers its factory here during self-registration.
 * When the fusion renderer module is excluded at build time, [createFusionRendererBackend] stays null,
 * and the Container skips fusion renderer initialization.
 *
 * This is a singleton registration point — only one factory can be registered.
 */
internal object ComposeArkUIContainerFactory {
    /**
     * Factory function to create a [FusionRendererBackend] instance.
     * Registered by the fusion renderer strategy source set. Null when fusion renderer is excluded.
     */
    var createFusionRendererBackend: ((container: ComposeArkUIViewContainer) -> FusionRendererBackend)? = null
}