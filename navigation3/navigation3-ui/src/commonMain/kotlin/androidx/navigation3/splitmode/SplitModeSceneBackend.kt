/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene

/**
 * Platform seam for [TwoPaneSceneStrategy]'s scene calculation.
 *
 * The public strategy class stays in commonMain as a thin shell (signature, constructor,
 * equals / hashCode semantics unchanged) and delegates the actual scene calculation here.
 * The real implementation — which references the two-pane scene, page-flow routing and
 * full-screen resolution living in the HarmonyOS source set — is only provided by the
 * HarmonyOS actual. Other platforms return a single-pane scene, matching the product scope
 * that split mode only takes effect on HarmonyOS.
 */
internal interface SplitModeSceneBackend<T : Any> {

    /**
     * Calculates the scene for [strategy] with [entries].
     *
     * Mirrors [androidx.navigation3.scene.SceneStrategy.calculateScene] semantics: may
     * return null to let the next strategy in the chain handle the scene, or a concrete
     * [Scene].
     */
    fun calculateScene(
        strategy: TwoPaneSceneStrategy<T>,
        entries: List<NavEntry<T>>,
    ): Scene<T>?
}

/** Returns the platform-specific [SplitModeSceneBackend]. */
internal expect fun <T : Any> splitModeSceneBackend(): SplitModeSceneBackend<T>
