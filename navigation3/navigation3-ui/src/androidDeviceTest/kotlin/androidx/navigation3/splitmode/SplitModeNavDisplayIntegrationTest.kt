/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.kruth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class SplitModeNavDisplayIntegrationTest {
    @get:Rule val composeTestRule = createComposeRule(StandardTestDispatcher())

    @After
    fun tearDown() {
        SplitMode.resetLoadedConfigForTests()
        SplitModePaneNavigationTracker.resetForTests()
    }

    @Test
    fun syncNormalizedBackStackDoesNotExposeTransientEmptyState() {
        lateinit var backStack: MutableList<String>
        SplitMode.loadedConfig =
            SplitModeConfig(
                enableWideWindowSplit = true,
                homePage = "home"
            )

        composeTestRule.setContent {
            backStack = remember { mutableStateListOf("home", "detail1", "detail2") }

            NavDisplay(
                backStack = backStack,
                onBack = {},
            ) { key ->
                NavEntry(key) { Text(key) }
            }
        }

        composeTestRule.waitForIdle()

        assertThat(backStack).containsExactly("home", "detail2").inOrder()
        composeTestRule.onNodeWithText("detail2").assertIsDisplayed()
    }

    @Test
    fun rememberLoadedSplitModeConfigLoadsSynchronouslyOnFirstComposition() {
        SplitMode.resetLoadedConfigForTests()

        val expectedConfig =
            SplitModeConfig(
                enableWideWindowSplit = true,
                homePage = "home"
            )
        var loaderCalls = 0
        lateinit var observedConfig: SplitModeConfig

        composeTestRule.setContent {
            observedConfig = rememberLoadedSplitModeConfig {
                loaderCalls += 1
                expectedConfig
            }
        }

        composeTestRule.waitForIdle()

        assertThat(loaderCalls).isEqualTo(1)
        assertThat(observedConfig).isEqualTo(expectedConfig)
        assertThat(SplitMode.config).isEqualTo(expectedConfig)
        assertThat(SplitMode.isEnabled).isTrue()
    }

    @Test
    fun normalizeBackStackDefaultsToStackWhenVisibleDetailChainExtendsWithoutPaneSignal() {
        val config =
            SplitModeConfig(
                enableWideWindowSplit = true,
                homePage = "home"
            )
        lateinit var backStack: MutableList<String>
        lateinit var effectiveBackStack: List<String>

        composeTestRule.setContent {
            backStack = remember { mutableStateListOf("home", "detail1") }
            val sceneStrategy =
                rememberSplitModeSceneStrategy<String>(
                    config = config,
                    screenWidth = 840.dp,
                    screenHeight = 600.dp,
                )
            effectiveBackStack =
                rememberNormalizedSplitModeBackStack(
                    backStack = backStack,
                    config = config,
                    sceneStrategy = sceneStrategy,
                ) { key ->
                    NavEntry(key) { Text(key) }
                }
        }

        composeTestRule.runOnIdle {
            SplitModePaneNavigationTracker.resetForTests()
            backStack.add("detail2")
        }

        composeTestRule.runOnIdle {
            assertThat(effectiveBackStack).containsExactly("home", "detail1", "detail2").inOrder()
        }
    }

    @Test
    fun normalizeBackStackUsesLeftPaneSignalToReplaceVisibleDetailChain() {
        val config =
            SplitModeConfig(
                enableWideWindowSplit = true,
                homePage = "home"
            )
        lateinit var backStack: MutableList<String>
        lateinit var effectiveBackStack: List<String>

        composeTestRule.setContent {
            backStack = remember { mutableStateListOf("home", "detail1") }
            val sceneStrategy =
                rememberSplitModeSceneStrategy<String>(
                    config = config,
                    screenWidth = 840.dp,
                    screenHeight = 600.dp,
                )
            effectiveBackStack =
                rememberNormalizedSplitModeBackStack(
                    backStack = backStack,
                    config = config,
                    sceneStrategy = sceneStrategy,
                ) { key ->
                    NavEntry(key) { Text(key) }
                }
        }

        composeTestRule.runOnIdle {
            SplitModePaneNavigationTracker.recordInteraction(SplitPane.Left)
            backStack.add("detail2")
        }

        composeTestRule.runOnIdle {
            assertThat(effectiveBackStack).containsExactly("home", "detail2").inOrder()
        }
    }
}
