/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.test

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.FlingCancellationException
import androidx.compose.foundation.gestures.OnScrollChangedDispatcher
import androidx.compose.foundation.gestures.Orientation.Vertical
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.ScrollingLogic
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.platform.FusionRendererUiDvsyncLease
import androidx.compose.ui.platform.UiDvsyncContextRegistry
import androidx.compose.ui.unit.Velocity
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.runBlocking
import platform.arkui.ArkUI_ContextHandle

internal object DvsyncTestCases {
    private const val Suite = "DvsyncTests"

    fun registerAll() {
        registerFlingLifecycleTests()
        registerFusionContextTests()
    }

    private fun registerFlingLifecycleTests() {
        ohosComputationTest("dvsync.fling_completion_releases", Suite) {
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

            val result = runBlocking { logic.doFlingAnimation(Velocity(0f, 100f)) }

            assertEquals(Velocity(0f, 50f), result, "Fling must return remaining velocity")
            assertEquals(
                listOf("acquire", "fling", "release"),
                events,
                "DVSync must surround the fling",
            )
            assertFalse(logic.isFlinging, "Fling state must be reset")
        }

        ohosComputationTest("dvsync.fling_failure_releases", Suite) {
            var releaseCount = 0
            val logic = createScrollingLogic(
                flingBehavior = flingBehavior { throw TestFlingException() },
                acquireUiDvsyncForFling = { { releaseCount++ } },
            )

            assertThrows<TestFlingException>("Fling exception must propagate") {
                runBlocking { logic.doFlingAnimation(Velocity(0f, 100f)) }
            }

            assertEquals(1, releaseCount, "Failed fling must release DVSync exactly once")
            assertFalse(logic.isFlinging, "Fling state must be reset after failure")
        }

        ohosComputationTest("dvsync.detached_node_releases", Suite) {
            var releaseCount = 0
            val logic = createScrollingLogic(
                flingBehavior = flingBehavior {
                    scrollBy(1f)
                    0f
                },
                isScrollableNodeAttached = { false },
                acquireUiDvsyncForFling = { { releaseCount++ } },
            )

            assertThrows<FlingCancellationException>("Detached node must cancel fling") {
                runBlocking { logic.doFlingAnimation(Velocity(0f, 100f)) }
            }

            assertEquals(1, releaseCount, "Cancelled fling must release DVSync exactly once")
            assertFalse(logic.isFlinging, "Fling state must be reset after cancellation")
        }
    }

    private fun registerFusionContextTests() {
        ohosComputationTest(
            "dvsync.shared_context_last_release_disables",
            Suite,
            requiredBackend = "fusion-renderer",
        ) {
            memScoped {
                val calls = mutableListOf<Boolean>()
                val registry = recordingRegistry(calls)
                val context = alloc<ByteVar>().ptr.reinterpret<cnames.structs.ArkUI_Context>()
                val first = FusionRendererUiDvsyncLease(1, registry)
                val second = FusionRendererUiDvsyncLease(2, registry)
                first.bindContextHandle(context)
                second.bindContextHandle(context)

                first.acquire()
                second.acquire()
                first.release()
                assertEquals(listOf(true), calls, "First release must keep shared DVSync enabled")

                second.release()
                assertEquals(
                    listOf(true, false),
                    calls,
                    "Last release must disable shared DVSync",
                )
                first.dispose()
                second.dispose()
            }
        }

        ohosComputationTest(
            "dvsync.active_request_moves_on_context_rebind",
            Suite,
            requiredBackend = "fusion-renderer",
        ) {
            memScoped {
                val calls = mutableListOf<Pair<ArkUI_ContextHandle, Boolean>>()
                val registry = UiDvsyncContextRegistry { handle, enabled ->
                    calls += handle to enabled
                    0
                }
                val firstContext = alloc<ByteVar>().ptr.reinterpret<cnames.structs.ArkUI_Context>()
                val secondContext = alloc<ByteVar>().ptr.reinterpret<cnames.structs.ArkUI_Context>()
                val lease = FusionRendererUiDvsyncLease(1, registry)

                lease.bindContextHandle(firstContext)
                lease.acquire()
                lease.bindContextHandle(secondContext)

                assertEquals(
                    listOf(
                        firstContext to true,
                        firstContext to false,
                        secondContext to true,
                    ),
                    calls,
                    "Active request must move to the rebound Context",
                )
                lease.release()
                lease.dispose()
            }
        }

        ohosComputationTest(
            "dvsync.dispose_releases_active_requests",
            Suite,
            requiredBackend = "fusion-renderer",
        ) {
            memScoped {
                val calls = mutableListOf<Boolean>()
                val registry = recordingRegistry(calls)
                val context = alloc<ByteVar>().ptr.reinterpret<cnames.structs.ArkUI_Context>()
                val lease = FusionRendererUiDvsyncLease(1, registry)
                lease.bindContextHandle(context)

                lease.acquire()
                lease.dispose()
                lease.release()

                assertEquals(
                    listOf(true, false),
                    calls,
                    "Dispose must release all active requests exactly once",
                )
            }
        }

        ohosComputationTest(
            "dvsync.failed_enable_is_retried",
            Suite,
            requiredBackend = "fusion-renderer",
        ) {
            memScoped {
                val calls = mutableListOf<Boolean>()
                var enableAttempts = 0
                val registry = UiDvsyncContextRegistry { _, enabled ->
                    calls += enabled
                    if (enabled && enableAttempts++ == 0) -1 else 0
                }
                val context = alloc<ByteVar>().ptr.reinterpret<cnames.structs.ArkUI_Context>()
                registry.bind(context, 0)

                registry.acquire(context)
                registry.acquire(context)
                registry.release(context)
                registry.release(context)

                assertEquals(
                    listOf(true, true, false),
                    calls,
                    "Failed enable must be retried by the next request",
                )
                registry.unbind(context, 0, "test")
            }
        }

        ohosComputationTest(
            "dvsync.failed_disable_is_retried",
            Suite,
            requiredBackend = "fusion-renderer",
        ) {
            memScoped {
                val calls = mutableListOf<Boolean>()
                var disableAttempts = 0
                val registry = UiDvsyncContextRegistry { _, enabled ->
                    calls += enabled
                    if (!enabled && disableAttempts++ == 0) -1 else 0
                }
                val context = alloc<ByteVar>().ptr.reinterpret<cnames.structs.ArkUI_Context>()
                registry.bind(context, 0)

                registry.acquire(context)
                registry.release(context)
                registry.acquire(context)
                registry.release(context)

                assertEquals(
                    listOf(true, false, false),
                    calls,
                    "Failed disable must be retried when requests return to zero",
                )
                registry.unbind(context, 0, "test")
            }
        }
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

    private fun recordingRegistry(calls: MutableList<Boolean>) =
        UiDvsyncContextRegistry { _, enabled ->
            calls += enabled
            0
        }

    private fun assertFalse(actual: Boolean, message: String) {
        if (actual) throw AssertionError(message)
    }

    private fun <T> assertEquals(expected: T, actual: T, message: String) {
        if (expected != actual) {
            throw AssertionError("$message. Expected <$expected>, actual <$actual>")
        }
    }

    private inline fun <reified T : Throwable> assertThrows(
        message: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (throwable: Throwable) {
            if (throwable is T) return
            throw AssertionError(
                "$message. Expected ${T::class.simpleName}, actual ${throwable::class.simpleName}",
            )
        }
        throw AssertionError("$message. Expected ${T::class.simpleName}, but no exception was thrown")
    }

    private class TestFlingException : RuntimeException()
}
