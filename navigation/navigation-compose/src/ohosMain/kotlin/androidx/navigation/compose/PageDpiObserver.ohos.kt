/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.arkui.window.PageDpiNotifier
import androidx.navigation.NavHostController

/**
 * Page-level DPI notification for legacy Navigation on HarmonyOS.
 *
 * Always notifies on route change (no multi-pane). Null route is skipped.
 */
@Composable
internal fun ObserveCurrentRouteForPageDpi(navController: NavHostController) {
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    LaunchedEffect(route) {
        if (route == null) {
            PageDpiNotifier.recordSkip("destination route is null")
        } else {
            PageDpiNotifier.notifyPageChangedWhenWindowReady(basePageName(route))
        }
    }
}

/**
 * Strips argument placeholders from a route so the reported name matches the base route the
 * system policy is configured against, e.g. `com.example.DetailRoute/{id}` -> DetailRoute base,
 * `detail?arg={arg}` -> `detail`.
 */
internal fun basePageName(route: String): String =
    route.substringBefore("/{").substringBefore("?")
