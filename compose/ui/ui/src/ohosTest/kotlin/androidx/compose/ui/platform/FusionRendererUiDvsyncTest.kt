/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package androidx.compose.ui.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import platform.arkui.ArkUI_ContextHandle
import kotlin.test.Test
import kotlin.test.assertEquals

class FusionRendererUiDvsyncTest {
    @Test
    fun sharedContextDisablesAfterLastLeaseReleases() = memScoped {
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
        assertEquals(listOf(true), calls)

        second.release()
        assertEquals(listOf(true, false), calls)
        first.dispose()
        second.dispose()
    }

    @Test
    fun activeRequestMovesWithContextRebind() = memScoped {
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
        )
        lease.release()
        lease.dispose()
    }

    @Test
    fun disposeReleasesActiveRequests() = memScoped {
        val calls = mutableListOf<Boolean>()
        val registry = recordingRegistry(calls)
        val context = alloc<ByteVar>().ptr.reinterpret<cnames.structs.ArkUI_Context>()
        val lease = FusionRendererUiDvsyncLease(1, registry)
        lease.bindContextHandle(context)

        lease.acquire()
        lease.dispose()
        lease.release()

        assertEquals(listOf(true, false), calls)
    }

    @Test
    fun failedEnableIsRetriedByNextRequest() = memScoped {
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

        assertEquals(listOf(true, true, false), calls)
        registry.unbind(context, 0, "test")
    }

    @Test
    fun failedDisableIsRetriedWhenRequestReturnsToZero() = memScoped {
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

        assertEquals(listOf(true, false, false), calls)
        registry.unbind(context, 0, "test")
    }

    private fun recordingRegistry(calls: MutableList<Boolean>) =
        UiDvsyncContextRegistry { _, enabled ->
            calls += enabled
            0
        }
}
