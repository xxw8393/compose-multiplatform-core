/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.foundation.gestures

import androidx.compose.foundation.gestures.Orientation.Vertical
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ScrollableUiDvsyncTest {
    @Test
    fun flingCompletionReleasesUiDvsync() = runTest {
        val events = mutableListOf<String>()
        val logic = createScrollingLogic(
            flingBehavior = flingBehavior { initialVelocity ->
                events += "fling"
                initialVelocity / 2f
            },
            acquireUiDvsyncForFling = {
                events += "acquire"
                { events += "release" }
            },
        )

        val result = logic.doFlingAnimation(Velocity(0f, 100f))

        assertEquals(Velocity(0f, 50f), result)
        assertEquals(listOf("acquire", "fling", "release"), events)
        assertFalse(logic.isFlinging)
    }

    @Test
    fun flingFailureReleasesUiDvsync() = runTest {
        var releaseCount = 0
        val logic = createScrollingLogic(
            flingBehavior = flingBehavior { throw TestFlingException() },
            acquireUiDvsyncForFling = { { releaseCount++ } },
        )

        assertFailsWith<TestFlingException> {
            logic.doFlingAnimation(Velocity(0f, 100f))
        }

        assertEquals(1, releaseCount)
        assertFalse(logic.isFlinging)
    }

    @Test
    fun detachedNodeCancellationReleasesUiDvsync() = runTest {
        var releaseCount = 0
        val logic = createScrollingLogic(
            flingBehavior = flingBehavior {
                scrollBy(1f)
                0f
            },
            isScrollableNodeAttached = { false },
            acquireUiDvsyncForFling = { { releaseCount++ } },
        )

        assertFailsWith<FlingCancellationException> {
            logic.doFlingAnimation(Velocity(0f, 100f))
        }

        assertEquals(1, releaseCount)
        assertFalse(logic.isFlinging)
    }

    private fun createScrollingLogic(
        flingBehavior: FlingBehavior,
        isScrollableNodeAttached: () -> Boolean = { true },
        acquireUiDvsyncForFling: () -> (() -> Unit)?,
    ) = ScrollingLogic(
        scrollableState = ScrollableState { it },
        overscrollEffect = null,
        flingBehavior = flingBehavior,
        orientation = Vertical,
        reverseDirection = false,
        nestedScrollDispatcher = NestedScrollDispatcher(),
        onScrollChangedDispatcher = object : OnScrollChangedDispatcher {
            override fun dispatchScrollDeltaInfo(delta: Offset) = Unit
        },
        isScrollableNodeAttached = isScrollableNodeAttached,
        acquireUiDvsyncForFling = acquireUiDvsyncForFling,
    )

    private fun flingBehavior(
        block: suspend ScrollScope.(Float) -> Float,
    ): FlingBehavior = object : FlingBehavior {
        override suspend fun ScrollScope.performFling(initialVelocity: Float): Float =
            block(initialVelocity)
    }

    private class TestFlingException : RuntimeException()
}
