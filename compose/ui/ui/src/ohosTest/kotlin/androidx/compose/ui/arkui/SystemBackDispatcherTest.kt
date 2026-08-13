/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

package androidx.compose.ui.arkui

import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemBackDispatcherTest {
    @Test
    fun visibleIme_consumesBeforeOverlayAndPage() {
        val calls = mutableListOf<String>()

        val consumed = dispatchSystemBack(
            consumeImeBack = { calls += "ime"; true },
            navigationEventInputAttached = true,
            dispatchNavigationEvent = { calls += "overlay"; true },
            dispatchLegacyBack = { calls += "page"; true },
        )

        assertTrue(consumed)
        assertEquals(listOf("ime"), calls)
    }

    @Test
    fun hiddenIme_dispatchesOverlayBeforePage() {
        val calls = mutableListOf<String>()

        val consumed = dispatchSystemBack(
            consumeImeBack = { calls += "ime"; false },
            navigationEventInputAttached = true,
            dispatchNavigationEvent = { calls += "overlay"; true },
            dispatchLegacyBack = { calls += "page"; true },
        )

        assertTrue(consumed)
        assertEquals(listOf("ime", "overlay"), calls)
    }

    @Test
    fun noNavigationEventInput_fallsBackToLegacyPage() {
        val calls = mutableListOf<String>()

        val consumed = dispatchSystemBack(
            consumeImeBack = { calls += "ime"; false },
            navigationEventInputAttached = false,
            dispatchNavigationEvent = { calls += "overlay"; true },
            dispatchLegacyBack = { calls += "page"; false },
        )

        assertFalse(consumed)
        assertEquals(listOf("ime", "page"), calls)
    }

    @Test
    fun navigationEvent_dispatchesDialogBeforePageFallback() {
        val calls = mutableListOf<String>()
        val dispatcher = NavigationEventDispatcher()
        val input = DirectNavigationEventInput().also(dispatcher::addInput)
        val pageHandler = recordingBackHandler("page", calls).also(dispatcher::addHandler)
        val dialogHandler = recordingBackHandler("dialog", calls).also(dispatcher::addHandler)

        input.backCompleted()
        assertEquals(listOf("dialog"), calls)

        dialogHandler.remove()
        input.backCompleted()
        assertEquals(listOf("dialog", "page"), calls)

        pageHandler.remove()
        dispatcher.removeInput(input)
    }

    private fun recordingBackHandler(
        name: String,
        calls: MutableList<String>,
    ): NavigationEventHandler<NavigationEventInfo> =
        object : NavigationEventHandler<NavigationEventInfo>(
            initialInfo = NavigationEventInfo.None,
            isBackEnabled = true,
        ) {
            override fun onBackCompleted() {
                calls += name
            }
        }
}
