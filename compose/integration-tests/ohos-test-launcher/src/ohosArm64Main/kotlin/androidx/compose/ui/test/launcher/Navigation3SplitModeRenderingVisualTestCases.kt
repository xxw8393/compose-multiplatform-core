/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.test.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.adaptive.navigation.NavigationSplitContainer
import androidx.compose.ui.adaptive.navigation.NavigationSplitMode
import androidx.compose.ui.test.ohosRenderingVisualContentComposed
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay

private const val HOME_NAVIGATION_ID = "nav_home"

@Composable
internal fun Navigation3ParentContainerForceSinglePane(casePrefix: String) {
    SideEffect { ohosRenderingVisualContentComposed(casePrefix) }
    NavigationSplitContainer(
        modifier = Modifier.fillMaxSize().background(Color.White),
        mode = NavigationSplitMode.Split,
        navigationPane = { BasicText("navigation_pane") },
        content = {
            val backStack = remember { mutableStateListOf("home", "detail") }
            NavDisplay(
                backStack = backStack,
                navDisplayId = HOME_NAVIGATION_ID,
                modifier = Modifier.fillMaxSize(),
                onBack = {},
            ) { key ->
                NavEntry(key) { BasicText(key) }
            }
        },
    )
}

@Composable
internal fun Navigation3NavDisplaySplits(casePrefix: String) {
    SideEffect { ohosRenderingVisualContentComposed(casePrefix) }
    Box(Modifier.fillMaxSize().background(Color.White)) {
        val backStack = remember { mutableStateListOf("home", "detail") }
        NavDisplay(
            backStack = backStack,
            navDisplayId = HOME_NAVIGATION_ID,
            modifier = Modifier.fillMaxSize(),
            onBack = {},
        ) { key ->
            NavEntry(key) { BasicText(key) }
        }
    }
}