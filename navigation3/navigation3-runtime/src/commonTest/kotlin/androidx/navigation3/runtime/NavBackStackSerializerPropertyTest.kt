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
 * **Feature: navigation3-migration, Property 1: Serialization roundtrip consistency**
 * **Validates: Requirements 4.5**
 *
 * For any valid NavBackStack state, serializing and then deserializing should result in an equivalent object.
 */
class NavBackStackSerializerPropertyTest {

    // NavKey implementation used by these tests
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

    // Configure JSON serializer to support polymorphism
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
     * generate a random TestNavKey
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
     * generate a random NavBackStack
     */
    private fun generateRandomNavBackStack(random: Random, size: Int): NavBackStack<TestNavKey> {
        val keys = List(size) { generateRandomNavKey(random) }
        return NavBackStack(*keys.toTypedArray())
    }

    /**
     * Property 1: Serialization roundtrip consistency
     *
     * For any valid NavBackStack state, serializing and then deserializing should result in an equivalent object.
     *
     * **Feature: navigation3-migration, Property 1: Serialization roundtrip consistency**
     * **Validates: Requirements 4.5**
     */
    @Test
    fun property_serializationRoundTrip_preservesEquality() {
        val random = Random(42) // Use fixed seeds for reproduction
        val iterations = 100

        repeat(iterations) { iteration ->
            // Generate random-sized NavBackStack (0-10 elements)
            val stackSize = random.nextInt(11)
            val originalStack = generateRandomNavBackStack(random, stackSize)

            // serialize
            val serialized = json.encodeToString(serializer, originalStack)

            // deserialization
            val deserializedStack = json.decodeFromString(serializer, serialized)

            // Verify roundtrip consistency
            assertThat(deserializedStack.size)
                .isEqualTo(originalStack.size)

            originalStack.forEachIndexed { index, originalKey ->
                assertThat(deserializedStack[index])
                    .isEqualTo(originalKey)
            }
        }
    }

    /**
     * Serializing roundtrips to test empty stacks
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
     * Serializing roundtrips to test single-element stacks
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
     * Testing NavKey Serialization Round Trip with Complex Nested Data
     */
    @Test
    fun property_complexNestedData_serializationRoundTrip() {
        val random = Random(456)
        val iterations = 100

        repeat(iterations) {
            // Generating complex data ProfileKey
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
     * Testing idempotencies of multiple serialized roundtrips
     */
    @Test
    fun property_multipleRoundTrips_idempotent() {
        val random = Random(789)
        val iterations = 50

        repeat(iterations) {
            val stackSize = random.nextInt(5) + 1
            val originalStack = generateRandomNavBackStack(random, stackSize)

            // First round trip
            val serialized1 = json.encodeToString(serializer, originalStack)
            val deserialized1 = json.decodeFromString(serializer, serialized1)

            // Second round trip
            val serialized2 = json.encodeToString(serializer, deserialized1)
            val deserialized2 = json.decodeFromString(serializer, serialized2)

            // Third round trip
            val serialized3 = json.encodeToString(serializer, deserialized2)
            val deserialized3 = json.decodeFromString(serializer, serialized3)

            // Verify that all results are equal
            assertThat(deserialized1.toList()).isEqualTo(originalStack.toList())
            assertThat(deserialized2.toList()).isEqualTo(originalStack.toList())
            assertThat(deserialized3.toList()).isEqualTo(originalStack.toList())

            // Verify that serialization results are also equal
            assertThat(serialized2).isEqualTo(serialized1)
            assertThat(serialized3).isEqualTo(serialized1)
        }
    }
}
