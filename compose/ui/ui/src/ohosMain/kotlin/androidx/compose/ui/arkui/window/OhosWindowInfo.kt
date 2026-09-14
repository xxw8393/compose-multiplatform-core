/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui.window

import androidx.annotation.RestrictTo

/**
 * Window info bridge for other Core modules on HarmonyOS.
 *
 * Page-level DPI (navigation3-ui / navigation-compose ohosArm64Main) needs the main window id
 * as a parameter of `OH_AbilityRuntime_ApplicationContextNotifyPageChanged`. The messenger that
 * can query ArkTS for the id is internal to this module, so this restricted object exposes it.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
object OhosWindowInfo {

    /**
     * Returns the main window id of the most recently active Compose container,
     * or null when no container is active or the window is not ready yet.
     */
    fun currentWindowId(): Int? {
        WindowStageManager.activeManagerOrNull()?.getWindowId()?.let { return it }
        return WindowStageManager.lastKnownWindowIdOrNull()
    }
}
