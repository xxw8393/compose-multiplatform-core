/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.navigation3.runtime

import androidx.kruth.assertThat
import kotlin.test.Test
import kotlinx.serialization.Serializable

/**
 * Navigation3 integration test
 *
 * Checks the Navigation3 core API on HarmonyOS:
 * - NavBackStack: back-stack management
 * - NavKey: type-safe navigation keys
 * - entryProvider: navigation entry provider
 *
 * **Check: requirement 8.4** - exercise NavBackStack, NavDisplay, and the other core APIs in the sample app
 */
class Navigation3IntegrationTest {

    // NavKey implementation used by these tests
    @Serializable
    sealed interface TestScreen : NavKey

    @Serializable
    data object HomeScreen : TestScreen

    @Serializable
    data class DetailScreen(val itemId: String, val title: String) : TestScreen

    @Serializable
    data class SettingsScreen(val section: String = "general") : TestScreen

    /**
     * NavBackStack basic operations
     */
    @Test
    fun navBackStack_basicOperations() {
        // Create the initial stack
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // Check the initial state
        assertThat(backStack.size).isEqualTo(1)
        assertThat(backStack.last()).isEqualTo(HomeScreen)

        // Add a new screen
        backStack.add(DetailScreen("item_1", "Test details"))
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("item_1", "Test details"))

        // Add the settings screen
        backStack.add(SettingsScreen("privacy"))
        assertThat(backStack.size).isEqualTo(3)
        assertThat(backStack.last()).isEqualTo(SettingsScreen("privacy"))

        // Go back
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("item_1", "Test details"))

        // Go back again
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(1)
        assertThat(backStack.last()).isEqualTo(HomeScreen)
    }

    /**
     * NavBackStack += operator
     */
    @Test
    fun navBackStack_plusAssignOperator() {
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // Add with +=
        backStack += DetailScreen("item_2", "Another detail")
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("item_2", "Another detail"))
    }

    /**
     * NavBackStack initialized with several entries
     */
    @Test
    fun navBackStack_multipleElementsInitialization() {
        val backStack = NavBackStack(
            HomeScreen,
            DetailScreen("item_1", "Detail 1"),
            SettingsScreen("general")
        )

        assertThat(backStack.size).isEqualTo(3)
        assertThat(backStack[0]).isEqualTo(HomeScreen)
        assertThat(backStack[1]).isEqualTo(DetailScreen("item_1", "Detail 1"))
        assertThat(backStack[2]).isEqualTo(SettingsScreen("general"))
    }

    /**
     * entryProvider basic behavior
     */
    @Test
    fun entryProvider_basicFunctionality() {
        val provider = entryProvider<TestScreen> {
            entry<HomeScreen> { key ->
                // HomeScreen content
            }
            entry<DetailScreen> { key ->
                // DetailScreen content
            }
            entry<SettingsScreen> { key ->
                // Settings screen content
            }
        }

        // Resolve the HomeScreen entry
        val homeEntry = provider(HomeScreen)
        assertThat(homeEntry.contentKey).isEqualTo(HomeScreen.toString())

        // Resolve the DetailScreen entry
        val detail = DetailScreen("test_id", "Test title")
        val detailEntry = provider(detail)
        assertThat(detailEntry.contentKey).isEqualTo(detail.toString())
    }

    /**
     * NavKey data-class equality
     */
    @Test
    fun navKey_equality() {
        val detail1 = DetailScreen("item_1", "Title")
        val detail2 = DetailScreen("item_1", "Title")
        val detail3 = DetailScreen("item_2", "Title")

        assertThat(detail1).isEqualTo(detail2)
        assertThat(detail1).isNotEqualTo(detail3)

        val settings1 = SettingsScreen("general")
        val settings2 = SettingsScreen("general")
        val settings3 = SettingsScreen("privacy")

        assertThat(settings1).isEqualTo(settings2)
        assertThat(settings1).isNotEqualTo(settings3)
    }

    /**
     * NavBackStack as a MutableList
     */
    @Test
    fun navBackStack_mutableListOperations() {
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // contains
        assertThat(backStack.contains(HomeScreen)).isTrue()
        assertThat(backStack.contains(DetailScreen("x", "y"))).isFalse()

        // indexOf
        backStack.add(DetailScreen("item_1", "Detail"))
        assertThat(backStack.indexOf(HomeScreen)).isEqualTo(0)
        assertThat(backStack.indexOf(DetailScreen("item_1", "Detail"))).isEqualTo(1)

        // isEmpty
        assertThat(backStack.isEmpty()).isFalse()

        // clear
        backStack.clear()
        assertThat(backStack.isEmpty()).isTrue()
    }

    /**
     * Navigation scenario: a typical app flow
     */
    @Test
    fun navigationScenario_typicalAppFlow() {
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // Simulate the user flow
        // 1. Open a detail screen from home
        backStack.add(DetailScreen("product_123", "Product details"))
        assertThat(backStack.size).isEqualTo(2)

        // 2. Open settings from the detail screen
        backStack.add(SettingsScreen("notifications"))
        assertThat(backStack.size).isEqualTo(3)

        // 3. Switch to privacy settings
        backStack.add(SettingsScreen("privacy"))
        assertThat(backStack.size).isEqualTo(4)

        // 4. Press back
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(3)
        assertThat(backStack.last()).isEqualTo(SettingsScreen("notifications"))

        // 5. Press back again
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("product_123", "Product details"))

        // 6. Return home
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(1)
        assertThat(backStack.last()).isEqualTo(HomeScreen)
    }
}
