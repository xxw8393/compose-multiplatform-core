/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.WindowSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.kruth.assertThat
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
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

        setSplitModeContent {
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

        setSplitModeContent {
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

        setSplitModeContent {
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

        setSplitModeContent {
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

    // ------------------------------------------------------------------
    // homeNavigationId drives real NavDisplay split rendering
    // ------------------------------------------------------------------

    @Test
    fun homeNavigationIdNotConfigured_outermostNavDisplaySplits() {
        setNavDisplay(
            config = splitModeConfig(homeNavigationId = null),
            backStack = mutableStateListOf("home", "detail"),
        )

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("home").assertIsDisplayed()
        composeTestRule.onNodeWithText("detail").assertIsDisplayed()
    }

    @Test
    fun homeNavigationIdMatchesNavDisplayId_splitEnabled() {
        setNavDisplay(
            config = splitModeConfig(homeNavigationId = "inner_nav"),
            backStack = mutableStateListOf("home", "detail"),
            navDisplayId = "inner_nav",
        )

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("home").assertIsDisplayed()
        composeTestRule.onNodeWithText("detail").assertIsDisplayed()
    }

    @Test
    fun homeNavigationIdDoesNotMatchNavDisplayId_splitSuppressed() {
        setNavDisplay(
            config = splitModeConfig(homeNavigationId = "inner_nav"),
            backStack = mutableStateListOf("home", "detail"),
            navDisplayId = "other_id",
        )

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("detail").assertIsDisplayed()
        composeTestRule.onNodeWithText("home").assertDoesNotExist()
    }

    @Test
    fun homeNavigationIdEmptyString_treatedAsNotConfigured() {
        setNavDisplay(
            config = splitModeConfig(homeNavigationId = ""),
            backStack = mutableStateListOf("home", "detail"),
            navDisplayId = "inner_nav",
        )

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("home").assertIsDisplayed()
        composeTestRule.onNodeWithText("detail").assertIsDisplayed()
    }

    @Test
    fun homeNavigationIdConfiguredButNavDisplayIdNull_splitSuppressed() {
        setNavDisplay(
            config = splitModeConfig(homeNavigationId = "inner_nav"),
            backStack = mutableStateListOf("home", "detail"),
            navDisplayId = null,
        )

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("detail").assertIsDisplayed()
        composeTestRule.onNodeWithText("home").assertDoesNotExist()
    }

    @Test
    fun narrowWindow_doesNotSplitEvenWhenHomeNavigationIdMatches() {
        setNavDisplay(
            config = splitModeConfig(homeNavigationId = "inner_nav"),
            backStack = mutableStateListOf("home", "detail"),
            navDisplayId = "inner_nav",
            size = DpSize(500.dp, 600.dp),
        )

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("detail").assertIsDisplayed()
        composeTestRule.onNodeWithText("home").assertDoesNotExist()
    }

    @Test
    fun nestedNavDisplay_onlyHomeNavigationIdHostSplits() {
        SplitMode.loadedConfig = splitModeConfig(homeNavigationId = "inner_nav")
        val outerBackStack = mutableStateListOf("outer_home", "outer_detail")
        val innerBackStack = mutableStateListOf("inner_home", "inner_detail")

        setSplitModeContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.WindowSize(DpSize(840.dp, 600.dp))
            ) {
                NavDisplay(
                    backStack = outerBackStack,
                    navDisplayId = "outer_nav",
                    modifier = Modifier.fillMaxSize(),
                    onBack = {},
                ) { key ->
                    when (key) {
                        "outer_detail" ->
                            NavEntry(key) {
                                NavDisplay(
                                    backStack = innerBackStack,
                                    navDisplayId = "inner_nav",
                                    modifier = Modifier.fillMaxSize(),
                                    onBack = {},
                                ) { innerKey ->
                                    NavEntry(innerKey) { Text(innerKey) }
                                }
                            }
                        else -> NavEntry(key) { Text(key) }
                    }
                }
            }
        }

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("outer_home").assertDoesNotExist()
        composeTestRule.onNodeWithText("inner_home").assertIsDisplayed()
        composeTestRule.onNodeWithText("inner_detail").assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // disableDivider / disablePlaceholder / splitDividerColor rendering
    // ------------------------------------------------------------------

    @Test
    fun dividerRendersConfiguredColorWhenEnabled() {
        val dividerColor = Color(0xFFFF00FF)
        setWideNavDisplayWithContainer(
            config = splitModeConfig(
                splitDividerColor = SplitDividerColor(light = dividerColor, dark = dividerColor),
            ),
            backStack = mutableStateListOf("home", "detail"),
            background = Color.Black,
        )

        composeTestRule.waitForIdle()

        val matching = countColorInMiddleRow(captureContainer(), dividerColor)
        assertThat(matching).isGreaterThan(0)
    }

    @Test
    fun dividerIsNotRenderedWhenDisabled() {
        val dividerColor = Color(0xFFFF00FF)
        setWideNavDisplayWithContainer(
            config = splitModeConfig(
                disableDivider = true,
                splitDividerColor = SplitDividerColor(light = dividerColor, dark = dividerColor),
            ),
            backStack = mutableStateListOf("home", "detail"),
            background = Color.Black,
        )

        composeTestRule.waitForIdle()

        val matching = countColorInMiddleRow(captureContainer(), dividerColor)
        assertThat(matching).isEqualTo(0)
    }

    @Test
    fun placeholderIsRenderedWhenNotDisabled() {
        setWideNavDisplayWithContainer(
            config = splitModeConfig(disablePlaceholder = false),
            backStack = mutableStateListOf("home"),
            background = Color(0xFF0000FF),
        )

        composeTestRule.waitForIdle()

        val sample = captureContainer().sampleRightPaneCenter()
        assertThat(sample).isEqualTo(Color.White.toArgb())
    }

    @Test
    fun placeholderIsHiddenWhenDisabled() {
        val background = Color(0xFF0000FF)
        setWideNavDisplayWithContainer(
            config = splitModeConfig(disablePlaceholder = true),
            backStack = mutableStateListOf("home"),
            background = background,
        )

        composeTestRule.waitForIdle()

        val sample = captureContainer().sampleRightPaneCenter()
        assertThat(sample).isEqualTo(background.toArgb())
    }

    // Android's default split-mode hook is a no-op; inject the real implementation so these
    // tests exercise the common split-mode logic instead of the single-pane pass-through.
    private fun setSplitModeContent(content: @Composable () -> Unit) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalNavDisplaySplitModeHook provides SplitModeNavDisplayHookImpl
            ) {
                content()
            }
        }
    }

    private fun setNavDisplay(
        config: SplitModeConfig,
        backStack: MutableList<String>,
        navDisplayId: String? = null,
        size: DpSize = DpSize(840.dp, 600.dp),
    ) {
        SplitMode.loadedConfig = config
        setSplitModeContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.WindowSize(size)
            ) {
                if (navDisplayId == null) {
                    NavDisplay(
                        backStack = backStack,
                        modifier = Modifier.fillMaxSize(),
                        onBack = {},
                    ) { key ->
                        NavEntry(key) { Text(key) }
                    }
                } else {
                    NavDisplay(
                        backStack = backStack,
                        navDisplayId = navDisplayId,
                        modifier = Modifier.fillMaxSize(),
                        onBack = {},
                    ) { key ->
                        NavEntry(key) { Text(key) }
                    }
                }
            }
        }
    }

    private fun setWideNavDisplayWithContainer(
        config: SplitModeConfig,
        backStack: MutableList<String>,
        background: Color,
    ) {
        SplitMode.loadedConfig = config
        setSplitModeContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.WindowSize(DpSize(840.dp, 600.dp))
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(background)
                        .testTag(ContainerTag)
                ) {
                    NavDisplay(
                        backStack = backStack,
                        modifier = Modifier.fillMaxSize(),
                        onBack = {},
                    ) { key ->
                        NavEntry(key) {}
                    }
                }
            }
        }
    }

    private fun captureContainer(): PixelMap =
        composeTestRule.onNodeWithTag(ContainerTag).captureToImage().toPixelMap()

    private fun countColorInMiddleRow(pixels: PixelMap, color: Color): Int {
        val row = pixels.height / 2
        return (0 until pixels.width).count { x ->
            pixels[x, row].toArgb() == color.toArgb()
        }
    }

    private fun PixelMap.sampleRightPaneCenter(): Int =
        this[width * 3 / 4, height / 2].toArgb()

    private fun splitModeConfig(
        homeNavigationId: String? = null,
        disablePlaceholder: Boolean = false,
        disableDivider: Boolean = false,
        splitDividerColor: SplitDividerColor? = null,
    ): SplitModeConfig = SplitModeConfig(
        enableWideWindowSplit = true,
        homePage = "home",
        homeNavigationId = homeNavigationId,
        disablePlaceholder = disablePlaceholder,
        disableDivider = disableDivider,
        splitDividerColor = splitDividerColor,
    )

    private companion object {
        private const val ContainerTag = "split-mode-test-container"
    }
}
