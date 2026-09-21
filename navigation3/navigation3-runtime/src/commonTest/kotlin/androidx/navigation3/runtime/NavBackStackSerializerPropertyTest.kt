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
import androidx.navigation3.runtime.serialization.NavBackStackSerializer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * Property-based test for NavBackStack serialization round-trip consistency.
 *
 * **Feature: navigation3-migration, Property 1: 序列化往返一致性**
 * **Validates: Requirements 4.5**
 *
 * 对于任意有效的 NavBackStack 状态，序列化后再反序列化应该产生等价的对象。
 */
class NavBackStackSerializerPropertyTest {

    // 定义测试用的 NavKey 实现
    @Serializable
    sealed interface TestNavKey : NavKey

    @Serializable
    data class HomeKey(val id: String = "home") : TestNavKey

    @Serializable
    data class DetailKey(val itemId: Int, val title: String) : TestNavKey

    @Serializable
    data class SettingsKey(val section: String, val enabled: Boolean) : TestNavKey

    @Serializable
    data class ProfileKey(val userId: Long, val name: String, val tags: List<String>) : TestNavKey

    // 配置 JSON 序列化器，支持多态
    private val json = Json {
        serializersModule = SerializersModule {
            polymorphic(TestNavKey::class) {
                subclass(HomeKey::class)
                subclass(DetailKey::class)
                subclass(SettingsKey::class)
                subclass(ProfileKey::class)
            }
        }
    }

    private val serializer = NavBackStackSerializer<TestNavKey>()

    /**
     * 生成随机的 TestNavKey
     */
    private fun generateRandomNavKey(random: Random): TestNavKey {
        return when (random.nextInt(4)) {
            0 -> HomeKey(id = "home_${random.nextInt(100)}")
            1 -> DetailKey(
                itemId = random.nextInt(10000),
                title = "Item_${random.nextInt(1000)}"
            )
            2 -> SettingsKey(
                section = listOf("general", "privacy", "notifications", "display")[random.nextInt(4)],
                enabled = random.nextBoolean()
            )
            else -> ProfileKey(
                userId = random.nextLong(1000000),
                name = "User_${random.nextInt(1000)}",
                tags = List(random.nextInt(5)) { "tag_${random.nextInt(100)}" }
            )
        }
    }

    /**
     * 生成随机的 NavBackStack
     */
    private fun generateRandomNavBackStack(random: Random, size: Int): NavBackStack<TestNavKey> {
        val keys = List(size) { generateRandomNavKey(random) }
        return NavBackStack(*keys.toTypedArray())
    }

    /**
     * Property 1: 序列化往返一致性
     *
     * 对于任意有效的 NavBackStack 状态，序列化后再反序列化应该产生等价的对象。
     *
     * **Feature: navigation3-migration, Property 1: 序列化往返一致性**
     * **Validates: Requirements 4.5**
     */
    @Test
    fun property_serializationRoundTrip_preservesEquality() {
        val random = Random(42) // 使用固定种子以便复现
        val iterations = 100

        repeat(iterations) { iteration ->
            // 生成随机大小的 NavBackStack (0-10 个元素)
            val stackSize = random.nextInt(11)
            val originalStack = generateRandomNavBackStack(random, stackSize)

            // 序列化
            val serialized = json.encodeToString(serializer, originalStack)

            // 反序列化
            val deserializedStack = json.decodeFromString(serializer, serialized)

            // 验证往返一致性
            assertThat(deserializedStack.size)
                .isEqualTo(originalStack.size)

            originalStack.forEachIndexed { index, originalKey ->
                assertThat(deserializedStack[index])
                    .isEqualTo(originalKey)
            }
        }
    }

    /**
     * 测试空栈的序列化往返
     */
    @Test
    fun property_emptyStack_serializationRoundTrip() {
        val emptyStack = NavBackStack<TestNavKey>()

        val serialized = json.encodeToString(serializer, emptyStack)
        val deserialized = json.decodeFromString(serializer, serialized)

        assertThat(deserialized.size).isEqualTo(0)
        assertThat(deserialized.isEmpty()).isTrue()
    }

    /**
     * 测试单元素栈的序列化往返
     */
    @Test
    fun property_singleElementStack_serializationRoundTrip() {
        val random = Random(123)
        val iterations = 100

        repeat(iterations) {
            val singleKey = generateRandomNavKey(random)
            val stack = NavBackStack(singleKey)

            val serialized = json.encodeToString(serializer, stack)
            val deserialized = json.decodeFromString(serializer, serialized)

            assertThat(deserialized.size).isEqualTo(1)
            assertThat(deserialized[0]).isEqualTo(singleKey)
        }
    }

    /**
     * 测试包含复杂嵌套数据的 NavKey 序列化往返
     */
    @Test
    fun property_complexNestedData_serializationRoundTrip() {
        val random = Random(456)
        val iterations = 100

        repeat(iterations) {
            // 生成包含复杂数据的 ProfileKey
            val profileKey: TestNavKey = ProfileKey(
                userId = random.nextLong(Long.MAX_VALUE),
                name = "User_${random.nextInt(10000)}_${random.nextInt(10000)}",
                tags = List(random.nextInt(10)) { "tag_${random.nextInt(1000)}_${it}" }
            )
            val stack = NavBackStack<TestNavKey>(profileKey)

            val serialized = json.encodeToString(serializer, stack)
            val deserialized = json.decodeFromString(serializer, serialized)

            assertThat(deserialized.size).isEqualTo(1)
            assertThat(deserialized[0]).isEqualTo(profileKey)
        }
    }

    /**
     * 测试多次序列化往返的幂等性
     */
    @Test
    fun property_multipleRoundTrips_idempotent() {
        val random = Random(789)
        val iterations = 50

        repeat(iterations) {
            val stackSize = random.nextInt(5) + 1
            val originalStack = generateRandomNavBackStack(random, stackSize)

            // 第一次往返
            val serialized1 = json.encodeToString(serializer, originalStack)
            val deserialized1 = json.decodeFromString(serializer, serialized1)

            // 第二次往返
            val serialized2 = json.encodeToString(serializer, deserialized1)
            val deserialized2 = json.decodeFromString(serializer, serialized2)

            // 第三次往返
            val serialized3 = json.encodeToString(serializer, deserialized2)
            val deserialized3 = json.decodeFromString(serializer, serialized3)

            // 验证所有结果相等
            assertThat(deserialized1.toList()).isEqualTo(originalStack.toList())
            assertThat(deserialized2.toList()).isEqualTo(originalStack.toList())
            assertThat(deserialized3.toList()).isEqualTo(originalStack.toList())

            // 验证序列化结果也相等
            assertThat(serialized2).isEqualTo(serialized1)
            assertThat(serialized3).isEqualTo(serialized1)
        }
    }
}
