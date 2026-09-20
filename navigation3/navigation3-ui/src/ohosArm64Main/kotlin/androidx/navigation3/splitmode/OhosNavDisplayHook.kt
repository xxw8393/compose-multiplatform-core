/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.kLog
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner

/**
 * HarmonyOS hook: delegates split mode handling to [SplitModeNavDisplayHookImpl] and additionally
 * injects a root NavigationEventDispatcherOwner when the composition tree has none.
 *
 * The HarmonyOS host has no Activity layer to provide the owner, so without this injection
 * NavigationEventHandler inside NavDisplay crashes on its checkNotNull.
 */
internal object OhosNavDisplayHook : NavDisplaySplitModeHook by SplitModeNavDisplayHookImpl {

    @Composable
    override fun ProvideNavigationEventDispatcherOwnerIfNeeded(content: @Composable () -> Unit) {
        val existingOwner = LocalNavigationEventDispatcherOwner.current
        if (existingOwner == null) {
            remember {
                kLog.d("NavDisplay: no NavigationEventDispatcherOwner in tree, injecting root dispatcher")
                true
            }
            val rootOwner = rememberNavigationEventDispatcherOwner(parent = null)
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides rootOwner) {
                content()
            }
        } else {
            content()
        }
    }
}
