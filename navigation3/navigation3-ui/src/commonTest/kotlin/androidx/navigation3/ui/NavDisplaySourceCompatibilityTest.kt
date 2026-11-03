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

package androidx.navigation3.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SinglePaneSceneStrategy
import kotlin.test.Test

/**
 * Compile-time source compatibility checks for [NavDisplay] overload resolution.
 *
 * The composables in this class are never executed. Compiling them is the assertion: if a
 * signature change breaks a legacy call site, or makes an id-bearing call ambiguous, this test
 * source set stops compiling.
 */
class NavDisplaySourceCompatibilityTest {

    private val backStack = listOf(1)

    private fun entryProvider(key: Int): NavEntry<Int> = NavEntry(key) {}

    @Test
    fun legacyCallSitesCompile() {
        // Intentionally empty: compilation of the composables below is the assertion.
    }

    @Composable
    private fun legacyPositionalModifier() {
        NavDisplay(
            backStack,
            Modifier,
            sceneStrategies = listOf(SinglePaneSceneStrategy()),
            entryProvider = ::entryProvider,
        )
    }

    @Composable
    private fun legacyFullyPositionalArguments() {
        NavDisplay(
            backStack,
            Modifier,
            Alignment.TopStart,
            {},
            listOf(rememberSaveableStateHolderNavEntryDecorator()),
            listOf(SinglePaneSceneStrategy()),
            emptyList(),
            null,
            null,
            defaultTransitionSpec<Int>(),
            defaultPopTransitionSpec<Int>(),
            defaultPredictivePopTransitionSpec<Int>(),
            ::entryProvider,
        )
    }

    @Composable
    private fun legacyTrailingLambda() {
        NavDisplay(backStack) { key -> NavEntry(key) {} }
    }

    @Composable
    private fun legacyPositionalModifierWithTrailingLambda() {
        NavDisplay(backStack, Modifier) { key -> NavEntry(key) {} }
    }

    @Composable
    private fun legacyAllNamedArguments() {
        NavDisplay(backStack = backStack, modifier = Modifier, entryProvider = ::entryProvider)
    }

    @Composable
    private fun navDisplayIdNamed() {
        NavDisplay(backStack, navDisplayId = "inner_nav") { key -> NavEntry(key) {} }
    }

    @Composable
    private fun navDisplayIdNamedNull() {
        NavDisplay(backStack, navDisplayId = null, entryProvider = ::entryProvider)
    }

    @Composable
    private fun navDisplayIdPositional() {
        NavDisplay(backStack, "inner_nav", Modifier) { key -> NavEntry(key) {} }
    }
}