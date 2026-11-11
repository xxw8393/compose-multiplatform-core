/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SinglePaneScene

/**
 * android: split mode does not take effect on this platform (product scope: HarmonyOS only).
 * Explicitly passing [TwoPaneSceneStrategy] degrades to single-pane rendering.
 */
internal actual fun <T : Any> splitModeSceneBackend(): SplitModeSceneBackend<T> {
    @Suppress("UNCHECKED_CAST")
    return DegradedSplitModeSceneBackend as SplitModeSceneBackend<T>
}

private object DegradedSplitModeSceneBackend : SplitModeSceneBackend<Any> {
    override fun calculateScene(
        strategy: TwoPaneSceneStrategy<Any>,
        entries: List<NavEntry<Any>>,
    ): Scene<Any> = SinglePaneScene(
        key = entries.last().contentKey,
        entry = entries.last(),
        previousEntries = entries.dropLast(1),
    )
}
