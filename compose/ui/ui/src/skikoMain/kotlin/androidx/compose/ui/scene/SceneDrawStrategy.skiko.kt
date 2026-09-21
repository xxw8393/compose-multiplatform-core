/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.scene

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.node.RootNodeOwner

/**
 * Seam for customizing how a scene draws its owners. The cross-platform scene only knows this
 * interface; OHOS registers an impl (two-step parallel recording) via [SceneDrawStrategyRegistry],
 * other platforms stay single-pass = upstream.
 *
 * NOTE: this isolates only the *scene* layer. The OHOS feature still relies on hooks that remain in
 * shared code and are not removable here (pragmatic 90%, avoids expect/actual on every target):
 * `RootNodeOwner.drawRecording/drawPicture/isTopLayerInvalid` (skikoMain) and `Owner.drawPhase` +
 * `NodeCoordinator.draw` delegation (commonMain). "Scene at baseline" ≠ "whole stack isolated".
 */
internal interface SceneDrawStrategy {
    /** Draws [owners] onto [canvas]; calls [drawSinglePass] (draw each owner once) when its fast path doesn't apply. */
    fun draw(owners: List<RootNodeOwner>, canvas: Canvas, drawSinglePass: () -> Unit)

    /** Releases per-scene resources (e.g. a recording sub-thread). Called on scene close. */
    fun dispose()
}

/**
 * Scene-scoped factory registry (scene-level counterpart to the per-container renderer
 * StrategyFactories). Platform calls [register] once at init; [create] returns a fresh per-scene
 * instance, or null (→ single-pass) when unregistered.
 */
internal object SceneDrawStrategyRegistry {
    private var factory: (() -> SceneDrawStrategy?)? = null

    fun register(factory: () -> SceneDrawStrategy?) {
        this.factory = factory
    }

    val isRegistered: Boolean get() = factory != null

    /** A fresh strategy for one scene, or null when the platform/backend opts out. */
    fun create(): SceneDrawStrategy? = factory?.invoke()
}
