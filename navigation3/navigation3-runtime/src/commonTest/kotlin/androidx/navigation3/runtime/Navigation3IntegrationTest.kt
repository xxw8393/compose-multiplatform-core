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
 * Navigation3 集成测试
 *
 * 验证 Navigation3 核心 API 在 HarmonyOS 平台的功能：
 * - NavBackStack: 导航回退栈管理
 * - NavKey: 类型安全的导航键
 * - entryProvider: 导航条目提供者
 *
 * **验证: 需求 8.4** - 在示例应用中测试 NavBackStack、NavDisplay 等核心 API
 */
class Navigation3IntegrationTest {

    // 定义测试用的 NavKey 实现
    @Serializable
    sealed interface TestScreen : NavKey

    @Serializable
    data object HomeScreen : TestScreen

    @Serializable
    data class DetailScreen(val itemId: String, val title: String) : TestScreen

    @Serializable
    data class SettingsScreen(val section: String = "general") : TestScreen

    /**
     * 测试 NavBackStack 基本操作
     */
    @Test
    fun navBackStack_basicOperations() {
        // 创建初始栈
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // 验证初始状态
        assertThat(backStack.size).isEqualTo(1)
        assertThat(backStack.last()).isEqualTo(HomeScreen)

        // 添加新页面
        backStack.add(DetailScreen("item_1", "测试详情"))
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("item_1", "测试详情"))

        // 添加设置页面
        backStack.add(SettingsScreen("privacy"))
        assertThat(backStack.size).isEqualTo(3)
        assertThat(backStack.last()).isEqualTo(SettingsScreen("privacy"))

        // 返回操作
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("item_1", "测试详情"))

        // 再次返回
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(1)
        assertThat(backStack.last()).isEqualTo(HomeScreen)
    }

    /**
     * 测试 NavBackStack 使用 += 操作符
     */
    @Test
    fun navBackStack_plusAssignOperator() {
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // 使用 += 添加
        backStack += DetailScreen("item_2", "另一个详情")
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("item_2", "另一个详情"))
    }

    /**
     * 测试 NavBackStack 多元素初始化
     */
    @Test
    fun navBackStack_multipleElementsInitialization() {
        val backStack = NavBackStack(
            HomeScreen,
            DetailScreen("item_1", "详情1"),
            SettingsScreen("general")
        )

        assertThat(backStack.size).isEqualTo(3)
        assertThat(backStack[0]).isEqualTo(HomeScreen)
        assertThat(backStack[1]).isEqualTo(DetailScreen("item_1", "详情1"))
        assertThat(backStack[2]).isEqualTo(SettingsScreen("general"))
    }

    /**
     * 测试 entryProvider 基本功能
     */
    @Test
    fun entryProvider_basicFunctionality() {
        val provider = entryProvider<TestScreen> {
            entry<HomeScreen> { key ->
                // HomeScreen 内容
            }
            entry<DetailScreen> { key ->
                // DetailScreen 内容
            }
            entry<SettingsScreen> { key ->
                // 设置页面内容
            }
        }

        // 获取 HomeScreen 的 entry
        val homeEntry = provider(HomeScreen)
        assertThat(homeEntry.contentKey).isEqualTo(HomeScreen.toString())

        // 获取 DetailScreen 的 entry
        val detail = DetailScreen("test_id", "测试标题")
        val detailEntry = provider(detail)
        assertThat(detailEntry.contentKey).isEqualTo(detail.toString())
    }

    /**
     * 测试 NavKey 数据类的相等性
     */
    @Test
    fun navKey_equality() {
        val detail1 = DetailScreen("item_1", "标题")
        val detail2 = DetailScreen("item_1", "标题")
        val detail3 = DetailScreen("item_2", "标题")

        assertThat(detail1).isEqualTo(detail2)
        assertThat(detail1).isNotEqualTo(detail3)

        val settings1 = SettingsScreen("general")
        val settings2 = SettingsScreen("general")
        val settings3 = SettingsScreen("privacy")

        assertThat(settings1).isEqualTo(settings2)
        assertThat(settings1).isNotEqualTo(settings3)
    }

    /**
     * 测试 NavBackStack 作为 MutableList 的功能
     */
    @Test
    fun navBackStack_mutableListOperations() {
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // 测试 contains
        assertThat(backStack.contains(HomeScreen)).isTrue()
        assertThat(backStack.contains(DetailScreen("x", "y"))).isFalse()

        // 测试 indexOf
        backStack.add(DetailScreen("item_1", "详情"))
        assertThat(backStack.indexOf(HomeScreen)).isEqualTo(0)
        assertThat(backStack.indexOf(DetailScreen("item_1", "详情"))).isEqualTo(1)

        // 测试 isEmpty
        assertThat(backStack.isEmpty()).isFalse()

        // 测试 clear
        backStack.clear()
        assertThat(backStack.isEmpty()).isTrue()
    }

    /**
     * 测试导航场景：典型的应用导航流程
     */
    @Test
    fun navigationScenario_typicalAppFlow() {
        val backStack = NavBackStack<TestScreen>(HomeScreen)

        // 模拟用户导航流程
        // 1. 从首页进入详情页
        backStack.add(DetailScreen("product_123", "商品详情"))
        assertThat(backStack.size).isEqualTo(2)

        // 2. 从详情页进入设置页
        backStack.add(SettingsScreen("notifications"))
        assertThat(backStack.size).isEqualTo(3)

        // 3. 在设置页切换到隐私设置
        backStack.add(SettingsScreen("privacy"))
        assertThat(backStack.size).isEqualTo(4)

        // 4. 用户按返回键
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(3)
        assertThat(backStack.last()).isEqualTo(SettingsScreen("notifications"))

        // 5. 继续返回
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(2)
        assertThat(backStack.last()).isEqualTo(DetailScreen("product_123", "商品详情"))

        // 6. 返回首页
        backStack.removeLast()
        assertThat(backStack.size).isEqualTo(1)
        assertThat(backStack.last()).isEqualTo(HomeScreen)
    }
}
