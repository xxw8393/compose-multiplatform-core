/*
 * Copyright 2026 Eazytec Co., Ltd.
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

package androidx.compose.ui.platform.textinput

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OwnedCallbackRegistryTest {
    @Test
    fun removingTopOwner_restoresPreviousCallback() {
        val registry = OwnedCallbackRegistry<() -> String>()
        val rootOwner = Any()
        val dialogOwner = Any()
        registry.bind(rootOwner) { "root" }
        registry.bind(dialogOwner) { "dialog" }

        assertEquals("dialog", registry.current?.invoke())

        registry.unbind(dialogOwner)

        assertEquals("root", registry.current?.invoke())
    }

    @Test
    fun removingOldOwner_doesNotClearNewCallback() {
        val registry = OwnedCallbackRegistry<() -> String>()
        val oldOwner = Any()
        val newOwner = Any()
        registry.bind(oldOwner) { "old" }
        registry.bind(newOwner) { "new" }

        registry.unbind(oldOwner)

        assertEquals("new", registry.current?.invoke())
    }

    @Test
    fun rebindingSameOwner_promotesAndReplacesItsCallback() {
        val registry = OwnedCallbackRegistry<() -> String>()
        val firstOwner = Any()
        val secondOwner = Any()
        registry.bind(firstOwner) { "first-old" }
        registry.bind(secondOwner) { "second" }

        registry.bind(firstOwner) { "first-new" }

        assertEquals("first-new", registry.current?.invoke())
        registry.unbind(firstOwner)
        assertEquals("second", registry.current?.invoke())
        registry.unbind(secondOwner)
        assertNull(registry.current)
    }
}
