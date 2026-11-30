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

@file:OptIn(androidx.compose.ui.ExperimentalTencentComposeUiApi::class)

package androidx.compose.ui.platform

import androidx.compose.ui.BusinessFrameRateVote
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class OhosBusinessFrameRateVoteControllerTest {
    @Test
    fun highestBusinessVoteWinsUntilItsHandleIsReleased() {
        val dispatched = mutableListOf<Int>()
        val controller = OhosBusinessFrameRateVoteController(dispatched::add)

        val vote60 = controller.requestFrameRate(60)
        val vote90 = controller.requestFrameRate(90)
        vote90.release()
        vote60.updateFrameRate(72)
        vote60.release()

        assertEquals(listOf(60, 90, 60, 72, 0), dispatched)
    }

    @Test
    fun hiddenHostClearsAndThenRestoresItsBusinessVote() {
        val dispatched = mutableListOf<Int>()
        val controller = OhosBusinessFrameRateVoteController(dispatched::add)
        val vote = controller.requestFrameRate(60)

        controller.setActive(false)
        vote.updateFrameRate(90)
        controller.setActive(true)

        assertEquals(listOf(60, 0, 90), dispatched)
    }

    @Test
    fun reapplyResendsVoteAfterNativeBridgeReplacement() {
        val dispatched = mutableListOf<Int>()
        val controller = OhosBusinessFrameRateVoteController(dispatched::add)
        controller.requestFrameRate(60)

        controller.reapply()

        assertEquals(listOf(60, 60), dispatched)
    }

    @Test
    fun disposeClearsVoteAndMakesExistingHandleInert() {
        val dispatched = mutableListOf<Int>()
        val controller = OhosBusinessFrameRateVoteController(dispatched::add)
        val vote = controller.requestFrameRate(60)

        controller.dispose()
        vote.updateFrameRate(90)
        vote.release()

        assertEquals(listOf(60, 0), dispatched)
    }

    @OptIn(NativeRuntimeApi::class, ExperimentalNativeApi::class)
    @Test
    fun retainedHandleDoesNotKeepDisposedHostAlive() {
        val (handle, host) = retainHandleAfterDisposal()
        GC.collect()
        assertNull(host.get())
        handle.updateFrameRate(90)
        handle.release()
    }

    @OptIn(ExperimentalNativeApi::class)
    private fun retainHandleAfterDisposal():
        Pair<BusinessFrameRateVote, WeakReference<MutableList<Int>>> {
        val host = mutableListOf<Int>()
        val controller = OhosBusinessFrameRateVoteController(host::add)
        val handle = controller.requestFrameRate(72)
        controller.dispose()
        assertEquals(listOf(72, 0), host)
        return handle to WeakReference(host)
    }

    @Test
    fun rejectsFrameRatesOutsideSupportedRange() {
        val controller = OhosBusinessFrameRateVoteController {}

        assertFailsWith<IllegalArgumentException> { controller.requestFrameRate(23) }
        assertFailsWith<IllegalArgumentException> { controller.requestFrameRate(121) }
    }
}
