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
import androidx.compose.ui.BusinessFrameRateVoteController
import androidx.compose.ui.validateBusinessFrameRate

internal class OhosBusinessFrameRateVoteController(onFrameRateChanged: (Int) -> Unit) :
    BusinessFrameRateVoteController {
    private var frameRateSink: ((Int) -> Unit)? = onFrameRateChanged
    private val votes = mutableMapOf<Long, Int>()
    private var nextToken = 1L
    private var isActive = true
    private var isDisposed = false
    private var lastDispatchedFrameRate = 0

    override fun requestFrameRate(expectedFramesPerSecond: Int): BusinessFrameRateVote {
        validateBusinessFrameRate(expectedFramesPerSecond)
        if (isDisposed) return ReleasedBusinessFrameRateVote

        val token = nextToken++
        votes[token] = expectedFramesPerSecond
        dispatchResolvedFrameRate()
        return VoteHandle(owner = this, token = token)
    }

    fun setActive(active: Boolean) {
        if (isDisposed || isActive == active) return
        isActive = active
        dispatchResolvedFrameRate()
    }

    fun reapply() {
        if (!isDisposed && isActive && votes.isNotEmpty()) {
            dispatchResolvedFrameRate(force = true)
        }
    }

    fun dispose() {
        if (isDisposed) return
        val withdraw = isActive && votes.isNotEmpty()
        val sink = frameRateSink
        frameRateSink = null
        isDisposed = true
        isActive = false
        votes.clear()
        lastDispatchedFrameRate = 0
        if (withdraw) sink?.invoke(0)
    }

    private fun update(token: Long, expectedFramesPerSecond: Int) {
        validateBusinessFrameRate(expectedFramesPerSecond)
        if (isDisposed || token !in votes) return
        votes[token] = expectedFramesPerSecond
        dispatchResolvedFrameRate()
    }

    private fun release(token: Long) {
        if (isDisposed || votes.remove(token) == null) return
        dispatchResolvedFrameRate()
    }

    private fun dispatchResolvedFrameRate(force: Boolean = false) {
        val resolvedFrameRate = if (isActive) votes.values.maxOrNull() ?: 0 else 0
        if (!force && resolvedFrameRate == lastDispatchedFrameRate) return
        frameRateSink?.invoke(resolvedFrameRate)
        lastDispatchedFrameRate = resolvedFrameRate
    }

    private class VoteHandle(
        private var owner: OhosBusinessFrameRateVoteController?,
        private val token: Long,
    ) : BusinessFrameRateVote {
        override fun updateFrameRate(expectedFramesPerSecond: Int) {
            validateBusinessFrameRate(expectedFramesPerSecond)
            owner?.update(token, expectedFramesPerSecond)
        }

        override fun release() {
            owner?.release(token)
            owner = null
        }
    }

    private object ReleasedBusinessFrameRateVote : BusinessFrameRateVote {
        override fun updateFrameRate(expectedFramesPerSecond: Int) {
            validateBusinessFrameRate(expectedFramesPerSecond)
        }

        override fun release() = Unit
    }
}
